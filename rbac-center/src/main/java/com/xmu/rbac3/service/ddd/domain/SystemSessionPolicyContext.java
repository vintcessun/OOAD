package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DDD 领域策略上下文：目标业务系统的会话激活策略上下文值对象（仅依赖 {@link ConstraintRuleEngine} 契约接口，零具体实现耦合）。
 */
public record SystemSessionPolicyContext(
        long systemId,
        String systemCode,
        boolean systemEnabled,
        Set<Long> enabledRoleIds,
        Map<Long, Set<Long>> globalAdjacency,
        Map<Long, UiNodeSpec> systemUiNodes,
        Map<Long, Set<Long>> systemDirectGrants,
        Set<String> enabledSwitchCategories,
        List<ConstraintRuleSpec> systemRules
) {
    /**
     * 防御性复制系统会话策略上下文内的全部集合状态。
     */
    public SystemSessionPolicyContext {
        enabledRoleIds = Set.copyOf(enabledRoleIds);
        globalAdjacency = Map.copyOf(globalAdjacency);
        systemUiNodes = Map.copyOf(systemUiNodes);
        systemDirectGrants = Map.copyOf(systemDirectGrants);
        enabledSwitchCategories = Set.copyOf(enabledSwitchCategories);
        systemRules = List.copyOf(systemRules);
    }

    /**
     * 断言目标业务系统处于启用态，否则抛出 {@code FORBIDDEN}。
     */
    public void assertSystemEnabled() {
        if (!systemEnabled) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用");
        }
    }

    /**
     * 计算指定用户在当前业务系统的可激活直接角色集合 {@code R_activatable(u, S)}。
     *
     * @param directAssignedRoles 用户经 HMAC 验签的直接指派角色 ID 集合
     * @return 可在当前系统被会话激活的直接角色 ID 集合
     */
    public Set<Long> computeActivatableDirectRoles(Set<Long> directAssignedRoles) {
        Set<Long> activatable = new LinkedHashSet<>();
        for (Long rid : directAssignedRoles) {
            if (!enabledRoleIds.contains(rid)) {
                continue;
            }
            Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                    List.of(rid), enabledRoleIds, globalAdjacency);
            if (!effectiveUiIds(closure).isEmpty()) {
                activatable.add(rid);
            }
        }
        return Set.copyOf(activatable);
    }

    /**
     * 在登录阶段选定并验证初始激活的直接指派角色集合，强制核验直接角色限制、{@code LOGIN} 根权限与动态会话约束。
     *
     * @param directAssignedRoles   用户直接指派角色集合
     * @param explicitActiveRoleIds 客户端可选指定的激活角色列表
     * @param ruleEngine            多态约束评估引擎契约
     * @return 经校验合法的初始直接激活角色 ID 列表
     */
    public List<Long> selectInitialLoginRoles(
            Set<Long> directAssignedRoles,
            List<Long> explicitActiveRoleIds,
            ConstraintRuleEngine ruleEngine) {
        assertSystemEnabled();
        Long loginRootId = requireEnabledLoginRootId();
        Set<Long> activatable = computeActivatableDirectRoles(directAssignedRoles);

        if (explicitActiveRoleIds != null) {
            if (explicitActiveRoleIds.isEmpty()) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "登录激活角色集合不能为空");
            }
            Set<Long> chosen = new LinkedHashSet<>(explicitActiveRoleIds);
            assertSubsetOfActivatable(chosen, activatable);
            Set<Long> effRoles = RbacDerivationAlgorithms.computeEnabledClosure(chosen, enabledRoleIds, globalAdjacency);
            if (!effectiveUiIds(effRoles).contains(loginRootId)) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "所选激活角色不含目标系统顶层 LOGIN 根权限");
            }
            assertDynamicCompliant(chosen, effRoles, ruleEngine);
            return List.copyOf(chosen);
        }

        if (activatable.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "用户在目标系统无任何可激活角色");
        }
        Set<Long> fullEff = RbacDerivationAlgorithms.computeEnabledClosure(activatable, enabledRoleIds, globalAdjacency);
        Set<Long> fullUi = effectiveUiIds(fullEff);
        if (fullUi.contains(loginRootId) && dynamicViolations(activatable, fullEff, ruleEngine).isEmpty()) {
            return List.copyOf(activatable);
        }
        for (Long single : activatable) {
            Set<Long> singleSet = Set.of(single);
            Set<Long> singleEff = RbacDerivationAlgorithms.computeEnabledClosure(singleSet, enabledRoleIds, globalAdjacency);
            if (effectiveUiIds(singleEff).contains(loginRootId)
                    && dynamicViolations(singleSet, singleEff, ruleEngine).isEmpty()) {
                return List.of(single);
            }
        }
        List<Long> ordered = List.copyOf(activatable);
        for (int i = 0; i < ordered.size(); i++) {
            for (int j = i + 1; j < ordered.size(); j++) {
                Set<Long> pair = new LinkedHashSet<>(List.of(ordered.get(i), ordered.get(j)));
                Set<Long> pairEff = RbacDerivationAlgorithms.computeEnabledClosure(pair, enabledRoleIds, globalAdjacency);
                if (effectiveUiIds(pairEff).contains(loginRootId)
                        && dynamicViolations(pair, pairEff, ruleEngine).isEmpty()) {
                    return List.copyOf(pair);
                }
            }
        }
        if (!fullUi.contains(loginRootId)) {
            throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "用户在目标系统缺少顶层 LOGIN 根权限");
        }
        assertDynamicCompliant(activatable, fullEff, ruleEngine);
        return List.copyOf(activatable);
    }

    /**
     * 校验会话运行期切换的目标直接角色集合（允许空集安全降权，非空集合必须属于可激活直接角色且含 {@code LOGIN} 根菜单）。
     *
     * @param directAssignedRoles  用户经验签的直接指派角色集合
     * @param requestedDirectRoles 请求切换的目标直接激活角色集合
     * @param ruleEngine           多态约束评估引擎契约
     */
    public void validateReplacementRoles(
            Set<Long> directAssignedRoles,
            Set<Long> requestedDirectRoles,
            ConstraintRuleEngine ruleEngine) {
        assertSystemEnabled();
        Long loginRootId = requireEnabledLoginRootId();
        Set<Long> activatable = computeActivatableDirectRoles(directAssignedRoles);
        assertSubsetOfActivatable(requestedDirectRoles, activatable);

        Set<Long> effRoles = RbacDerivationAlgorithms.computeEnabledClosure(
                requestedDirectRoles, enabledRoleIds, globalAdjacency);
        if (!requestedDirectRoles.isEmpty() && !effectiveUiIds(effRoles).contains(loginRootId)) {
            throw new BusinessException(
                    BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING,
                    "非空激活角色集合必须包含目标系统顶层 LOGIN 根权限");
        }
        assertDynamicCompliant(requestedDirectRoles, effRoles, ruleEngine);
    }

    /**
     * 断言请求激活的每个角色均属于当前系统可激活的直接指派角色子集。
     */
    private void assertSubsetOfActivatable(Set<Long> requested, Set<Long> activatable) {
        for (Long r : requested) {
            if (!activatable.contains(r)) {
                throw new BusinessException(
                        BusinessErrorCode.ROLE_NOT_ACTIVATABLE,
                        "角色 ID=" + r + " 非用户直接指派的可激活角色（禁止跳过父角色直接激活继承子角色）");
            }
        }
    }

    /**
     * 计算指定角色闭包在本系统展开并经祖先链裁剪后的有效 UI 资源 ID 集合。
     */
    private Set<Long> effectiveUiIds(Set<Long> roleClosure) {
        Set<Long> raw = new LinkedHashSet<>();
        for (Long rid : roleClosure) {
            raw.addAll(systemDirectGrants.getOrDefault(rid, Set.of()));
        }
        return RbacDerivationAlgorithms.computeEffectiveUiIds(raw, systemUiNodes);
    }

    /**
     * 查找当前系统中处于启用态的顶层 {@code LOGIN} 根菜单 ID。
     */
    private Long requireEnabledLoginRootId() {
        return systemUiNodes.values().stream()
                .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                .map(UiNodeSpec::id)
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "目标系统 LOGIN 根菜单未启用"));
    }

    /**
     * 调用约束评估引擎契约计算候选会话激活组合在当前系统触发的动态会话约束违规列表。
     */
    private List<ConstraintViolationDetail> dynamicViolations(
            Set<Long> activeDirect,
            Set<Long> effectiveClosure,
            ConstraintRuleEngine ruleEngine) {
        ConstraintEvaluationContext ctx = new ConstraintEvaluationContext(
                systemCode, enabledRoleIds, Map.of(), Map.of(), Map.of(), activeDirect, effectiveClosure);
        return ruleEngine.evaluateRules(enabledSwitchCategories, systemRules, EnforcementPhase.DYNAMIC_SESSION, ctx);
    }

    /**
     * 断言候选会话激活组合满足全部已开启的动态会话约束，否则抛出 {@code SESSION_CONSTRAINT_VIOLATION}。
     */
    private void assertDynamicCompliant(
            Set<Long> activeDirect,
            Set<Long> effectiveClosure,
            ConstraintRuleEngine ruleEngine) {
        List<ConstraintViolationDetail> violations = dynamicViolations(activeDirect, effectiveClosure, ruleEngine);
        if (!violations.isEmpty()) {
            ConstraintViolationDetail first = violations.get(0);
            throw new BusinessException(
                    BusinessErrorCode.SESSION_CONSTRAINT_VIOLATION,
                    first.messageZh(),
                    Map.of("ruleCode", first.ruleCode(), "ruleName", first.ruleName(), "scope", first.key().scope()));
        }
    }
}
