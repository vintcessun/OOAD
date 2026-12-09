package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.GlobalRoleHierarchyResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.HierarchyEdgeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.io.Serial;
import java.io.Serializable;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 满血领域对象：全局角色继承有向无环图（{@code FullPowerRoleHierarchy}）。
 *
 * <p>GRASP：信息专家（Information Expert）与间接（Indirection）。对象自身持有角色节点、边与 {@code transient} 专属协作端口，
 * 自主编排“自环拦截 -> 操作者根部门与超管保护 -> 判环 -> 上界网关核验 -> 六类约束网关核验 -> 持久化与祖先闭包版本推进”，
 * 使外层 Service 退化为仅保留事务与切面边界的极薄转发层。
 */
public final class FullPowerRoleHierarchy implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Map<Long, RoleNodeItem> rolesById;
    private final Map<Long, Set<Long>> adjacency;
    private transient FullPowerRoleCollaborators collaborators;

    /**
     * 基于角色列表与有向继承邻接表构造满血角色继承图对象。
     *
     * <p>职责：初始化图拓扑状态，支持缓存序列化与后续 {@link #reattachCollaborators} 恢复行为能力。
     * <p>GRASP：信息专家（Information Expert）。完整持有全局角色节点与有向继承边。
     *
     * @param roles     全局角色节点列表
     * @param adjacency 原始有向邻接表
     */
    public FullPowerRoleHierarchy(List<RoleNodeItem> roles, Map<Long, Set<Long>> adjacency) {
        this.rolesById = roles.stream()
                .collect(Collectors.toMap(RoleNodeItem::id, r -> r, (a, b) -> a, LinkedHashMap::new));
        this.adjacency = deepCopy(adjacency);
    }

    /**
     * 在从数据库加载或从缓存反序列化恢复后重新绑定 {@code transient} 协作端口。
     *
     * <p>职责：恢复满血对象的持久化与合规网关协作能力。
     * <p>GRASP：低耦合（Low Coupling）。确保序列化字节流零 Spring 容器污染，同时在运行期恢复完整对象行为。
     *
     * @param collaborators 非空的满血角色协作者集合
     * @return 绑定协作者后的当前实例
     */
    public FullPowerRoleHierarchy reattachCollaborators(FullPowerRoleCollaborators collaborators) {
        this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
        return this;
    }

    /**
     * 判断当前满血对象是否已挂载运行期协作者。
     *
     * <p>职责：供序列化/反序列化契约测试与防御检查确认协作者绑定状态。
     *
     * @return 已附加协作者返回 {@code true}
     */
    public boolean hasCollaboratorsAttached() {
        return collaborators != null;
    }

    /**
     * 由满血角色继承图对象自主完成添加继承边的全部校验、策略协作与落库版本推进。
     *
     * <p>职责：校验自环、根部门与超管保护、重复边与有向环，通过合规网关核验跨系统委派上界与静态约束，最终通过持久化端口落库并推进祖先闭包版本。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。对象同时掌握图状态与专属协作接口，闭环完成继承边添加。
     *
     * @param seniorRoleId 上级角色主键 ID
     * @param juniorRoleId 下级角色主键 ID
     */
    public void addInheritanceEdge(long seniorRoleId, long juniorRoleId) {
        FullPowerRoleCollaborators deps = requireCollaborators();
        if (seniorRoleId == juniorRoleId) {
            throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
        }
        OperatorContext actor = deps.operatorProvider().requireCurrentOperator();
        RoleNodeItem senior = requireRoleNode(seniorRoleId);
        RoleNodeItem junior = requireRoleNode(juniorRoleId);
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(actor, senior.builtin() || junior.builtin());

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

    /**
     * 由满血角色继承图对象自主完成移除继承边的存在性校验、静态约束复核与落库版本推进。
     *
     * <p>职责：核验根部门与超管保护、待移除边存在性，计算删边前受影响祖先集合，通过合规网关核验静态共现/基数下限后物理删边。
     * <p>GRASP：信息专家（Information Expert）。由图对象自身维护拓扑缩减及受波及祖先集推导。
     *
     * @param seniorRoleId 上级角色主键 ID
     * @param juniorRoleId 下级角色主键 ID
     * @return 受影响并已递增闭包版本的自身及原祖先角色 ID 集合
     */
    public Set<Long> removeInheritanceEdge(long seniorRoleId, long juniorRoleId) {
        FullPowerRoleCollaborators deps = requireCollaborators();
        if (seniorRoleId == juniorRoleId) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
        }
        OperatorContext actor = deps.operatorProvider().requireCurrentOperator();
        RoleNodeItem senior = requireRoleNode(seniorRoleId);
        RoleNodeItem junior = requireRoleNode(juniorRoleId);
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(actor, senior.builtin() || junior.builtin());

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

    /**
     * 按角色主键获取图内节点，不存在时抛出 {@code 404 ROLE_NOT_FOUND}。
     *
     * <p>职责：核验角色存在于当前全局角色图。
     *
     * @param roleId 角色主键 ID
     * @return 对应的角色节点
     */
    public RoleNodeItem requireRoleNode(long roleId) {
        RoleNodeItem r = rolesById.get(roleId);
        if (r == null) {
            throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId);
        }
        return r;
    }

    /**
     * 将当前全局角色继承图直接投影为只读 DAG 展示结果（无需访问持久化协作者）。
     *
     * <p>职责：标记每条继承边两端角色是否均启用并输出节点与边列表。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 全局角色继承 DAG 视图
     */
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

    /**
     * 获取已附加的运行期协作者，若反序列化后尚未调用 {@link #reattachCollaborators} 则立即快速失败。
     *
     * @return 非空的协作者集合
     */
    private FullPowerRoleCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException("FullPowerRoleHierarchy collaborators not attached; call reattachCollaborators()");
        }
        return collaborators;
    }

    /**
     * 深拷贝角色继承邻接表。
     *
     * @param src 原始邻接表
     * @return 物理隔离的深拷贝邻接表
     */
    private static Map<Long, Set<Long>> deepCopy(Map<Long, Set<Long>> src) {
        Map<Long, Set<Long>> copy = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
            copy.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return copy;
    }
}
