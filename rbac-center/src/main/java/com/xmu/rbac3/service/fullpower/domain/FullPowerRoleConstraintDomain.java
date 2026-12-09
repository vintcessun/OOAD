package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase.SystemConstraintsViewResult;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.GlobalRoleHierarchyResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.HierarchyEdgeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.io.Serializable;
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
 * 满血模型（{@code FullPower}，对齐课堂课件 7.6 与 {@code fullpower-pattern.md}）链路一领域模型与专属协作端口。
 *
 * <p>与 DDD 的关键架构差异：
 * <ul>
 *   <li>DDD 由 Application Service 装载多方聚合与策略完成跨对象编排；</li>
 *   <li>FullPower 将完成业务所需的专属 {@code Repository}、{@code Gateway}、{@code Provider} 协作端口以 {@code transient}
 *       方式注入领域对象（在创建、数据库加载及缓存反序列化恢复时统一 {@code reattachCollaborators}），由领域对象自主编排自身状态、
 *       其他领域对象与基础设施端口，Application Service 退化为仅保留事务边界与转发的极薄外壳。</li>
 * </ul>
 */
public final class FullPowerRoleConstraintDomain {

    private FullPowerRoleConstraintDomain() {}

    /** FullPower 专属持久化端口（绝不与 DDD 共用仓储接口）。 */
    public interface FullPowerRolePersistencePort {
        void lockGlobalGraph();
        void insertHierarchyEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestors);
        void deleteHierarchyEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestors);

        long resolveSystemId(String systemCode);
        Map<Long, UiNodeSpec> loadSystemUiTree(long systemId);
        Set<Long> loadRoleDirectUiIds(long systemId, long roleId);
        Map<Long, Set<Long>> loadGlobalAdjacency();
        RoleSystemGrantViewResult saveRoleDirectGrantsWithHmacAndBumpAncestors(
                long systemId, long roleId, Set<Long> directUiIds, Set<Long> affectedAncestors);
        RoleSystemGrantViewResult buildRoleSystemGrantView(long roleId, String systemCode);

        ConstraintRuleSpec insertNewConstraint(ConstraintRuleSpec draft);
        ConstraintRuleSpec updateConstraintStatus(long constraintId, boolean enabled);
        void deleteConstraintRowAndMembers(long constraintId);
        Map<String, Boolean> toggleSystemSwitch(long systemId, String category, boolean enabled, long expectedVersion);
        SystemConstraintsViewResult querySystemConstraintsView(String systemCode, String dimensionFilter);
    }

    /** FullPower 专属合规与上界协作网关端口。 */
    public interface FullPowerComplianceGateway {
        void validateConstraintDefinition(ConstraintRuleSpec draft);
        boolean isStaticMutationRule(ConstraintRuleSpec spec);
        void assertHierarchyDeltaWithinCeiling(
                OperatorContext actor, Map<Long, Set<Long>> beforeAdj, Map<Long, Set<Long>> afterAdj, long seniorId);
        void assertAllSystemsStaticAndRolePermCompliant(
                Map<Long, Set<Long>> candidateAdjacency,
                Long overrideSystemId,
                Long overrideRoleId,
                Set<Long> overrideDirectUiIds,
                BusinessErrorCode violationCode);
    }

    /** 按职责收拢的满血协作依赖包（不含请求态数据，可安全重附加到缓存恢复的领域实例上）。 */
    public record FullPowerRoleCollaborators(
            FullPowerRolePersistencePort persistencePort,
            FullPowerComplianceGateway complianceGateway,
            CurrentOperatorProvider operatorProvider
    ) {
        public FullPowerRoleCollaborators {
            Objects.requireNonNull(persistencePort, "persistencePort required");
            Objects.requireNonNull(complianceGateway, "complianceGateway required");
            Objects.requireNonNull(operatorProvider, "operatorProvider required");
        }
    }

    /**
     * 满血领域对象一：{@code FullPowerRoleHierarchy}。
     *
     * <p>GRASP：信息专家（Information Expert）与间接（Indirection）。对象自身持有角色节点、边与专属协作端口，
     * 自主编排“自环拦截 -> 操作者根部门与超管保护 -> 判环 -> 上界网关核验 -> 六类约束网关核验 -> 仓储持久化与祖先闭包版本推进”。
     */
    public static final class FullPowerRoleHierarchy implements Serializable {
        private final Map<Long, RoleNodeItem> rolesById;
        private final Map<Long, Set<Long>> adjacency;
        private transient FullPowerRoleCollaborators collaborators;

        public FullPowerRoleHierarchy(List<RoleNodeItem> roles, Map<Long, Set<Long>> adjacency) {
            this.rolesById = roles.stream()
                    .collect(Collectors.toMap(RoleNodeItem::id, r -> r, (a, b) -> a, LinkedHashMap::new));
            this.adjacency = deepCopy(adjacency);
        }

        /** 责任：在加载或从缓存反序列化后重新附加 transient 协作端口。 */
        public FullPowerRoleHierarchy reattachCollaborators(FullPowerRoleCollaborators collaborators) {
            this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
            return this;
        }

        public boolean hasCollaboratorsAttached() {
            return collaborators != null;
        }

        public void addInheritanceEdge(long seniorRoleId, long juniorRoleId) {
            FullPowerRoleCollaborators deps = requireCollaborators();
            if (seniorRoleId == juniorRoleId) {
                throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
            }
            OperatorContext actor = requireRootOperator(deps);
            RoleNodeItem senior = requireRoleNode(seniorRoleId);
            RoleNodeItem junior = requireRoleNode(juniorRoleId);
            if ((senior.builtin() || junior.builtin()) && !actor.isEffectiveSuperAdmin()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "涉及内置 SUPER_ADMIN 的继承边仅限超级管理员维护");
            }
            if (adjacency.getOrDefault(seniorRoleId, Set.of()).contains(juniorRoleId)) {
                throw new BusinessException(BusinessErrorCode.ROLE_EDGE_EXISTS, "该角色继承关系已存在");
            }
            if (RbacDerivationAlgorithms.wouldCreateCycle(adjacency, seniorRoleId, juniorRoleId)) {
                throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "添加该继承边将形成有向环，已被阻断");
            }

            Map<Long, Set<Long>> beforeAdj = deepCopy(adjacency);
            adjacency.computeIfAbsent(seniorRoleId, k -> new LinkedHashSet<>()).add(juniorRoleId);
            Map<Long, Set<Long>> afterAdj = deepCopy(adjacency);

            deps.complianceGateway().assertHierarchyDeltaWithinCeiling(actor, beforeAdj, afterAdj, seniorRoleId);
            deps.complianceGateway().assertAllSystemsStaticAndRolePermCompliant(
                    afterAdj, null, null, null, BusinessErrorCode.CONSTRAINT_VIOLATION);

            Set<Long> affectedAncestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(
                    List.of(seniorRoleId), afterAdj);
            deps.persistencePort().insertHierarchyEdgeAndBumpAncestors(seniorRoleId, juniorRoleId, affectedAncestors);
        }

        public Set<Long> removeInheritanceEdge(long seniorRoleId, long juniorRoleId) {
            FullPowerRoleCollaborators deps = requireCollaborators();
            if (seniorRoleId == juniorRoleId) {
                throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
            }
            OperatorContext actor = requireRootOperator(deps);
            RoleNodeItem senior = requireRoleNode(seniorRoleId);
            RoleNodeItem junior = requireRoleNode(juniorRoleId);
            if ((senior.builtin() || junior.builtin()) && !actor.isEffectiveSuperAdmin()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "涉及内置 SUPER_ADMIN 的继承边仅限超级管理员维护");
            }
            if (!adjacency.getOrDefault(seniorRoleId, Set.of()).contains(juniorRoleId)) {
                throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "待移除的角色继承边不存在");
            }

            Set<Long> affectedAncestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(
                    List.of(seniorRoleId), adjacency);
            adjacency.get(seniorRoleId).remove(juniorRoleId);

            deps.complianceGateway().assertAllSystemsStaticAndRolePermCompliant(
                    deepCopy(adjacency), null, null, null, BusinessErrorCode.CONSTRAINT_VIOLATION);
            deps.persistencePort().deleteHierarchyEdgeAndBumpAncestors(seniorRoleId, juniorRoleId, affectedAncestors);
            return affectedAncestors;
        }

        public RoleNodeItem requireRoleNode(long roleId) {
            RoleNodeItem r = rolesById.get(roleId);
            if (r == null) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId);
            }
            return r;
        }

        public GlobalRoleHierarchyResult toViewResult() {
            Set<Long> enabled = rolesById.values().stream()
                    .filter(r -> "ENABLED".equals(r.status()))
                    .map(RoleNodeItem::id)
                    .collect(Collectors.toUnmodifiableSet());
            List<HierarchyEdgeItem> edges = adjacency.entrySet().stream()
                    .flatMap(e -> e.getValue().stream().map(j -> new HierarchyEdgeItem(
                            e.getKey(), j, enabled.contains(e.getKey()) && enabled.contains(j))))
                    .toList();
            return new GlobalRoleHierarchyResult(List.copyOf(rolesById.values()), edges);
        }

        private FullPowerRoleCollaborators requireCollaborators() {
            if (collaborators == null) {
                throw new IllegalStateException("FullPowerRoleHierarchy collaborators not attached; call reattachCollaborators()");
            }
            return collaborators;
        }
    }

    /**
     * 满血领域对象二：{@code FullPowerRole}。
     *
     * <p>GRASP：信息专家（Information Expert）。对象可序列化缓存（协作字段标记 {@code transient}），恢复后经 {@code reattachCollaborators}
     * 即可自主完成指定系统 UI 授权的 {@code If-Match} 校验、上界核验、角色权限六类约束核验与 HMAC 落库。
     */
    public static final class FullPowerRole implements Serializable {
        private final long id;
        private final String code;
        private final String name;
        private final String status;
        private final boolean builtin;
        private transient FullPowerRoleCollaborators collaborators;

        public FullPowerRole(long id, String code, String name, String status, boolean builtin) {
            this.id = id;
            this.code = code;
            this.name = name;
            this.status = status;
            this.builtin = builtin;
        }

        public long id() { return id; }
        public String code() { return code; }
        public String name() { return name; }
        public String status() { return status; }
        public boolean builtin() { return builtin; }

        public FullPowerRole reattachCollaborators(FullPowerRoleCollaborators collaborators) {
            this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
            return this;
        }

        public boolean hasCollaboratorsAttached() {
            return collaborators != null;
        }

        /**
         * 责任：满血角色对象自主完成跨系统直接 UI 授权整组替换（含强 ETag、核心保护、会话上界、角色权限六类约束与关系 HMAC 持久化）。
         */
        public RoleSystemGrantViewResult replaceSystemUiGrants(
                String systemCode, String ifMatchEtag, Set<Long> requestedUiIds) {
            FullPowerRoleCollaborators deps = requireCollaborators();
            if (ifMatchEtag == null || ifMatchEtag.isBlank()) {
                throw new BusinessException(BusinessErrorCode.PRECONDITION_FAILED, "缺少 If-Match 请求头");
            }
            OperatorContext actor = requireRootOperator(deps);
            if (builtin && !actor.isEffectiveSuperAdmin()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "仅有效超级管理员可修改内置 SUPER_ADMIN 授权");
            }
            if (builtin) {
                deps.persistencePort().lockGlobalGraph();
            }

            long systemId = deps.persistencePort().resolveSystemId(systemCode);
            Set<Long> currentDirect = deps.persistencePort().loadRoleDirectUiIds(systemId, id);
            String currentEtag = RbacDerivationAlgorithms.computeStrongEtag(systemCode, id, currentDirect);
            if (!Objects.equals(currentEtag, ifMatchEtag.trim())) {
                throw new BusinessException(
                        BusinessErrorCode.PRECONDITION_FAILED,
                        "角色授权已被并发修改（ETag 不匹配），请刷新后重试",
                        Map.of("currentEtag", currentEtag));
            }

            Set<Long> normalized = requestedUiIds == null ? Set.of() : new TreeSet<>(requestedUiIds);
            Map<Long, UiNodeSpec> uiTree = deps.persistencePort().loadSystemUiTree(systemId);
            for (Long uiId : normalized) {
                UiNodeSpec node = uiTree.get(uiId);
                if (node == null) {
                    throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "包含非本系统的 UI 节点: " + uiId);
                }
                if ("DIRECTORY".equals(node.type())) {
                    throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "DIRECTORY 目录节点不可直接授予角色");
                }
            }
            if (builtin && "rbac-center".equals(systemCode)) {
                for (UiNodeSpec node : uiTree.values()) {
                    if (node.protectedCore() && !"DIRECTORY".equals(node.type()) && !normalized.contains(node.id())) {
                        throw new BusinessException(
                                BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                                "禁止移除 SUPER_ADMIN 在权限中心的核心自举管理权限: " + node.code());
                    }
                }
            }

            if (!actor.isEffectiveSuperAdmin()) {
                Set<Long> added = new LinkedHashSet<>(normalized);
                added.removeAll(currentDirect);
                if (!actor.ceilingUiIdsForSystem(systemCode).containsAll(added)) {
                    throw new BusinessException(
                            BusinessErrorCode.PRIVILEGE_CEILING_EXCEEDED,
                            "新增授予的权限超出当前会话在该系统的授权委派上界");
                }
            }

            Map<Long, Set<Long>> adj = deps.persistencePort().loadGlobalAdjacency();
            deps.complianceGateway().assertAllSystemsStaticAndRolePermCompliant(
                    adj, systemId, id, normalized, BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);

            Set<Long> affectedAncestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(List.of(id), adj);
            return deps.persistencePort().saveRoleDirectGrantsWithHmacAndBumpAncestors(
                    systemId, id, normalized, affectedAncestors);
        }

        private FullPowerRoleCollaborators requireCollaborators() {
            if (collaborators == null) {
                throw new IllegalStateException("FullPowerRole collaborators not attached; call reattachCollaborators()");
            }
            return collaborators;
        }
    }

    /**
     * 满血领域对象三：{@code FullPowerConstraintRule}。
     *
     * <p>自主编排启停切换、版本核验、存量静态规则合规校验与停用后物理删除。
     */
    public static final class FullPowerConstraintRule implements Serializable {
        private final ConstraintRuleSpec spec;
        private transient FullPowerRoleCollaborators collaborators;

        public FullPowerConstraintRule(ConstraintRuleSpec spec) {
            this.spec = spec;
        }

        public ConstraintRuleSpec spec() { return spec; }

        public FullPowerConstraintRule reattachCollaborators(FullPowerRoleCollaborators collaborators) {
            this.collaborators = Objects.requireNonNull(collaborators);
            return this;
        }

        public ConstraintRuleSpec enableSelf(long expectedVersion) {
            FullPowerRoleCollaborators deps = requireCollaborators();
            requireRootOperator(deps);
            if (spec.version() != expectedVersion) {
                throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本冲突");
            }
            deps.persistencePort().lockGlobalGraph();
            ConstraintRuleSpec updated = deps.persistencePort().updateConstraintStatus(spec.id(), true);
            if (deps.complianceGateway().isStaticMutationRule(updated)) {
                BusinessErrorCode err = updated.dimension() == ConstraintDimension.ROLE_PERMISSION
                        ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                        : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
                deps.complianceGateway().assertAllSystemsStaticAndRolePermCompliant(
                        deps.persistencePort().loadGlobalAdjacency(), null, null, null, err);
            }
            return updated;
        }

        public ConstraintRuleSpec disableSelf(long expectedVersion) {
            FullPowerRoleCollaborators deps = requireCollaborators();
            requireRootOperator(deps);
            if (spec.version() != expectedVersion) {
                throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本冲突");
            }
            return deps.persistencePort().updateConstraintStatus(spec.id(), false);
        }

        public void deleteSelf() {
            FullPowerRoleCollaborators deps = requireCollaborators();
            requireRootOperator(deps);
            if (spec.enabled()) {
                throw new BusinessException(
                        BusinessErrorCode.CONSTRAINT_ACTIVE_DELETE_FORBIDDEN,
                        "启用态约束规则禁止直接删除，请先停用后再删除");
            }
            deps.persistencePort().deleteConstraintRowAndMembers(spec.id());
        }

        private FullPowerRoleCollaborators requireCollaborators() {
            if (collaborators == null) {
                throw new IllegalStateException("FullPowerConstraintRule collaborators not attached");
            }
            return collaborators;
        }
    }

    static OperatorContext requireRootOperator(FullPowerRoleCollaborators deps) {
        OperatorContext actor = deps.operatorProvider().requireCurrentOperator();
        if (!actor.isRootDepartmentMember()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "全局角色、继承与约束配置仅限根部门管理用户执行");
        }
        return actor;
    }

    private static Map<Long, Set<Long>> deepCopy(Map<Long, Set<Long>> src) {
        Map<Long, Set<Long>> copy = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
            copy.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return copy;
    }
}
