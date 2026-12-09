package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.PreserveOperableSuperAdmin;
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
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.port.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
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
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 结构化设计（{@code structured}）角色继承与跨系统 UI 赋权服务：以事务脚本（Transaction Script）风格按功能步骤组织跨系统角色继承 DAG 与多系统 UI 赋权。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured")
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
     * 装配结构化事务脚本所需的角色/继承/系统仓储、快照加载器、纯业务策略与显式审计登记端口。
     *
     * <p>职责：在结构化设计范式下由 Service 直接持有本用例涉及的数据表仓储、快照加载组件和共享规则策略，按步骤顺序编排读写操作。
     * <p>设计权衡说明：与 DDD/FullPower 将不变量封装进领域对象不同，结构化事务脚本把流程控制集中在 Service 层；
     * 通过仅注入本用例所需的 4 个表仓储和独立策略对象（而非依赖 20 仓储大总管或互调同层业务 Service），把耦合收敛在明确的业务边界内。
     *
     * @param roleRepo         角色表 JPA 仓储
     * @param hierarchyRepo    角色继承边表 JPA 仓储
     * @param roleUiRepo       角色直接 UI 授权表 JPA 仓储
     * @param systemRepo       业务系统表 JPA 仓储
     * @param hmacSupport      关系行 HMAC 验签与签名辅助组件
     * @param snapshotLoader   权限快照读取与祖先闭包版本推进组件
     * @param ceilingPolicy    操作者委派上界与根部门保护业务策略
     * @param compliancePolicy 全局静态约束与角色-权限约束合规业务策略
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
     * 读取全局角色节点列表与有向继承边列表，并标记两端角色是否同时处于启用态以反映有效传导路径。
     *
     * <p>职责：从 {@code sys_role} 与 {@code sys_role_hierarchy} 直接查询持久化记录并组装全局角色 DAG 展示视图。
     * <p>GRASP：信息专家（Information Expert）。在结构化范式下由持有角色与继承边仓储的用例服务直接拼装只读结果。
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
     * 在全局角色继承有向无环图中新增 {@code seniorRoleId -> juniorRoleId} 继承边（{@code ROLE-03}）。
     *
     * <p>职责：按以下顺序执行事务脚本（与实现代码严格一致）：
     * <ol>
     *   <li>首行零 I/O 自环快速失败检查；</li>
     *   <li>获取操作者并申请 L3 全局图协调悲观锁（防并发双向加边成环 Write Skew）；</li>
     *   <li>加载上下级角色，校验根部门写资格、内置 {@code SUPER_ADMIN} 保护及重复边；</li>
     *   <li>加载当前邻接表执行可达性判环（{@code wouldCreateCycle}）并构造候选邻接表；</li>
     *   <li>调用 {@link OperatorPrivilegeCeilingPolicy} 核验上级角色在各启用系统的新增有效权限未超出当前会话授权上界；</li>
     *   <li>调用 {@link StaticConstraintCompliancePolicy} 核验全部启用系统的静态约束与角色-权限约束合规；</li>
     *   <li>持久化继承边、增量递增上级及全部祖先角色的 {@code closure_version}，并通过显式端口登记变更审计。</li>
     * </ol>
     * <p>GRASP：控制器（Controller，用例事务协调者）。作为扩权路径不挂载 {@code @PreserveOperableSuperAdmin}，避免无意义的最后超管全表扫描。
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
     * 从全局角色继承图中移除已存在的有向继承边 {@code seniorRoleId -> juniorRoleId}（{@code ROLE-03}）。
     *
     * <p>职责：完成零 I/O 自环快检、L3 协调锁获取、根部门与内置角色保护、静态共现/基数下限复核、物理删边与受波及祖先闭包版本推进。
     * <p>GRASP：控制器（Controller）。删边属于缩权操作，显式叠加 {@link PreserveOperableSuperAdmin} 在提交前守护最后可操作超级管理员。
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
     * 查询指定角色在目标业务系统的直接 UI 授权、有效 UI 展开、推导 API、多路径继承溯源与强 {@code ETag}（{@code ROLE-02}）。
     *
     * <p>职责：校验角色与业务系统存在后委托快照加载器组装完整的赋权溯源读模型。
     * <p>GRASP：间接（Indirection）。复用标准快照视图组装逻辑保证多范式只读契约一致。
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
     * 携带强 {@code If-Match} 整组替换目标角色在指定业务系统的直接 {@code MENU}/{@code BUTTON} 授权并重签关系 HMAC（{@code ROLE-02}）。
     *
     * <p>职责：锁定目标角色行并核对 {@code If-Match}（失配抛 412），拒绝授予 {@code DIRECTORY} 目录节点、保护核心自举权限，
     * 委托策略层校验当前会话授权上界与六类约束，重建签名后的授权关系并仅推进该角色及其祖先角色的 {@code closure_version}。
     * <p>GRASP：控制器（Controller）。在事务脚本中清晰协调数据行锁、纯策略裁决、关系签名保存与显式审计登记，并由 {@link PreserveOperableSuperAdmin} 兜底守护超管。
     *
     * @param command 整组替换角色系统直接 UI 授权命令
     * @return 更新后的最新赋权视图与新 {@code ETag}
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_UI_GRANTS_REPLACED", objectType = "ROLE_UI_GRANT")
    public RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command) {
        if (command.ifMatchEtag() == null || command.ifMatchEtag().isBlank()) {
            throw new BusinessException(BusinessErrorCode.PRECONDITION_FAILED, "缺少 If-Match 请求头，无法校验授权编辑基线");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        SystemEntity system = requireSystem(command.systemCode());
        RoleEntity role = roleRepo.findByIdForUpdate(command.roleId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, role.isBuiltin());
        if (role.isBuiltin()) {
            snapshotLoader.lockAndBumpGlobalGrantVersion();
        }

        Map<Long, Set<Long>> systemDirectGrants = hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId());
        Set<Long> currentDirect = systemDirectGrants.getOrDefault(role.getId(), Set.of());
        String currentEtag = RbacDerivationAlgorithms.computeStrongEtag(system.getCode(), role.getId(), currentDirect);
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

    /**
     * 按角色主键查询角色实体，不存在时抛出 {@code 404 ROLE_NOT_FOUND}。
     *
     * <p>职责：封装角色存在性前置查询。
     *
     * @param roleId 角色主键 ID
     * @return 已持久化的角色实体
     */
    private RoleEntity requireRole(long roleId) {
        return roleRepo.findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId));
    }

    /**
     * 按业务系统唯一编码查询系统实体，不存在时抛出 {@code 404 SYSTEM_NOT_FOUND}。
     *
     * <p>职责：封装业务系统存在性前置查询。
     *
     * @param systemCode 业务系统编码
     * @return 已持久化的业务系统实体
     */
    private SystemEntity requireSystem(String systemCode) {
        return systemRepo.findByCode(systemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + systemCode));
    }

    /**
     * 对角色继承邻接表执行深拷贝，防止候选图试算直接污染原邻接集合。
     *
     * <p>职责：生成相互隔离的可变邻接表副本。
     *
     * @param src 原始邻接表
     * @return 深拷贝后的邻接表
     */
    private static Map<Long, Set<Long>> deepCopyAdjacency(Map<Long, Set<Long>> src) {
        Map<Long, Set<Long>> copy = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
            copy.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return copy;
    }
}
