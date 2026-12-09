package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.GlobalRoleHierarchyResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.HierarchyEdgeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * DDD 领域层核心聚合根、领域策略与领域仓储端口（零 Spring / JPA / Redis / Servlet 框架依赖）。
 */
public final class DddRoleConstraintDomain {

    private DddRoleConstraintDomain() {}

    /**
     * 聚合根一：全局角色继承有向无环图（{@code RoleHierarchyGraph}）。
     *
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。本聚合完整掌握全局角色节点与有向继承边集合，
     * 因此自环拦截、重复边校验、任意长度可达性判环、受影响祖先集合与有效角色闭包均由其内部维护，杜绝贫血模型。
     */
    public static final class RoleHierarchyGraph {
        private final Map<Long, RoleNodeItem> rolesById;
        private final Map<Long, Set<Long>> adjacency;

        public RoleHierarchyGraph(List<RoleNodeItem> roles, Map<Long, Set<Long>> adjacency) {
            this.rolesById = roles.stream()
                    .collect(Collectors.toMap(RoleNodeItem::id, r -> r, (a, b) -> a, LinkedHashMap::new));
            this.adjacency = deepCopy(adjacency);
        }

        /** 责任：在访问数据库前执行零 I/O 自环快速失败检查（红线 4）。 */
        public static void failFastRejectSelfLoopOnAdd(long seniorRoleId, long juniorRoleId) {
            if (seniorRoleId == juniorRoleId) {
                throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
            }
        }

        public static void failFastRejectSelfLoopOnRemove(long seniorRoleId, long juniorRoleId) {
            if (seniorRoleId == juniorRoleId) {
                throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
            }
        }

        public RoleNodeItem requireRole(long roleId) {
            RoleNodeItem r = rolesById.get(roleId);
            if (r == null) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId);
            }
            return r;
        }

        public Set<Long> enabledRoleIds() {
            return rolesById.values().stream()
                    .filter(r -> "ENABLED".equals(r.status()))
                    .map(RoleNodeItem::id)
                    .collect(Collectors.toUnmodifiableSet());
        }

        /**
         * 责任：在内存聚合图中验证并添加继承边，返回受影响的自身及祖先角色 ID 集合。
         *
         * <p>GRASP：信息专家（Information Expert）。图无环不变量在聚合根状态变迁瞬间强制守护。
         */
        public Set<Long> addEdge(long seniorRoleId, long juniorRoleId) {
            failFastRejectSelfLoopOnAdd(seniorRoleId, juniorRoleId);
            requireRole(seniorRoleId);
            requireRole(juniorRoleId);
            if (adjacency.getOrDefault(seniorRoleId, Set.of()).contains(juniorRoleId)) {
                throw new BusinessException(BusinessErrorCode.ROLE_EDGE_EXISTS, "该角色继承关系已存在");
            }
            if (RbacDerivationAlgorithms.wouldCreateCycle(adjacency, seniorRoleId, juniorRoleId)) {
                throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "添加该继承边将形成有向环，已被阻断");
            }
            adjacency.computeIfAbsent(seniorRoleId, k -> new LinkedHashSet<>()).add(juniorRoleId);
            return RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(List.of(seniorRoleId), adjacency);
        }

        /**
         * 责任：在内存聚合图中验证并移除继承边，返回移除前受影响的自身及祖先角色 ID 集合。
         */
        public Set<Long> removeEdge(long seniorRoleId, long juniorRoleId) {
            failFastRejectSelfLoopOnRemove(seniorRoleId, juniorRoleId);
            requireRole(seniorRoleId);
            requireRole(juniorRoleId);
            if (!adjacency.getOrDefault(seniorRoleId, Set.of()).contains(juniorRoleId)) {
                throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "待移除的角色继承边不存在");
            }
            Set<Long> affectedBeforeRemove = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(
                    List.of(seniorRoleId), adjacency);
            adjacency.get(seniorRoleId).remove(juniorRoleId);
            return affectedBeforeRemove;
        }

        public Set<Long> closureOf(long roleId) {
            return RbacDerivationAlgorithms.computeEnabledClosure(List.of(roleId), enabledRoleIds(), adjacency);
        }

        public Map<Long, Set<Long>> snapshotAdjacency() {
            return deepCopy(adjacency);
        }

        public GlobalRoleHierarchyResult toViewResult() {
            Set<Long> enabled = enabledRoleIds();
            List<HierarchyEdgeItem> edges = adjacency.entrySet().stream()
                    .flatMap(e -> e.getValue().stream().map(j -> new HierarchyEdgeItem(
                            e.getKey(), j, enabled.contains(e.getKey()) && enabled.contains(j))))
                    .toList();
            return new GlobalRoleHierarchyResult(List.copyOf(rolesById.values()), edges);
        }

        private static Map<Long, Set<Long>> deepCopy(Map<Long, Set<Long>> src) {
            Map<Long, Set<Long>> out = new HashMap<>();
            for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
                out.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
            }
            return out;
        }
    }

    /**
     * 聚合根二：角色在指定业务系统的直接 UI 授权聚合（{@code RoleSystemGrantAggregate}）。
     *
     * <p>GRASP：信息专家（Information Expert）。拥有当前直接 UI 集合、强 ETag、系统 UI 树结构与内置核心节点标记，
     * 直接承担 {@code If-Match} 412 校验、禁止授予 {@code DIRECTORY} 目录节点与核心自举资源防误锁保护。
     */
    public static final class RoleSystemGrantAggregate {
        private final long roleId;
        private final String roleCode;
        private final boolean builtin;
        private final long systemId;
        private final String systemCode;
        private final Map<Long, UiNodeSpec> systemUiNodes;
        private Set<Long> directUiIds;

        public RoleSystemGrantAggregate(
                long roleId,
                String roleCode,
                boolean builtin,
                long systemId,
                String systemCode,
                Map<Long, UiNodeSpec> systemUiNodes,
                Set<Long> currentDirectUiIds) {
            this.roleId = roleId;
            this.roleCode = roleCode;
            this.builtin = builtin;
            this.systemId = systemId;
            this.systemCode = systemCode;
            this.systemUiNodes = Map.copyOf(systemUiNodes);
            this.directUiIds = new TreeSet<>(currentDirectUiIds);
        }

        public long roleId() { return roleId; }
        public String roleCode() { return roleCode; }
        public boolean builtin() { return builtin; }
        public long systemId() { return systemId; }
        public String systemCode() { return systemCode; }
        public Set<Long> directUiIds() { return Set.copyOf(directUiIds); }

        public String strongEtag() {
            return RbacDerivationAlgorithms.computeStrongEtag(systemCode, roleId, directUiIds);
        }

        /**
         * 责任：核验 {@code If-Match}、UI 节点类型与核心自举保护后更新直接授权集合，并返回新增授予的 UI ID 集合供上界策略核验。
         */
        public Set<Long> replaceDirectGrants(String ifMatchEtag, Set<Long> requestedUiIds) {
            if (ifMatchEtag == null || ifMatchEtag.isBlank()) {
                throw new BusinessException(BusinessErrorCode.PRECONDITION_FAILED, "缺少 If-Match 请求头");
            }
            String expectedEtag = strongEtag();
            if (!Objects.equals(expectedEtag, ifMatchEtag.trim())) {
                throw new BusinessException(
                        BusinessErrorCode.PRECONDITION_FAILED,
                        "角色授权已被并发修改（ETag 不匹配），请刷新后重试",
                        Map.of("currentEtag", expectedEtag));
            }
            Set<Long> normalized = requestedUiIds == null ? Set.of() : new TreeSet<>(requestedUiIds);
            for (Long uiId : normalized) {
                UiNodeSpec node = systemUiNodes.get(uiId);
                if (node == null) {
                    throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "包含非本系统的 UI 资源 ID: " + uiId);
                }
                if ("DIRECTORY".equals(node.type())) {
                    throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "DIRECTORY 目录节点不可直接授予角色");
                }
            }
            if (builtin && "rbac-center".equals(systemCode)) {
                for (UiNodeSpec node : systemUiNodes.values()) {
                    if (node.protectedCore() && !"DIRECTORY".equals(node.type()) && !normalized.contains(node.id())) {
                        throw new BusinessException(
                                BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                                "禁止移除 SUPER_ADMIN 在权限中心的核心自举管理权限: " + node.code());
                    }
                }
            }
            Set<Long> newlyAdded = new LinkedHashSet<>(normalized);
            newlyAdded.removeAll(directUiIds);
            this.directUiIds = normalized;
            return Set.copyOf(newlyAdded);
        }
    }

    /**
     * 聚合根三：RBAC2 约束规则生命周期聚合（{@code ConstraintRuleAggregate}）。
     *
     * <p>GRASP：信息专家（Information Expert）。保护乐观锁版本号与“仅停用态规则允许物理删除”的状态机不变量。
     */
    public static final class ConstraintRuleAggregate {
        private final ConstraintRuleSpec spec;

        public ConstraintRuleAggregate(ConstraintRuleSpec spec) {
            this.spec = spec;
        }

        public ConstraintRuleSpec spec() { return spec; }

        public void assertVersionMatches(long expectedVersion) {
            if (spec.version() != expectedVersion) {
                throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本冲突，请刷新重试");
            }
        }

        public void assertDeletable() {
            if (spec.enabled()) {
                throw new BusinessException(
                        BusinessErrorCode.CONSTRAINT_ACTIVE_DELETE_FORBIDDEN,
                        "启用态约束规则禁止直接删除，请先停用后再删除");
            }
        }
    }

    /**
     * 领域策略：根部门共享配置写资格、内置超管保护与当前会话授权委派上界（Privilege Ceiling）策略。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）与低耦合（Low Coupling）。跨操作者上下文与目标角色/系统的规则收敛于无状态领域策略。
     */
    public static final class PrivilegeCeilingDomainPolicy {

        public void assertRootOperatorAndSuperAdminProtection(OperatorContext actor, boolean touchesBuiltinRole) {
            if (!actor.isRootDepartmentMember()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "全局角色、继承图与约束配置仅限根部门（/1/）管理用户执行");
            }
            if (touchesBuiltinRole && !actor.isEffectiveSuperAdmin()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "涉及内置 SUPER_ADMIN 角色的操作仅限有效超级管理员执行");
            }
        }

        public void assertDeltaUiWithinOperatorCeiling(
                OperatorContext actor, String systemCode, Set<Long> newlyAddedUiIds) {
            if (actor.isEffectiveSuperAdmin() || newlyAddedUiIds.isEmpty()) {
                return;
            }
            if (!actor.ceilingUiIdsForSystem(systemCode).containsAll(newlyAddedUiIds)) {
                throw new BusinessException(
                        BusinessErrorCode.PRIVILEGE_CEILING_EXCEEDED,
                        "新增或恢复生效的菜单/按钮权限超出操作者当前会话在系统 " + systemCode + " 的授权委派上界");
            }
        }
    }

    /**
     * DDD 领域仓储端口：出入参全部为领域聚合与契约值对象，绝不泄漏 JPA Entity。
     */
    public interface DddRoleConstraintRepository {
        void acquireGlobalGraphLock();
        RoleHierarchyGraph loadGlobalGraph();
        void persistAddedEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestorIds);
        void persistRemovedEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestorIds);

        Set<Long> computeAddedEffectiveUiForSeniorAcrossSystems(
                OperatorContext actor, Map<Long, Set<Long>> beforeAdj, Map<Long, Set<Long>> afterAdj, long seniorId);

        RoleSystemGrantAggregate loadRoleSystemGrantForUpdate(long roleId, String systemCode);
        RoleSystemGrantViewResult loadRoleSystemGrantView(long roleId, String systemCode);
        RoleSystemGrantViewResult saveReplacedRoleSystemGrants(
                RoleSystemGrantAggregate aggregate, Set<Long> affectedAncestorIds);

        void assertAllSystemsStaticAndRolePermissionCompliant(
                Map<Long, Set<Long>> candidateAdjacency,
                Long overrideSystemId,
                Long overrideRoleId,
                Set<Long> overrideDirectUiIds,
                BusinessErrorCode errorCode);

        ConstraintRuleAggregate loadConstraintAggregate(long constraintId);
        ConstraintRuleSpec persistNewConstraint(ConstraintRuleSpec draft);
        ConstraintRuleSpec updateConstraintEnabledState(long constraintId, boolean enabled);
        void removeDisabledConstraint(long constraintId);
        Map<String, Boolean> updateSystemSwitch(long systemId, String category, boolean enabled, long expectedVersion);
        com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase.SystemConstraintsViewResult loadSystemConstraintsView(
                String systemCode, String dimensionFilter);
    }
}
