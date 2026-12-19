package com.xmu.rbac3.service.governance;

import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ProvenanceSystemSnapshot;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ProvenanceUiMeta;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.RoleSummaryRecord;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.NodeProvenanceDetailItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.ProvenancePathItem;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 纯内存多路径角色继承溯源（区分有效路径与因中间停用/父节点停用断开的路径）计算组件。
 *
 * <p>位于 {@code service.governance}，100% 纯 JDK 无框架与基础设施依赖，供用户有效权限核查与角色赋权溯源共用。
 */
final class ProvenanceAssemblerSupport {

    /**
     * 私有构造器，禁止实例化纯函数溯源计算工具类。
     *
     * <p>职责：封闭包内共享溯源计算类的实例化入口。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。将菱形多路径枚举与断路原因诊断收口于单一纯内存算法。
     */
    private ProvenanceAssemblerSupport() {
    }

    /**
     * 计算指定种子角色集合在目标业务系统每个 UI 资源节点上的全部继承路径（含有效传导与断路原因）及节点绑定 API 摘要。
     *
     * <p>职责：基于全局邻接表、角色启停状态与系统 UI 树结构推导每个节点的直接授权、有效授权与全部路径状态。
     * <p>GRASP：信息专家（Information Expert）。掌握完整图结构与节点父子树信息，可零 I/O 一次性推导整棵权限树的溯源详情。
     *
     * @param sysSnap        目标系统 UI 资源与角色直接授权快照
     * @param seedRoleIds    起始种子角色 ID 集合（单角色或用户直接指派角色列表）
     * @param subjectActive  被核查主体（如用户）当前是否处于活跃态
     * @param rolesById      全局角色摘要映射
     * @param enabledRoleIds 全局启用角色 ID 集合
     * @param adj            全局角色继承有向邻接表
     * @return 按系统节点顺序排列的节点多路径溯源列表
     */
    static List<NodeProvenanceDetailItem> computeProvenanceNodes(
            ProvenanceSystemSnapshot sysSnap,
            Collection<Long> seedRoleIds,
            boolean subjectActive,
            Map<Long, RoleSummaryRecord> rolesById,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> adj) {
        Map<Long, Set<Long>> directByRole = sysSnap.verifiedDirectGrantsByRole();
        boolean systemEnabled = "ENABLED".equals(sysSnap.systemStatus());
        Set<Long> directUiIds = new HashSet<>();
        for (Long seed : seedRoleIds) {
            directUiIds.addAll(directByRole.getOrDefault(seed, Set.of()));
        }

        // 从本系统有授权的角色向上找，跳过不可能产生来源的分支。保留停用角色以解释断路。
        List<Long> holders = directByRole.entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .map(Map.Entry::getKey)
                .toList();
        Set<Long> relevant = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(holders, adj);
        Map<Long, Set<Long>> relevantAdj = new LinkedHashMap<>();
        for (Long roleId : relevant) {
            Set<Long> juniors = adj.get(roleId);
            if (juniors != null) {
                relevantAdj.put(roleId, juniors.stream().filter(relevant::contains)
                        .collect(Collectors.toCollection(LinkedHashSet::new)));
            }
        }

        // 同一角色的全部授权共享不可变路径。只要有一条全启用路径，就计入有效授权候选。
        Map<Long, List<ProvenancePathItem>> pathsByUi = new LinkedHashMap<>();
        Set<Long> rawEnabledUnion = new LinkedHashSet<>();
        var allPathsByRole = enumerateAllSimplePaths(seedRoleIds, relevantAdj);
        for (var entry : allPathsByRole.entrySet()) {
            Set<Long> grants = directByRole.get(entry.getKey());
            if (grants == null || grants.isEmpty()) {
                continue;
            }
            boolean reachable = false;
            List<ProvenancePathItem> paths = new ArrayList<>(entry.getValue().size());
            for (List<Long> idPath : entry.getValue()) {
                List<String> codes = new ArrayList<>(idPath.size());
                String reason = null;
                boolean enabledPath = subjectActive && systemEnabled && !reachable;
                for (Long rid : idPath) {
                    enabledPath = enabledPath && enabledRoleIds.contains(rid);
                    RoleSummaryRecord r = rolesById.get(rid);
                    codes.add(r != null ? r.code() : String.valueOf(rid));
                    if (reason == null && (r == null || !"ENABLED".equals(r.status()))) {
                        reason = "角色「" + (r != null ? r.name() + " (" + r.code() + ")" : rid) + "」已停用";
                    }
                }
                reachable |= enabledPath;
                if (reason == null && !subjectActive) {
                    reason = "用户账号当前未处于活跃态";
                }
                if (reason == null && !systemEnabled) {
                    reason = "业务系统当前已停用";
                }
                paths.add(new ProvenancePathItem(List.copyOf(codes), reason == null, reason));
            }
            if (reachable) {
                rawEnabledUnion.addAll(grants);
            }
            for (Long uiId : grants) {
                pathsByUi.computeIfAbsent(uiId, k -> new ArrayList<>()).addAll(paths);
            }
        }

        Set<Long> effectiveUiIds = RbacDerivationAlgorithms.computeEffectiveUiIds(rawEnabledUnion, sysSnap.uiSpecs());
        Map<Long, ProvenanceUiMeta> uiById = sysSnap.uiNodesOrdered().stream()
                .collect(Collectors.toMap(ProvenanceUiMeta::id, u -> u, (a, b) -> a, LinkedHashMap::new));
        List<NodeProvenanceDetailItem> result = new ArrayList<>(sysSnap.uiNodesOrdered().size());
        for (ProvenanceUiMeta ui : sysSnap.uiNodesOrdered()) {
            boolean ancestorDis = hasDisabledAncestor(ui, uiById);
            boolean directlyGranted = directUiIds.contains(ui.id());
            boolean effectivelyGranted = effectiveUiIds.contains(ui.id());
            List<ProvenancePathItem> pathItems = pathsByUi.getOrDefault(ui.id(), List.of());
            if (!effectivelyGranted && !pathItems.isEmpty()) {
                String uiReason = !"ENABLED".equals(ui.status()) ? "该权限节点自身已停用"
                        : ancestorDis ? "上级目录或父菜单已停用" : "缺少顶层 LOGIN 或上级父菜单有效授权";
                // 角色、账号和系统的断路原因优先于 UI 原因。
                pathItems.replaceAll(path -> path.effective()
                        ? new ProvenancePathItem(path.roleCodes(), false, uiReason) : path);
            }

            result.add(new NodeProvenanceDetailItem(
                    ui.id(),
                    ui.parentId(),
                    ui.type(),
                    ui.code(),
                    ui.labelZh(),
                    ui.status(),
                    ancestorDis,
                    directlyGranted,
                    effectivelyGranted,
                    List.copyOf(pathItems),
                    List.copyOf(sysSnap.boundApisByUiId().getOrDefault(ui.id(), List.of()))));
        }
        return List.copyOf(result);
    }

    /**
     * 判断指定 UI 节点到根节点的祖先链上是否存在已停用父节点。
     */
    private static boolean hasDisabledAncestor(ProvenanceUiMeta node, Map<Long, ProvenanceUiMeta> uiById) {
        Set<Long> visited = new HashSet<>();
        visited.add(node.id());
        Long cursor = node.parentId();
        while (cursor != null && visited.add(cursor)) {
            ProvenanceUiMeta parent = uiById.get(cursor);
            if (parent == null || !"ENABLED".equals(parent.status())) {
                return true;
            }
            cursor = parent.parentId();
        }
        return false;
    }

    /**
     * 枚举从起始种子角色集合出发在全局继承图中的全部简单有向路径（含途经停用角色的路径）。
     */
    private static Map<Long, List<List<Long>>> enumerateAllSimplePaths(
            Collection<Long> seedRoleIds,
            Map<Long, Set<Long>> adj) {
        Map<Long, List<List<Long>>> result = new LinkedHashMap<>();
        for (Long seed : seedRoleIds) {
            if (seed == null) {
                continue;
            }
            List<Long> stack = new ArrayList<>();
            Set<Long> onPath = new HashSet<>();
            dfsSimplePaths(seed, adj, stack, onPath, result);
        }
        return result;
    }

    /**
     * 深度优先递归遍历并记录无环简单路径。
     */
    private static void dfsSimplePaths(
            long current,
            Map<Long, Set<Long>> adj,
            List<Long> stack,
            Set<Long> onPath,
            Map<Long, List<List<Long>>> out) {
        if (!onPath.add(current)) {
            return;
        }
        stack.add(current);
        out.computeIfAbsent(current, k -> new ArrayList<>()).add(List.copyOf(stack));
        for (Long junior : adj.getOrDefault(current, Set.of())) {
            dfsSimplePaths(junior, adj, stack, onPath, out);
        }
        stack.remove(stack.size() - 1);
        onPath.remove(current);
    }
}
