package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleHierarchyJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.shared.role.RoleGrantVersionTagCalculator;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 结构化设计（{@code structured}）角色继承与跨系统 UI 赋权事务脚本服务（由 {@code BackendParadigmCompositionConfig} 集中按范式装配）。
 */
public class StructuredRoleHierarchyGrantService implements RoleHierarchyGrantUseCase {

    private final RoleJpaRepository roleRepo;
    private final RoleHierarchyJpaRepository hierarchyRepo;
    private final RoleUiResourceJpaRepository roleUiRepo;
    private final SystemJpaRepository systemRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配结构化事务脚本所需的角色/继承/系统仓储、快照加载器、纯领域策略与显式审计登记端口。
     *
     * @param roleRepo         角色表 JPA 仓储
     * @param hierarchyRepo    角色继承边表 JPA 仓储
     * @param roleUiRepo       角色直接 UI 授权表 JPA 仓储
     * @param systemRepo       业务系统表 JPA 仓储
     * @param hmacSupport      关系行 HMAC 验签与签名辅助组件
     * @param snapshotLoader   权限快照读取与祖先闭包版本推进组件
     * @param ceilingPolicy    操作者委派上界与根部门保护策略
     * @param compliancePolicy 全局静态约束与角色-权限约束合规策略
     * @param operatorProvider 当前请求操作者上下文提供者
     * @param auditRecorder    显式业务变更审计登记端口
     */
    public StructuredRoleHierarchyGrantService(
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            SystemJpaRepository systemRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.roleRepo = roleRepo;
        this.hierarchyRepo = hierarchyRepo;
        this.roleUiRepo = roleUiRepo;
        this.systemRepo = systemRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 读取全局角色节点列表与有向继承边列表。
     *
     * @return 全局角色继承 DAG 视图
     */
    @Override
    @Transactional(readOnly = true)
    public GlobalRoleHierarchyResult getGlobalRoleHierarchy() {
        List<RoleEntity> roles = roleRepo.findAllByOrderByIdAsc();
        Map<Long, Boolean> enabledById = roles.stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> "ENABLED".equals(r.getStatus())));
        List<RoleNodeItem> nodes = roles.stream()
                .map(r -> new RoleNodeItem(
                        r.getId(), r.getCode(), r.getName(), r.getDescription(),
                        r.getStatus(), r.isBuiltin(), r.getClosureVersion(), r.getVersion()))
                .toList();
        List<HierarchyEdgeItem> edges = hierarchyRepo.findAll().stream()
                .map(e -> {
                    long s = e.getId().getSeniorRoleId();
                    long j = e.getId().getJuniorRoleId();
                    boolean eff = Boolean.TRUE.equals(enabledById.get(s)) && Boolean.TRUE.equals(enabledById.get(j));
                    return new HierarchyEdgeItem(s, j, eff);
                })
                .toList();
        return new GlobalRoleHierarchyResult(nodes, edges);
    }

    /**
     * 在全局角色继承有向无环图中新增 {@code seniorRoleId -> juniorRoleId} 继承边。
     *
     * @param command 包含上级角色 ID 与下级角色 ID 的加边命令
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_ADDED", objectType = "ROLE_HIERARCHY")
    public void addRoleInheritance(AddRoleInheritanceCommand command) {
        if (command.seniorRoleId() == command.juniorRoleId()) {
            throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();

        RoleEntity senior = requireRole(command.seniorRoleId());
        RoleEntity junior = requireRole(command.juniorRoleId());
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, senior.isBuiltin() || junior.isBuiltin());

        RoleHierarchyEntity.EdgeKey key = new RoleHierarchyEntity.EdgeKey(senior.getId(), junior.getId());
        if (hierarchyRepo.existsById(key)) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_EXISTS, "该角色继承关系已存在");
        }

        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();
        if (RbacDerivationAlgorithms.wouldCreateCycle(adj, senior.getId(), junior.getId())) {
            throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "添加该继承边将形成有向环，已被阻断");
        }

        Map<Long, Set<Long>> candidateAdj = deepCopyAdjacency(adj);
        candidateAdj.computeIfAbsent(senior.getId(), k -> new LinkedHashSet<>()).add(junior.getId());

        ceilingPolicy.assertHierarchyDeltaWithinOperatorCeiling(
                actor,
                snapshotLoader.loadEnabledRoleIds(),
                adj,
                candidateAdj,
                senior.getId(),
                snapshotLoader.loadEnabledSystemUiGrantSnapshots());
        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                candidateAdj,
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        hierarchyRepo.saveAndFlush(new RoleHierarchyEntity(senior.getId(), junior.getId()));
        Set<Long> bumped = snapshotLoader.bumpAffectedRoleClosureVersions(List.of(senior.getId()), candidateAdj);
        auditRecorder.recordMutation(
                senior.getId() + "->" + junior.getId(),
                "添加全局继承边 " + senior.getCode() + " -> " + junior.getCode(),
                Map.of(),
                Map.of("seniorRole", senior.getCode(), "juniorRole", junior.getCode(), "bumpedAncestorRoleIds", bumped));
    }

    /**
     * 从全局角色继承图中移除已存在的有向继承边 {@code seniorRoleId -> juniorRoleId}。
     *
     * @param command 包含待移除上下级角色 ID 的删边命令
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_REMOVED", objectType = "ROLE_HIERARCHY")
    public void removeRoleInheritance(RemoveRoleInheritanceCommand command) {
        if (command.seniorRoleId() == command.juniorRoleId()) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();

        RoleEntity senior = requireRole(command.seniorRoleId());
        RoleEntity junior = requireRole(command.juniorRoleId());
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, senior.isBuiltin() || junior.isBuiltin());

        RoleHierarchyEntity.EdgeKey key = new RoleHierarchyEntity.EdgeKey(senior.getId(), junior.getId());
        if (!hierarchyRepo.existsById(key)) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "待移除的角色继承边不存在");
        }

        Map<Long, Set<Long>> beforeAdj = snapshotLoader.loadGlobalAdjacency();
        Set<Long> affectedAncestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(
                List.of(senior.getId()), beforeAdj);

        Map<Long, Set<Long>> candidateAdj = deepCopyAdjacency(beforeAdj);
        candidateAdj.getOrDefault(senior.getId(), new LinkedHashSet<>()).remove(junior.getId());

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                candidateAdj,
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        hierarchyRepo.deleteById(key);
        hierarchyRepo.flush();
        if (!affectedAncestors.isEmpty()) {
            roleRepo.bumpClosureVersions(affectedAncestors);
        }
        auditRecorder.recordMutation(
                senior.getId() + "->" + junior.getId(),
                "移除全局继承边 " + senior.getCode() + " -> " + junior.getCode(),
                Map.of("seniorRole", senior.getCode(), "juniorRole", junior.getCode()),
                Map.of("bumpedAncestorRoleIds", affectedAncestors));
    }

    /**
     * 查询指定角色在目标业务系统的直接 UI 授权、有效 UI 展开、推导 API、多路径继承溯源与强版本标签。
     *
     * @param roleId     目标角色主键 ID
     * @param systemCode 目标业务系统编码
     * @return 角色在指定业务系统的完整赋权与溯源结果
     */
    @Override
    @Transactional(readOnly = true)
    public RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode) {
        RoleEntity role = requireRole(roleId);
        SystemEntity system = requireSystem(systemCode);
        return snapshotLoader.assembleRoleSystemGrantView(role, system);
    }

    /**
     * 携带强 {@code If-Match} 整组替换目标角色在指定业务系统的直接 {@code MENU}/{@code BUTTON} 授权并重签关系 HMAC。
     *
     * @param command 整组替换角色系统直接 UI 授权命令
     * @return 更新后的最新赋权视图与新版本标签
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_UI_GRANTS_REPLACED", objectType = "ROLE_UI_GRANT")
    public RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command) {
        if (command.ifMatchEtag() == null || command.ifMatchEtag().isBlank()) {
            throw new BusinessException(BusinessErrorCode.PRECONDITION_FAILED, "缺少 If-Match 请求头，无法校验授权编辑基线");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        SystemEntity system = requireSystem(command.systemCode());
        snapshotLoader.lockForRoleSystemGrants(system, command.roleId());
        RoleEntity role = roleRepo.findByIdForUpdate(command.roleId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, role.isBuiltin());

        Map<Long, Set<Long>> systemDirectGrants = hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId());
        Set<Long> currentDirect = systemDirectGrants.getOrDefault(role.getId(), Set.of());
        String currentEtag = RoleGrantVersionTagCalculator.computeStrongVersionTag(
                system.getCode(), role.getId(), currentDirect);
        if (!Objects.equals(currentEtag, command.ifMatchEtag().trim())) {
            throw new BusinessException(
                    BusinessErrorCode.PRECONDITION_FAILED,
                    "角色授权已被其他管理员并发修改（ETag 不匹配），请刷新最新权限树后重试",
                    Map.of("currentEtag", currentEtag));
        }

        Set<Long> requested = command.uiResourceIds() == null ? Set.of() : new TreeSet<>(command.uiResourceIds());
        Map<Long, UiNodeSpec> uiNodes = snapshotLoader.loadSystemUiNodes(system.getId());
        for (Long uiId : requested) {
            UiNodeSpec node = uiNodes.get(uiId);
            if (node == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "包含不属于目标系统的 UI 资源 ID: " + uiId);
            }
            if ("DIRECTORY".equals(node.type())) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "DIRECTORY 目录节点仅用于导航分组，不可直接授予角色");
            }
        }
        if (role.isBuiltin() && "rbac-center".equals(system.getCode())) {
            for (UiNodeSpec coreNode : uiNodes.values()) {
                if (coreNode.protectedCore() && !"DIRECTORY".equals(coreNode.type()) && !requested.contains(coreNode.id())) {
                    throw new BusinessException(
                            BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                            "禁止移除内置 SUPER_ADMIN 在权限中心的核心自举管理权限: " + coreNode.code());
                }
            }
        }

        Set<Long> newlyAdded = new LinkedHashSet<>(requested);
        newlyAdded.removeAll(currentDirect);
        ceilingPolicy.assertDeltaUiWithinOperatorCeiling(actor, system.getCode(), newlyAdded);

        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();
        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                adj,
                system.getId(),
                role.getId(),
                requested,
                BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);

        roleUiRepo.deleteBySystemIdAndRoleId(system.getId(), role.getId());
        roleUiRepo.flush();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        for (Long uiId : requested) {
            roleUiRepo.save(hmacSupport.buildSignedRoleUiGrant(system.getId(), role.getId(), uiId, now));
        }
        roleUiRepo.flush();
        Set<Long> bumped = snapshotLoader.bumpAffectedRoleClosureVersions(List.of(role.getId()), adj);
        auditRecorder.recordMutation(
                role.getCode() + "@" + system.getCode(),
                "更新角色 " + role.getCode() + " 在系统 " + system.getCode() + " 的直接 UI 授权",
                Map.of("beforeUiIds", currentDirect),
                Map.of("afterUiIds", requested, "bumpedAncestorRoleIds", bumped));

        return snapshotLoader.assembleRoleSystemGrantView(role, system);
    }

    /** 按角色主键查询角色实体，不存在时抛出 {@code ROLE_NOT_FOUND}。 */
    private RoleEntity requireRole(long roleId) {
        return roleRepo.findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId));
    }

    /** 按业务系统唯一编码查询系统实体，不存在时抛出 {@code SYSTEM_NOT_FOUND}。 */
    private SystemEntity requireSystem(String systemCode) {
        return systemRepo.findByCode(systemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + systemCode));
    }

    /** 对角色继承邻接表执行深拷贝。 */
    private static Map<Long, Set<Long>> deepCopyAdjacency(Map<Long, Set<Long>> src) {
        Map<Long, Set<Long>> copy = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
            copy.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return copy;
    }
}
