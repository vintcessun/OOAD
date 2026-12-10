package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.model.RoleStatus;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * DDD 领域聚合根：全局角色继承有向无环图（{@code RoleHierarchyGraph}）。
 *
 * <p>设计解耦说明（落实审查项 P1 #2）：聚合根使用纯领域节点 {@link DomainRoleNode}（含强类型 {@link RoleStatus}）与纯领域有向边
 * {@link DomainHierarchyEdge}，彻底解除领域层对应用用例接口 {@code RoleHierarchyGrantUseCase} 嵌套 DTO 的反向依赖。
 */
public final class RoleHierarchyGraph {

    /**
     * DDD 领域角色图节点值对象（独立于应用层 {@code UseCase} 结果 DTO）。
     */
    public record DomainRoleNode(
            long id,
            String code,
            String name,
            String description,
            RoleStatus status,
            boolean builtin,
            long closureVersion,
            long version
    ) {
        /** 校验角色状态枚举非空。 */
        public DomainRoleNode {
            Objects.requireNonNull(status, "status must not be null");
        }
    }

    /**
     * DDD 领域角色继承有向边值对象。
     */
    public record DomainHierarchyEdge(long seniorRoleId, long juniorRoleId, boolean effective) {
    }

    private final Map<Long, DomainRoleNode> rolesById;
    private final Map<Long, Set<Long>> adjacency;

    /**
     * 基于纯领域角色节点集合与有向继承邻接表重建内存角色继承图聚合根。
     *
     * @param roles     全局领域角色节点列表
     * @param adjacency 原始有向继承邻接表（{@code seniorRoleId -> Set<juniorRoleId>}）
     */
    public RoleHierarchyGraph(List<DomainRoleNode> roles, Map<Long, Set<Long>> adjacency) {
        this.rolesById = roles.stream()
                .collect(Collectors.toMap(DomainRoleNode::id, r -> r, (a, b) -> a, LinkedHashMap::new));
        this.adjacency = deepCopy(adjacency);
    }

    /**
     * 在申请数据库锁与读取图状态前，对添加继承边请求执行零 I/O 自环快速失败检查（落实审查红线 4）。
     *
     * @param seniorRoleId 拟添加的上级角色 ID
     * @param juniorRoleId 拟添加的下级角色 ID
     */
    public static void failFastRejectSelfLoopOnAdd(long seniorRoleId, long juniorRoleId) {
        if (seniorRoleId == juniorRoleId) {
            throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
        }
    }

    /**
     * 在申请数据库锁前，对移除继承边请求执行零 I/O 自环快速失败检查。
     *
     * @param seniorRoleId 拟移除的上级角色 ID
     * @param juniorRoleId 拟移除的下级角色 ID
     */
    public static void failFastRejectSelfLoopOnRemove(long seniorRoleId, long juniorRoleId) {
        if (seniorRoleId == juniorRoleId) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
        }
    }

    /**
     * 按角色主键获取图内角色节点，不存在时抛出 {@code ROLE_NOT_FOUND}。
     *
     * @param roleId 目标角色主键 ID
     * @return 对应的领域角色节点值对象
     */
    public DomainRoleNode requireRole(long roleId) {
        DomainRoleNode role = rolesById.get(roleId);
        if (role == null) {
            throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId);
        }
        return role;
    }

    /**
     * 返回当前图内全部领域角色节点不可变列表。
     *
     * @return 领域角色节点列表
     */
    public List<DomainRoleNode> roleNodes() {
        return List.copyOf(rolesById.values());
    }

    /**
     * 返回当前图内全部处于 {@link RoleStatus#ENABLED} 启用态的角色主键集合。
     *
     * @return 不可变的启用角色 ID 集合
     */
    public Set<Long> enabledRoleIds() {
        return rolesById.values().stream()
                .filter(r -> r.status().isEnabled())
                .map(DomainRoleNode::id)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 导出标记了有效传导状态的全部领域有向继承边列表。
     *
     * @return 领域有向边列表
     */
    public List<DomainHierarchyEdge> edges() {
        Set<Long> enabled = enabledRoleIds();
        return adjacency.entrySet().stream()
                .flatMap(e -> e.getValue().stream().map(j -> new DomainHierarchyEdge(
                        e.getKey(), j, enabled.contains(e.getKey()) && enabled.contains(j))))
                .toList();
    }

    /**
     * 在图聚合内验证并添加一条有向继承边，返回受本次拓扑变化波及的上级自身及全部祖先角色 ID 集合。
     *
     * @param seniorRoleId 上级角色主键 ID
     * @param juniorRoleId 下级角色主键 ID
     * @return 受影响需推进闭包版本的自身及祖先角色 ID 集合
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
     * 在图聚合内验证并移除一条有向继承边，返回删边前受影响的上级自身及全部祖先角色 ID 集合。
     *
     * @param seniorRoleId 上级角色主键 ID
     * @param juniorRoleId 下级角色主键 ID
     * @return 需推进闭包版本的自身及原祖先角色 ID 集合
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

    /**
     * 生成当前内存继承邻接表的隔离快照副本。
     *
     * @return 深拷贝后的有向邻接表
     */
    public Map<Long, Set<Long>> snapshotAdjacency() {
        return deepCopy(adjacency);
    }

    /**
     * 深拷贝角色邻接映射，确保内外集合物理隔离。
     */
    private static Map<Long, Set<Long>> deepCopy(Map<Long, Set<Long>> src) {
        Map<Long, Set<Long>> out = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
            out.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return out;
    }
}
