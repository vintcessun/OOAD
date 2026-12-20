package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.model.RoleStatus;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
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
 * 满血领域对象：全局角色继承有向无环图（{@code FullPowerRoleHierarchy}，零 {@code *UseCase} 应用层 DTO 依赖）。
 *
 * <p>设计改进说明（落实审查项 P1 #2 与 P2 #8）：
 * <ul>
 *   <li>使用专属满血领域节点 {@link RoleNode}（含强类型 {@link RoleStatus}）与有向边 {@link HierarchyEdge}，由 {@code CatalogService} 负责转换公共用例结果；</li>
 *   <li>当前操作者 {@link OperatorContext} 一律通过方法参数显式传入，彻底移除领域对象对线程级 {@code CurrentOperatorProvider} 的隐式依赖。</li>
 * </ul>
 */
public final class FullPowerRoleHierarchy implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** FullPower 专属角色节点领域值对象。 */
    public record RoleNode(
            long id,
            String code,
            String name,
            String description,
            RoleStatus status,
            boolean builtin,
            long closureVersion,
            long version
    ) implements Serializable {
        /** 校验强类型角色状态枚举非空。 */
        public RoleNode {
            Objects.requireNonNull(status, "status must not be null");
        }
    }

    /** FullPower 专属角色继承有向边值对象。 */
    public record HierarchyEdge(long seniorRoleId, long juniorRoleId, boolean effective) implements Serializable {
    }

    private final Map<Long, RoleNode> rolesById;
    private final Map<Long, Set<Long>> adjacency;
    private transient FullPowerRoleCollaborators collaborators;

    /**
     * 基于满血领域角色列表与有向继承邻接表构造满血角色继承图对象。
     *
     * @param roles     全局角色节点列表
     * @param adjacency 原始有向邻接表
     */
    public FullPowerRoleHierarchy(List<RoleNode> roles, Map<Long, Set<Long>> adjacency) {
        this.rolesById = roles.stream()
                .collect(Collectors.toMap(RoleNode::id, r -> r, (a, b) -> a, LinkedHashMap::new));
        this.adjacency = deepCopy(adjacency);
    }

    /**
     * 在从数据库加载或从缓存反序列化恢复后重新绑定 {@code transient} 协作端口。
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
     * @return 已附加协作者返回 {@code true}
     */
    public boolean hasCollaboratorsAttached() {
        return collaborators != null;
    }

    /**
     * 由满血角色继承图对象基于显式传入的 {@code actor} 自主完成添加继承边的全部校验、策略协作与落库版本推进。
     *
     * @param actor        当前已认证操作者上下文
     * @param seniorRoleId 上级角色主键 ID
     * @param juniorRoleId 下级角色主键 ID
     */
    public void addInheritanceEdge(OperatorContext actor, long seniorRoleId, long juniorRoleId) {
        Objects.requireNonNull(actor, "actor must not be null");
        FullPowerRoleCollaborators deps = requireCollaborators();
        if (seniorRoleId == juniorRoleId) {
            throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
        }
        RoleNode senior = requireRoleNode(seniorRoleId);
        RoleNode junior = requireRoleNode(juniorRoleId);
        if (senior.builtin() || junior.builtin()) {
            deps.complianceGateway().assertSuperAdminForBuiltinRole(actor);
        } else {
            deps.complianceGateway().assertRootDepartmentOperator(actor);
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

    /**
     * 由满血角色继承图对象基于显式传入的 {@code actor} 自主完成移除继承边的存在性校验、静态约束复核与落库版本推进。
     *
     * @param actor        当前已认证操作者上下文
     * @param seniorRoleId 上级角色主键 ID
     * @param juniorRoleId 下级角色主键 ID
     * @return 受影响并已递增闭包版本的自身及原祖先角色 ID 集合
     */
    public Set<Long> removeInheritanceEdge(OperatorContext actor, long seniorRoleId, long juniorRoleId) {
        Objects.requireNonNull(actor, "actor must not be null");
        FullPowerRoleCollaborators deps = requireCollaborators();
        if (seniorRoleId == juniorRoleId) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
        }
        RoleNode senior = requireRoleNode(seniorRoleId);
        RoleNode junior = requireRoleNode(juniorRoleId);
        if (senior.builtin() || junior.builtin()) {
            deps.complianceGateway().assertSuperAdminForBuiltinRole(actor);
        } else {
            deps.complianceGateway().assertRootDepartmentOperator(actor);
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

    /**
     * 按角色主键获取图内节点，不存在时抛出 {@code ROLE_NOT_FOUND}。
     *
     * @param roleId 角色主键 ID
     * @return 对应的满血领域角色节点
     */
    public RoleNode requireRoleNode(long roleId) {
        RoleNode r = rolesById.get(roleId);
        if (r == null) {
            throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId);
        }
        return r;
    }

    /**
     * 返回图内全部角色节点的不可变列表（无需访问持久化协作者）。
     *
     * @return 角色节点列表
     */
    public List<RoleNode> roleNodes() {
        return List.copyOf(rolesById.values());
    }

    /**
     * 导出标记了两端角色是否均启用有效的有向继承边列表（无需访问持久化协作者）。
     *
     * @return 有向继承边列表
     */
    public List<HierarchyEdge> edges() {
        Set<Long> enabled = rolesById.values().stream()
                .filter(r -> r.status().isEnabled())
                .map(RoleNode::id)
                .collect(Collectors.toUnmodifiableSet());
        return adjacency.entrySet().stream()
                .flatMap(e -> e.getValue().stream().map(j -> new HierarchyEdge(
                        e.getKey(), j, enabled.contains(e.getKey()) && enabled.contains(j))))
                .toList();
    }

    /** 获取已附加的运行期协作者，未附加时立即快速失败。 */
    private FullPowerRoleCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException("FullPowerRoleHierarchy collaborators not attached; call reattachCollaborators()");
        }
        return collaborators;
    }

    /** 深拷贝角色继承邻接表。 */
    private static Map<Long, Set<Long>> deepCopy(Map<Long, Set<Long>> src) {
        Map<Long, Set<Long>> copy = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
            copy.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return copy;
    }
}
