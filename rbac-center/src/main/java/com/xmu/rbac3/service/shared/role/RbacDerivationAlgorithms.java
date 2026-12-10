package com.xmu.rbac3.service.shared.role;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯 JDK 零框架依赖的 RBAC3 共享领域图论与权限树推导算法集（位于 {@code service.shared.role}，脱离 {@code service.port} 纯契约包）。
 *
 * <p>内聚全局继承 DAG 判环、传递闭包、菱形全路径溯源、祖先增量失效闭包、以 {@code LOGIN} 为根的 UI 树启用链判定及 {@code UI -> API} 映射推导；
 * 乐观并发版本标签计算已剥离至 {@link RoleGrantVersionTagCalculator}。
 */
public final class RbacDerivationAlgorithms {

    /**
     * 私有构造器，禁止实例化纯静态图论与权限推导算法工具类。
     */
    private RbacDerivationAlgorithms() {
    }

    /** 轻量级 UI 树节点输入结构。 */
    public record UiNodeSpec(long id, Long parentId, String type, String code, String status, boolean protectedCore) {
        /**
         * 判断当前 UI 资源节点自身是否处于 {@code ENABLED} 启用态。
         *
         * @return 启用态返回 {@code true}
         */
        public boolean isEnabled() {
            return "ENABLED".equals(status);
        }
    }

    /** 轻量级受控 API 与关联 UI 映射输入结构。 */
    public record ApiMappingSpec(String operationId, boolean enabled, String accessPolicy, Set<Long> mappedUiIds) {
    }

    /**
     * 判断在有向无环图 {@code adjacency (senior -> juniors)} 中新增边 {@code seniorId -> juniorId} 是否会形成自环或有向环。
     *
     * <p>GRASP：信息专家（Information Expert）。只要从 {@code juniorId} 出发能沿现有有向边（不限节点启停状态）到达 {@code seniorId}，
     * 新增 {@code seniorId -> juniorId} 必然闭合成环。
     *
     * @param adjacency 当前全局邻接表
     * @param seniorId  候选上级角色 ID
     * @param juniorId  候选下级角色 ID
     * @return 会形成环返回 {@code true}
     */
    public static boolean wouldCreateCycle(Map<Long, Set<Long>> adjacency, long seniorId, long juniorId) {
        if (seniorId == juniorId) {
            return true;
        }
        Set<Long> visited = new HashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        queue.add(juniorId);
        visited.add(juniorId);
        while (!queue.isEmpty()) {
            long cur = queue.poll();
            for (Long next : adjacency.getOrDefault(cur, Set.of())) {
                if (next == seniorId) {
                    return true;
                }
                if (visited.add(next)) {
                    queue.add(next);
                }
            }
        }
        return false;
    }

    /**
     * 从起始角色集合出发，仅沿两端均处于 {@code enabledRoleIds} 的 {@code senior -> junior} 边展开传递闭包。
     *
     * <p>GRASP：信息专家（Information Expert）。处于 {@code DISABLED} 的角色既不进入有效闭包，也自动截断经由它的下游路径；
     * 经其他全启用路径可达的角色仍正常保留（菱形继承抗单边停用）。
     *
     * @param startRoleIds   起始角色 ID 集合
     * @param enabledRoleIds 全局启用角色 ID 集合
     * @param adjacency      全局有向继承邻接表
     * @return 不可变有效角色闭包 ID 集合
     */
    public static Set<Long> computeEnabledClosure(
            Collection<Long> startRoleIds,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> adjacency) {
        Set<Long> result = new LinkedHashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        for (Long start : startRoleIds) {
            if (start != null && enabledRoleIds.contains(start) && result.add(start)) {
                queue.add(start);
            }
        }
        while (!queue.isEmpty()) {
            long cur = queue.poll();
            for (Long junior : adjacency.getOrDefault(cur, Set.of())) {
                if (enabledRoleIds.contains(junior) && result.add(junior)) {
                    queue.add(junior);
                }
            }
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * 计算受目标角色集合变更影响的“自身及全部上级祖先角色”集合，用于精确递增 {@code closure_version} 实现增量缓存失效。
     *
     * <p>GRASP：信息专家（Information Expert）。沿反向边 {@code junior -> senior} 向上回溯，保证未继承目标角色的无关角色
     * 的 {@code closure_version} 绝不被误推进（落实 {@code NFR-03}）。
     *
     * @param changedRoleIds 直接发生变更的角色 ID 集合
     * @param adjacency      全局有向继承邻接表
     * @return 受影响的自身及全部上级祖先角色 ID 集合
     */
    public static Set<Long> computeAffectedSelfAndAncestors(
            Collection<Long> changedRoleIds,
            Map<Long, Set<Long>> adjacency) {
        Map<Long, Set<Long>> reverse = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> e : adjacency.entrySet()) {
            for (Long junior : e.getValue()) {
                reverse.computeIfAbsent(junior, k -> new HashSet<>()).add(e.getKey());
            }
        }
        Set<Long> affected = new LinkedHashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        for (Long r : changedRoleIds) {
            if (r != null && affected.add(r)) {
                queue.add(r);
            }
        }
        while (!queue.isEmpty()) {
            long cur = queue.poll();
            for (Long senior : reverse.getOrDefault(cur, Set.of())) {
                if (affected.add(senior)) {
                    queue.add(senior);
                }
            }
        }
        return Collections.unmodifiableSet(affected);
    }

    /**
     * 枚举从起始启用角色 {@code rootRoleId} 到所有可达启用角色的全部有向启用路径（支撑菱形继承双路径溯源 {@code UI-03}）。
     *
     * @param rootRoleId     起始角色主键 ID
     * @param enabledRoleIds 全局启用角色 ID 集合
     * @param adjacency      全局有向继承邻接表
     * @return 按目标下级角色索引的全部简单路径列表
     */
    public static Map<Long, List<List<Long>>> enumerateAllEnabledPaths(
            long rootRoleId,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> adjacency) {
        if (!enabledRoleIds.contains(rootRoleId)) {
            return Map.of();
        }
        Map<Long, List<List<Long>>> pathsByTarget = new HashMap<>();
        dfsPaths(
                rootRoleId,
                enabledRoleIds,
                adjacency,
                new ArrayList<>(List.of(rootRoleId)),
                new HashSet<>(Set.of(rootRoleId)),
                pathsByTarget);
        return pathsByTarget;
    }

    /**
     * 深度优先递归枚举从起始角色通往全部可达启用角色的有向简单路径（带栈上防重环保护）。
     *
     * @param current       当前遍历角色 ID
     * @param enabledRoleIds 全局启用角色 ID 集合
     * @param adjacency     全局有向继承邻接表
     * @param currentPath   当前递归栈路径
     * @param onStack       栈上已访问节点集合
     * @param pathsByTarget 输出路径映射表
     */
    private static void dfsPaths(
            long current,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> adjacency,
            List<Long> currentPath,
            Set<Long> onStack,
            Map<Long, List<List<Long>>> pathsByTarget) {
        pathsByTarget.computeIfAbsent(current, k -> new ArrayList<>()).add(List.copyOf(currentPath));
        for (Long junior : adjacency.getOrDefault(current, Set.of())) {
            if (enabledRoleIds.contains(junior) && onStack.add(junior)) {
                currentPath.add(junior);
                dfsPaths(junior, enabledRoleIds, adjacency, currentPath, onStack, pathsByTarget);
                currentPath.remove(currentPath.size() - 1);
                onStack.remove(junior);
            }
        }
    }

    /**
     * 根据角色直接授予的 UI 并集 {@code rawGrantedUiIds} 与系统 UI 树，计算真正生效的 {@code MENU} 与 {@code BUTTON} 集合。
     *
     * <p>GRASP：信息专家（Information Expert）。完整执行 {@code RES-01} 树规则：
     * <ul>
     *   <li>{@code DIRECTORY} 自身不可作为有效授予项，且一旦 {@code DIRECTORY} 停用立即级联截断整棵下属子树；</li>
     *   <li>{@code MENU} 与 {@code BUTTON} 必须自身启用、全部祖先节点均启用，且路径上全部祖先 {@code MENU}（含顶层 {@code LOGIN}）均在直接授权并集内。</li>
     * </ul>
     *
     * @param rawGrantedUiIds 闭包角色直接授予的原始 UI ID 并集
     * @param uiNodesById     目标系统完整 UI 树节点字典
     * @return 经祖先链裁剪后的有效 UI 资源 ID 集合
     */
    public static Set<Long> computeEffectiveUiIds(
            Set<Long> rawGrantedUiIds,
            Map<Long, UiNodeSpec> uiNodesById) {
        if (rawGrantedUiIds == null || rawGrantedUiIds.isEmpty() || uiNodesById.isEmpty()) {
            return Set.of();
        }
        Set<Long> effective = new LinkedHashSet<>();
        for (Long candidateId : rawGrantedUiIds) {
            UiNodeSpec leaf = uiNodesById.get(candidateId);
            if (leaf == null || !leaf.isEnabled() || "DIRECTORY".equals(leaf.type())) {
                continue;
            }
            if (isAncestorChainValid(leaf, rawGrantedUiIds, uiNodesById)) {
                effective.add(candidateId);
            }
        }
        return Collections.unmodifiableSet(effective);
    }

    /**
     * 沿父节点指针向上回溯，校验从叶子节点到顶层 {@code LOGIN} 根菜单的全部祖先均启用且路径上全部祖先 {@code MENU} 均在已授予集合内。
     *
     * @param node            候选叶子节点
     * @param rawGrantedUiIds 原始已授予 UI ID 集合
     * @param uiNodesById     系统 UI 节点字典
     * @return 祖先链全部有效且抵达 {@code LOGIN} 根返回 {@code true}
     */
    private static boolean isAncestorChainValid(
            UiNodeSpec node,
            Set<Long> rawGrantedUiIds,
            Map<Long, UiNodeSpec> uiNodesById) {
        Set<Long> guard = new HashSet<>();
        UiNodeSpec cursor = node;
        boolean reachedRootLogin = false;
        while (cursor != null) {
            if (!guard.add(cursor.id()) || !cursor.isEnabled()) {
                return false;
            }
            if ("MENU".equals(cursor.type()) && !rawGrantedUiIds.contains(cursor.id())) {
                return false;
            }
            if (cursor.parentId() == null) {
                reachedRootLogin = "LOGIN".equals(cursor.code()) && "MENU".equals(cursor.type());
                break;
            }
            cursor = uiNodesById.get(cursor.parentId());
        }
        return reachedRootLogin;
    }

    /**
     * 由当前有效 UI 节点集合经 {@code sys_ui_api_mapping} 唯一推导获准调用的 {@code PROTECTED} API {@code operationId} 集合。
     *
     * <p>GRASP：信息专家（Information Expert）。严格落实单一赋权模型：无有效 UI 映射或 API 已停用一律拒绝。
     *
     * @param effectiveUiIds 当前有效 UI 资源 ID 集合
     * @param systemApis     目标系统已登记的受控 API 映射列表
     * @return 获准调用的后端 API {@code operationId} 集合
     */
    public static Set<String> deriveEffectiveApiOperationIds(
            Set<Long> effectiveUiIds,
            Collection<ApiMappingSpec> systemApis) {
        if (effectiveUiIds == null || effectiveUiIds.isEmpty()) {
            return Set.of();
        }
        Set<String> allowedOps = new LinkedHashSet<>();
        for (ApiMappingSpec api : systemApis) {
            if (!api.enabled()) {
                continue;
            }
            if ("PROTECTED".equals(api.accessPolicy())) {
                boolean hit = api.mappedUiIds() != null
                        && api.mappedUiIds().stream().anyMatch(effectiveUiIds::contains);
                if (hit) {
                    allowedOps.add(api.operationId());
                }
            }
        }
        return Collections.unmodifiableSet(allowedOps);
    }
}
