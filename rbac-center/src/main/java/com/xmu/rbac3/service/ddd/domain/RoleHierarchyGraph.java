package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.GlobalRoleHierarchyResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.HierarchyEdgeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * DDD 领域聚合根：全局角色继承有向无环图（{@code RoleHierarchyGraph}）。
 *
 * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。本聚合完整掌握全局角色节点与有向继承边集合，
 * 因此自环拦截、重复边校验、任意长度可达性判环、受影响祖先集合与有效角色闭包均由其内部维护，零框架依赖、杜绝贫血模型。
 */
public final class RoleHierarchyGraph {

    private final Map<Long, RoleNodeItem> rolesById;
    private final Map<Long, Set<Long>> adjacency;

    /**
     * 基于角色节点集合与有向继承邻接表重建内存角色继承图聚合根。
     *
     * <p>职责：建立按角色 ID 索引的有序节点映射，并对外部传入的邻接表执行深拷贝隔离。
     * <p>GRASP：信息专家（Information Expert）。聚合根在构造时即封存图拓扑状态，确保外部无法绕过领域方法直接篡改边集合。
     *
     * @param roles     全局角色节点列表
     * @param adjacency 原始有向继承邻接表（{@code seniorRoleId -> Set<juniorRoleId>}）
     */
    public RoleHierarchyGraph(List<RoleNodeItem> roles, Map<Long, Set<Long>> adjacency) {
        this.rolesById = roles.stream()
                .collect(Collectors.toMap(RoleNodeItem::id, r -> r, (a, b) -> a, LinkedHashMap::new));
        this.adjacency = deepCopy(adjacency);
    }

    /**
     * 在申请数据库锁与读取图状态前，对添加继承边请求执行零 I/O 自环快速失败检查（落实审查红线 4）。
     *
     * <p>职责：当上下级角色 ID 相同时立即抛出 {@code 409 ROLE_CYCLE}。
     * <p>GRASP：信息专家（Information Expert）。自环属于角色继承图自身的拓扑不变量，由聚合静态入口前置表达。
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
     * <p>职责：有向无环图中不可能存在自环边，当上下级相同时无需查库即可返回 {@code 404 ROLE_EDGE_NOT_FOUND}。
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
     * 按角色主键获取图内角色节点，不存在时抛出 {@code 404 ROLE_NOT_FOUND}。
     *
     * <p>职责：校验目标角色属于当前全局角色图。
     * <p>GRASP：信息专家（Information Expert）。图聚合自身持有完整角色字典。
     *
     * @param roleId 目标角色主键 ID
     * @return 对应的角色节点值对象
     */
    public RoleNodeItem requireRole(long roleId) {
        RoleNodeItem role = rolesById.get(roleId);
        if (role == null) {
            throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + roleId);
        }
        return role;
    }

    /**
     * 返回当前图内全部处于 {@code ENABLED} 启用态的角色主键集合。
     *
     * <p>职责：提供有效继承传导所需的启用角色全集。
     *
     * @return 不可变的启用角色 ID 集合
     */
    public Set<Long> enabledRoleIds() {
        return rolesById.values().stream()
                .filter(r -> "ENABLED".equals(r.status()))
                .map(RoleNodeItem::id)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 在图聚合内验证并添加一条有向继承边，返回受本次拓扑变化波及的上级自身及全部祖先角色 ID 集合。
     *
     * <p>职责：依次校验自环、节点存在性、重复边与有向环（含多重继承与包含停用节点的潜在路径），更新内存邻接表并计算需递增 {@code closure_version} 的祖先集。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。将图无环不变量与受影响祖先范围计算绑定在同一状态变迁动作内。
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
     * <p>职责：核验待移除边真实存在，先采集删边前的上级与祖先集合，再从邻接表移除该边。
     * <p>GRASP：信息专家（Information Expert）。唯有图聚合清楚删边前哪些祖先节点曾通过该边获得传导权限。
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
     * <p>职责：向外部策略对象交付不可反向篡改聚合内部状态的邻接表副本。
     *
     * @return 深拷贝后的有向邻接表
     */
    public Map<Long, Set<Long>> snapshotAdjacency() {
        return deepCopy(adjacency);
    }

    /**
     * 将当前全局角色图投影为对外展示的节点与有向边视图。
     *
     * <p>职责：标记每条有向边的上下级节点是否同时启用。
     * <p>GRASP：信息专家（Information Expert）。直接由持有完整节点与边状态的图对象产出一致读视图。
     *
     * @return 全局角色继承 DAG 视图对象
     */
    public GlobalRoleHierarchyResult toViewResult() {
        Set<Long> enabled = enabledRoleIds();
        List<HierarchyEdgeItem> edges = adjacency.entrySet().stream()
                .flatMap(e -> e.getValue().stream().map(j -> new HierarchyEdgeItem(
                        e.getKey(), j, enabled.contains(e.getKey()) && enabled.contains(j))))
                .toList();
        return new GlobalRoleHierarchyResult(List.copyOf(rolesById.values()), edges);
    }

    /**
     * 深拷贝角色邻接映射，确保内外集合物理隔离。
     *
     * <p>职责：复制每一层 {@code Set<Long>} 集合。
     *
     * @param src 待复制的邻接表
     * @return 新的深拷贝邻接表
     */
    private static Map<Long, Set<Long>> deepCopy(Map<Long, Set<Long>> src) {
        Map<Long, Set<Long>> out = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : src.entrySet()) {
            out.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        }
        return out;
    }
}
