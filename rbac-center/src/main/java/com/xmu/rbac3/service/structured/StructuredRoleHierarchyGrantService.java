package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleUiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
 * 结构化设计（{@code structured}）链路一实现：以功能步骤分解（事务脚本）组织跨系统角色继承 DAG 与多系统 UI 赋权。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured")
public class StructuredRoleHierarchyGrantService implements RoleHierarchyGrantUseCase {

    private final SharedRbacPersistenceSupport support;
    private final CurrentOperatorProvider operatorProvider;

    /**
     * 责任：注入共享持久化支持与当前操作者上下文提供方。
     *
     * <p>GRASP：低耦合（Low Coupling）。不依赖其他业务 Service（消除 Service 互调坏味道），仅通过共享仓储底座与算法工具完成事务脚本。
     */
    public StructuredRoleHierarchyGrantService(
            SharedRbacPersistenceSupport support,
            CurrentOperatorProvider operatorProvider) {
        this.support = support;
        this.operatorProvider = operatorProvider;
    }

    /**
     * 责任：读取全局角色列表与有向继承边，标记受停用节点影响而中断的继承路径。
     *
     * <p>设计理由：在结构化设计中，由 Service 直接从仓储查询实体并组装返回 DTO/Result 视图。
     */
    @Override
    @Transactional(readOnly = true)
    public GlobalRoleHierarchyResult getGlobalRoleHierarchy() {
        List<RoleEntity> roles = support.roleRepo().findAllByOrderByIdAsc();
        Map<Long, Boolean> enabledById = roles.stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> "ENABLED".equals(r.getStatus())));
        List<RoleNodeItem> nodes = roles.stream()
                .map(r -> new RoleNodeItem(
                        r.getId(), r.getCode(), r.getName(), r.getDescription(),
                        r.getStatus(), r.isBuiltin(), r.getClosureVersion(), r.getVersion()))
                .toList();
        List<HierarchyEdgeItem> edges = support.hierarchyRepo().findAll().stream()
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
     * 责任：在全局继承 DAG 中添加 {@code seniorRoleId -> juniorRoleId} 继承边（{@code ROLE-03}）。
     *
     * <p>GRASP：控制器（Controller，系统用例协调者）。在事务脚本内严格按“首行零 I/O 自环 Fail-fast -> L3 全局图协调锁 ->
     * 根部门与上界核验 -> 多重继承判环 -> RBAC2 全部静态与角色权限约束复核 -> 落库并增量推进祖先 {@code closure_version}”顺序执行。
     * <p>重要边界：加边属于扩权操作，标注 {@code checkLastAdmin = false}，若导致存量活动会话触发 DSD 动态冲突，允许提交并在下次请求延迟转入 403 恢复。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_ADDED", objectType = "ROLE_HIERARCHY", checkLastAdmin = false)
    public void addRoleInheritance(AddRoleInheritanceCommand command) {
        if (command.seniorRoleId() == command.juniorRoleId()) {
            throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
        }
        OperatorContext actor = requireRootDepartmentOperator();
        support.lockAndBumpGlobalGrantVersion();

        RoleEntity senior = requireRole(command.seniorRoleId());
        RoleEntity junior = requireRole(command.juniorRoleId());
        if ((senior.isBuiltin() || junior.isBuiltin()) && !actor.isEffectiveSuperAdmin()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "涉及内置 SUPER_ADMIN 的继承关系仅限有效超级管理员维护");
        }
        RoleHierarchyEntity.EdgeKey key = new RoleHierarchyEntity.EdgeKey(senior.getId(), junior.getId());
        if (support.hierarchyRepo().existsById(key)) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_EXISTS, "该角色继承关系已存在");
        }

        Map<Long, Set<Long>> adj = support.loadGlobalAdjacency();
        if (RbacDerivationAlgorithms.wouldCreateCycle(adj, senior.getId(), junior.getId())) {
            throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "添加该继承边将形成有向环，已被阻断");
        }

        Map<Long, Set<Long>> candidateAdj = deepCopyAdjacency(adj);
        candidateAdj.computeIfAbsent(senior.getId(), k -> new LinkedHashSet<>()).add(junior.getId());

        assertHierarchyAdditionWithinOperatorCeiling(actor, adj, candidateAdj, senior.getId());
        support.assertAllEnabledSystemsStaticAndRolePermCompliant(
                candidateAdj, null, null, null, BusinessErrorCode.CONSTRAINT_VIOLATION);

        support.hierarchyRepo().saveAndFlush(new RoleHierarchyEntity(senior.getId(), junior.getId()));
        Set<Long> bumped = support.bumpAffectedRoleClosureVersions(List.of(senior.getId()), candidateAdj);
        GrantMutationContext.record(
                senior.getId() + "->" + junior.getId(),
                "添加全局继承边 " + senior.getCode() + " -> " + junior.getCode(),
                Map.of(),
                Map.of("seniorRole", senior.getCode(), "juniorRole", junior.getCode(), "bumpedAncestorRoleIds", bumped));
    }

    /**
     * 责任：移除全局角色继承边 {@code seniorRoleId -> juniorRoleId}（{@code ROLE-03}）。
     *
     * <p>重要边界：删边属于缩权操作，标注 {@code checkLastAdmin = true}，在提交前校验静态共现/基数下限与最后一位有效 {@code SUPER_ADMIN}。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_REMOVED", objectType = "ROLE_HIERARCHY", checkLastAdmin = true)
    public void removeRoleInheritance(RemoveRoleInheritanceCommand command) {
        if (command.seniorRoleId() == command.juniorRoleId()) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
        }
        OperatorContext actor = requireRootDepartmentOperator();
        support.lockAndBumpGlobalGrantVersion();

        RoleEntity senior = requireRole(command.seniorRoleId());
        RoleEntity junior = requireRole(command.juniorRoleId());
        if ((senior.isBuiltin() || junior.isBuiltin()) && !actor.isEffectiveSuperAdmin()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "涉及内置 SUPER_ADMIN 的继承关系仅限有效超级管理员维护");
        }
        RoleHierarchyEntity.EdgeKey key = new RoleHierarchyEntity.EdgeKey(senior.getId(), junior.getId());
        if (!support.hierarchyRepo().existsById(key)) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "待移除的角色继承边不存在");
        }

        Map<Long, Set<Long>> beforeAdj = support.loadGlobalAdjacency();
        Set<Long> affectedAncestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(
                List.of(senior.getId()), beforeAdj);

        Map<Long, Set<Long>> candidateAdj = deepCopyAdjacency(beforeAdj);
        candidateAdj.getOrDefault(senior.getId(), new LinkedHashSet<>()).remove(junior.getId());

        support.assertAllEnabledSystemsStaticAndRolePermCompliant(
                candidateAdj, null, null, null, BusinessErrorCode.CONSTRAINT_VIOLATION);

        support.hierarchyRepo().deleteById(key);
        support.hierarchyRepo().flush();
        if (!affectedAncestors.isEmpty()) {
            support.roleRepo().bumpClosureVersions(affectedAncestors);
        }
        GrantMutationContext.record(
                senior.getId() + "->" + junior.getId(),
                "移除全局继承边 " + senior.getCode() + " -> " + junior.getCode(),
                Map.of("seniorRole", senior.getCode(), "juniorRole", junior.getCode()),
                Map.of("bumpedAncestorRoleIds", affectedAncestors));
    }

    /**
     * 责任：查询角色在指定业务系统的直接 UI 授权、经全局启用继承展开的有效 UI、推导 API、菱形多路径溯源与强 {@code ETag}（{@code ROLE-02}）。
     */
    @Override
    @Transactional(readOnly = true)
    public RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode) {
        RoleEntity role = requireRole(roleId);
        SystemEntity system = requireSystem(systemCode);
        return assembleRoleGrantView(role, system);
    }

    /**
     * 责任：携带强 {@code If-Match} 整组替换目标角色在指定系统的直接 {@code MENU}/{@code BUTTON} 授权并写入关系 HMAC（{@code ROLE-02}）。
     *
     * <p>重要边界：使用 L2 目标角色行锁 + {@code If-Match}（412），仅在涉及内置超管或跨角色权限基数约束时升级 L3 锁；
     * 仅递增该角色及启用祖先角色的 {@code closure_version}，绝不清空无关角色 {@code R2} 的 Redis 缓存。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_UI_GRANTS_REPLACED", objectType = "ROLE_UI_GRANT", checkLastAdmin = true)
    public RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command) {
        if (command.ifMatchEtag() == null || command.ifMatchEtag().isBlank()) {
            throw new BusinessException(BusinessErrorCode.PRECONDITION_FAILED, "缺少 If-Match 请求头，无法校验授权编辑基线");
        }
        OperatorContext actor = requireRootDepartmentOperator();
        SystemEntity system = requireSystem(command.systemCode());
        RoleEntity role = support.roleRepo().findByIdForUpdate(command.roleId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        if (role.isBuiltin() && !actor.isEffectiveSuperAdmin()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "仅有效超级管理员可修改内置 SUPER_ADMIN 授权");
        }
        if (role.isBuiltin()) {
            support.lockAndBumpGlobalGrantVersion();
        }

        Map<Long, Set<Long>> systemDirectGrants = support.loadVerifiedDirectGrantsBySystem(system.getId());
        Set<Long> currentDirect = systemDirectGrants.getOrDefault(role.getId(), Set.of());
        String currentEtag = RbacDerivationAlgorithms.computeStrongEtag(system.getCode(), role.getId(), currentDirect);
        if (!Objects.equals(currentEtag, command.ifMatchEtag().trim())) {
            throw new BusinessException(
                    BusinessErrorCode.PRECONDITION_FAILED,
                    "角色授权已被其他管理员并发修改（ETag 不匹配），请刷新最新权限树后重试",
                    Map.of("currentEtag", currentEtag));
        }

        Set<Long> requested = command.uiResourceIds() == null ? Set.of() : new TreeSet<>(command.uiResourceIds());
        Map<Long, UiNodeSpec> uiNodes = support.loadSystemUiNodes(system.getId());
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

        if (!actor.isEffectiveSuperAdmin()) {
            Set<Long> ceiling = actor.ceilingUiIdsForSystem(system.getCode());
            Set<Long> newlyAdded = new LinkedHashSet<>(requested);
            newlyAdded.removeAll(currentDirect);
            if (!ceiling.containsAll(newlyAdded)) {
                throw new BusinessException(
                        BusinessErrorCode.PRIVILEGE_CEILING_EXCEEDED,
                        "新增授予的菜单/按钮超出操作者当前会话在该系统的授权委派上界");
            }
        }

        Map<Long, Set<Long>> adj = support.loadGlobalAdjacency();
        support.assertAllEnabledSystemsStaticAndRolePermCompliant(
                adj, system.getId(), role.getId(), requested, BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);

        support.roleUiRepo().deleteBySystemIdAndRoleId(system.getId(), role.getId());
        support.roleUiRepo().flush();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String macKeyVer = support.rowIntegrityMacPort().currentMacKeyVersion();
        for (Long uiId : requested) {
            RoleUiResourceEntity g = new RoleUiResourceEntity();
            g.setId(new RoleUiResourceEntity.GrantKey(system.getId(), role.getId(), uiId));
            g.setGrantedAt(now);
            g.setMacKeyVersion(macKeyVer);
            g.setIntegrityMac(support.rowIntegrityMacPort().signRoleUiGrantRelation(
                    system.getId(), role.getId(), uiId, now, macKeyVer));
            support.roleUiRepo().save(g);
        }
        support.roleUiRepo().flush();
        Set<Long> bumped = support.bumpAffectedRoleClosureVersions(List.of(role.getId()), adj);
        GrantMutationContext.record(
                role.getCode() + "@" + system.getCode(),
                "更新角色 " + role.getCode() + " 在系统 " + system.getCode() + " 的直接 UI 授权",
                Map.of("beforeUiIds", currentDirect),
                Map.of("afterUiIds", requested, "bumpedAncestorRoleIds", bumped));

        return assembleRoleGrantView(role, system);
    }

    private RoleSystemGrantViewResult assembleRoleGrantView(RoleEntity role, SystemEntity system) {
        List<RoleEntity> allRoles = support.roleRepo().findAllByOrderByIdAsc();
        Map<Long, String> codeById = allRoles.stream().collect(Collectors.toMap(RoleEntity::getId, RoleEntity::getCode));
        Set<Long> enabledRoleIds = allRoles.stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = support.loadGlobalAdjacency();
        Map<Long, Set<Long>> directByRole = support.loadVerifiedDirectGrantsBySystem(system.getId());
        Set<Long> directSelf = new TreeSet<>(directByRole.getOrDefault(role.getId(), Set.of()));

        Map<Long, List<List<Long>>> pathsByJunior = RbacDerivationAlgorithms.enumerateAllEnabledPaths(
                role.getId(), enabledRoleIds, adj);
        Set<Long> rawUnion = new LinkedHashSet<>();
        for (Long reachableRole : pathsByJunior.keySet()) {
            rawUnion.addAll(directByRole.getOrDefault(reachableRole, Set.of()));
        }
        Map<Long, UiNodeSpec> uiSpecs = support.loadSystemUiNodes(system.getId());
        Set<Long> effectiveUiIds = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUnion, uiSpecs);
        Set<String> derivedApis = RbacDerivationAlgorithms.deriveEffectiveApiOperationIds(
                effectiveUiIds, support.loadSystemApiMappings(system.getId()));

        List<UiGrantNodeView> treeViews = new ArrayList<>();
        for (UiResourceEntity ui : support.uiResourceRepo().findBySystemIdOrderByIdAsc(system.getId())) {
            List<List<String>> provenance = new ArrayList<>();
            if (effectiveUiIds.contains(ui.getId())) {
                for (Map.Entry<Long, List<List<Long>>> entry : pathsByJunior.entrySet()) {
                    if (directByRole.getOrDefault(entry.getKey(), Set.of()).contains(ui.getId())) {
                        for (List<Long> idPath : entry.getValue()) {
                            provenance.add(idPath.stream().map(codeById::get).toList());
                        }
                    }
                }
            }
            treeViews.add(new UiGrantNodeView(
                    ui.getId(),
                    ui.getParentId(),
                    ui.getType(),
                    ui.getCode(),
                    ui.getLabelZh(),
                    ui.getStatus(),
                    ui.isProtectedCore(),
                    directSelf.contains(ui.getId()),
                    effectiveUiIds.contains(ui.getId()),
                    List.copyOf(provenance)));
        }
        String etag = RbacDerivationAlgorithms.computeStrongEtag(system.getCode(), role.getId(), directSelf);
        return new RoleSystemGrantViewResult(
                role.getId(),
                role.getCode(),
                role.getName(),
                system.getCode(),
                etag,
                Set.copyOf(directSelf),
                effectiveUiIds,
                derivedApis,
                List.copyOf(treeViews));
    }

    private void assertHierarchyAdditionWithinOperatorCeiling(
            OperatorContext actor,
            Map<Long, Set<Long>> beforeAdj,
            Map<Long, Set<Long>> afterAdj,
            long seniorRoleId) {
        if (actor.isEffectiveSuperAdmin()) {
            return;
        }
        Set<Long> enabledRoles = support.roleRepo().findAllByOrderByIdAsc().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Set<Long> beforeClosure = RbacDerivationAlgorithms.computeEnabledClosure(List.of(seniorRoleId), enabledRoles, beforeAdj);
        Set<Long> afterClosure = RbacDerivationAlgorithms.computeEnabledClosure(List.of(seniorRoleId), enabledRoles, afterAdj);
        for (SystemEntity sys : support.systemRepo().findAll()) {
            if (!"ENABLED".equals(sys.getStatus())) continue;
            Map<Long, UiNodeSpec> uiNodes = support.loadSystemUiNodes(sys.getId());
            Map<Long, Set<Long>> grants = support.loadVerifiedDirectGrantsBySystem(sys.getId());
            Set<Long> beforeRaw = new LinkedHashSet<>();
            beforeClosure.forEach(r -> beforeRaw.addAll(grants.getOrDefault(r, Set.of())));
            Set<Long> afterRaw = new LinkedHashSet<>();
            afterClosure.forEach(r -> afterRaw.addAll(grants.getOrDefault(r, Set.of())));
            Set<Long> delta = new LinkedHashSet<>(RbacDerivationAlgorithms.computeEffectiveUiIds(afterRaw, uiNodes));
            delta.removeAll(RbacDerivationAlgorithms.computeEffectiveUiIds(beforeRaw, uiNodes));
            if (!actor.ceilingUiIdsForSystem(sys.getCode()).containsAll(delta)) {
                throw new BusinessException(
                        BusinessErrorCode.PRIVILEGE_CEILING_EXCEEDED,
                        "添加继承边导致上级角色在系统 " + sys.getCode() + " 新增的有效权限超出您当前会话的授权上界");
            }
        }
    }

    private OperatorContext requireRootDepartmentOperator() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        if (!actor.isRootDepartmentMember()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "全局角色继承与跨系统权限配置仅限根部门（/1/）管理用户执行");
        }
        return actor;
    }

    private RoleEntity requireRole(long roleId) {
        return support.roleRepo().findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId));
    }

    private SystemEntity requireSystem(String systemCode) {
        return support.systemRepo().findByCode(systemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + systemCode));
    }

    private static Map<Long, Set<Long>> deepCopyAdjacency(Map<Long, Set<Long>> src) {
        Map<Long, Set<Long>> copy = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
            copy.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return copy;
    }
}
