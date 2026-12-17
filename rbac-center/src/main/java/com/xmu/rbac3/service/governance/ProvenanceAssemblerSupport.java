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
        Map<Long, List<List<Long>>> allPathsByRole = enumerateAllSimplePaths(seedRoleIds, adj);
        Map<Long, Set<Long>> directByRole = sysSnap.verifiedDirectGrantsByRole();
        Set<Long> seedSet = new HashSet<>(seedRoleIds);
        boolean systemEnabled = "ENABLED".equals(sysSnap.systemStatus());

        Set<Long> enabledSeeds = seedRoleIds.stream()
                .filter(enabledRoleIds::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> enabledClosure = (subjectActive && systemEnabled)
                ? RbacDerivationAlgorithms.computeEnabledClosure(enabledSeeds, enabledRoleIds, adj)
                : Set.of();
        Set<Long> rawEnabledUnion = new LinkedHashSet<>();
        for (Long rid : enabledClosure) {
            rawEnabledUnion.addAll(directByRole.getOrDefault(rid, Set.of()));
        }
        Set<Long> effectiveUiIds = (subjectActive && systemEnabled)
                ? RbacDerivationAlgorithms.computeEffectiveUiIds(rawEnabledUnion, sysSnap.uiSpecs())
                : Set.of();

        Map<Long, ProvenanceUiMeta> uiById = sysSnap.uiNodesOrdered().stream()
                .collect(Collectors.toMap(ProvenanceUiMeta::id, u -> u, (a, b) -> a, LinkedHashMap::new));

        List<NodeProvenanceDetailItem> result = new ArrayList<>(sysSnap.uiNodesOrdered().size());
        for (ProvenanceUiMeta ui : sysSnap.uiNodesOrdered()) {
            boolean ancestorDis = hasDisabledAncestor(ui, uiById);
            boolean directlyGranted = seedSet.stream()
                    .anyMatch(rid -> directByRole.getOrDefault(rid, Set.of()).contains(ui.id()));
            boolean effectivelyGranted = effectiveUiIds.contains(ui.id());

            List<ProvenancePathItem> pathItems = new ArrayList<>();
            for (Map.Entry<Long, List<List<Long>>> entry : allPathsByRole.entrySet()) {
                long holderRoleId = entry.getKey();
                if (!directByRole.getOrDefault(holderRoleId, Set.of()).contains(ui.id())) {
                    continue;
                }
                for (List<Long> idPath : entry.getValue()) {
                    List<String> codes = new ArrayList<>(idPath.size());
                    String disabledRoleHint = null;
                    for (Long rid : idPath) {
                        RoleSummaryRecord r = rolesById.get(rid);
                        codes.add(r != null ? r.code() : String.valueOf(rid));
                        if (disabledRoleHint == null && (r == null || !"ENABLED".equals(r.status()))) {
                            disabledRoleHint = "角色「" + (r != null ? r.name() + " (" + r.code() + ")" : rid) + "」已停用";
                        }
                    }
                    String brokenReason = disabledRoleHint;
                    if (brokenReason == null && !subjectActive) {
                        brokenReason = "用户账号当前未处于活跃态";
                    }
                    if (brokenReason == null && !systemEnabled) {
                        brokenReason = "业务系统当前已停用";
                    }
                    if (brokenReason == null && !"ENABLED".equals(ui.status())) {
                        brokenReason = "该权限节点自身已停用";
                    }
                    if (brokenReason == null && ancestorDis) {
                        brokenReason = "上级目录或父菜单已停用";
                    }
                    if (brokenReason == null && !effectivelyGranted) {
                        brokenReason = "缺少顶层 LOGIN 或上级父菜单有效授权";
                    }
                    pathItems.add(new ProvenancePathItem(List.copyOf(codes), brokenReason == null, brokenReason));
                }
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
