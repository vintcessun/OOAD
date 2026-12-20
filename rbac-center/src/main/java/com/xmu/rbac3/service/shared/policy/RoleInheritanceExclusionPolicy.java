package com.xmu.rbac3.service.shared.policy;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** 在候选图中逐个检查单角色，独立于用户是否已获指派、当前会话激活了哪些其他角色。 */
final class RoleInheritanceExclusionPolicy {
    private final Map<Long, Set<Long>> graph;
    private final Map<Long, String> codes;
    private final Set<Long> enabled;
    private final Map<Long, Set<Long>> closures = new HashMap<>();

    RoleInheritanceExclusionPolicy(Map<Long, Set<Long>> graph, Map<Long, String> codes, Set<Long> enabled) {
        this.graph = graph;
        this.codes = codes;
        this.enabled = enabled;
    }

    Set<Long> closure(long role) {
        return closures.computeIfAbsent(role, id ->
                RbacDerivationAlgorithms.computeEnabledClosure(List.of(id), enabled, graph));
    }

    void check(List<ConstraintRuleSpec> rules, Set<String> switches, Set<Long> candidates,
               BusinessErrorCode error) {
        for (ConstraintRuleSpec rule : rules) {
            if (!rule.enabled() || !switches.contains(rule.key().switchCategory())
                    || !("SSD".equals(rule.scope()) || "DSD".equals(rule.scope()))) continue;
            // 只可能是成员本人或其祖先命中多个成员。停用路径由有效闭包裁剪。
            Set<Long> ancestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(rule.memberRoleIds(), graph);
            for (long role : new TreeSet<>(ancestors)) {
                if (!candidates.contains(role)) continue;
                Set<Long> effective = closure(role);
                long hits = UserRoleConstraintEvaluators.mutualExclusionHits(rule, effective);
                if (hits > rule.maxCount()) throw conflict(rule, role, effective, error);
            }
        }
    }

    private BusinessException conflict(ConstraintRuleSpec rule, long role, Set<Long> effective, BusinessErrorCode error) {
        List<Long> members = rule.memberRoleIds().stream().filter(effective::contains).sorted().toList();
        List<List<Long>> paths = shortestPaths(role, effective, members);
        String routes = paths.stream().map(path -> path.stream().map(codes::get)
                .collect(Collectors.joining(" → "))).collect(Collectors.joining("，"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("scope", rule.scope());
        details.put("systemCode", rule.systemCode());
        details.put("ruleCode", rule.code());
        details.put("ruleName", rule.name());
        details.put("roleId", role);
        details.put("roleCode", codes.get(role));
        details.put("memberRoleIds", members);
        details.put("memberRoleCodes", members.stream().map(codes::get).toList());
        details.put("inheritancePaths", paths);
        details.put("hitCount", members.size());
        details.put("maxCount", rule.maxCount());
        String reason = "SSD".equals(rule.scope()) ? "全局分配" : "系统 " + rule.systemCode() + " 单独激活";
        return new BusinessException(error, reason + "角色 " + codes.get(role) + " 将违反 " + rule.scope()
                + "「" + rule.name() + " / " + rule.code() + "」，命中 " + members.size() + " 个互斥角色，上限 "
                + rule.maxCount() + "。继承路径 " + routes, details);
    }

    /** 仅在拒绝时回溯，每个命中角色保留一条最短有效路径，避免枚举所有菱形组合。 */
    private List<List<Long>> shortestPaths(long root, Set<Long> effective, List<Long> targets) {
        Map<Long, Long> parent = new HashMap<>();
        ArrayDeque<Long> pending = new ArrayDeque<>();
        pending.add(root);
        parent.put(root, root);
        while (!pending.isEmpty()) {
            long current = pending.removeFirst();
            for (long child : new TreeSet<>(graph.getOrDefault(current, Set.of()))) {
                if (effective.contains(child) && parent.putIfAbsent(child, current) == null) pending.addLast(child);
            }
        }
        List<List<Long>> result = new ArrayList<>();
        for (long target : targets) {
            List<Long> path = new ArrayList<>();
            for (long id = target; id != root; id = parent.get(id)) path.add(id);
            path.add(root);
            Collections.reverse(path);
            result.add(List.copyOf(path));
        }
        return List.copyOf(result);
    }
}
