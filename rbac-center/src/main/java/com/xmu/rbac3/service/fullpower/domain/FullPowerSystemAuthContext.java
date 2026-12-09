package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.io.Serializable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * FullPower 专属目标业务系统鉴权、UI 树与动态会话约束上下文值对象。
 */
public record FullPowerSystemAuthContext(
        long systemId,
        String systemCode,
        boolean systemEnabled,
        Set<Long> enabledRoleIds,
        Map<Long, Set<Long>> globalAdjacency,
        Map<Long, UiNodeSpec> systemUiNodes,
        Map<Long, Set<Long>> systemDirectGrants,
        Set<String> enabledSwitchCategories,
        List<ConstraintRuleSpec> systemRules
) implements Serializable {

    /**
     * 防御性复制系统鉴权上下文内的全部集合与映射。
     */
    public FullPowerSystemAuthContext {
        enabledRoleIds = Set.copyOf(enabledRoleIds);
        globalAdjacency = Map.copyOf(globalAdjacency);
        systemUiNodes = Map.copyOf(systemUiNodes);
        systemDirectGrants = Map.copyOf(systemDirectGrants);
        enabledSwitchCategories = Set.copyOf(enabledSwitchCategories);
        systemRules = List.copyOf(systemRules);
    }

    /**
     * 计算指定用户在当前业务系统可激活的直接指派角色集合 {@code R_activatable(u, S)}。
     *
     * <p>职责：过滤用户直接角色，仅保留自身启用且在当前系统展开有效 UI 非空的直接角色。
     * <p>GRASP：信息专家（Information Expert）。上下文自身持有继承邻接表、UI 树与系统赋权快照。
     *
     * @param directAssigned 用户直接指派角色 ID 集合
     * @return 可激活直接角色 ID 集合
     */
    public Set<Long> computeActivatableDirectRoles(Set<Long> directAssigned) {
        Set<Long> activatable = new LinkedHashSet<>();
        for (Long rid : directAssigned) {
            if (!enabledRoleIds.contains(rid)) {
                continue;
            }
            Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                    List.of(rid), enabledRoleIds, globalAdjacency);
            if (!effectiveUi(closure).isEmpty()) {
                activatable.add(rid);
            }
        }
        return Set.copyOf(activatable);
    }

    /**
     * 在登录阶段为用户选定并验证目标系统的初始激活直接角色集合。
     *
     * <p>职责：核验显式指定激活集或自动回退选取无 DSD 冲突的默认合法子集，确保包含顶层 {@code LOGIN} 根菜单且通过全部动态会话约束。
     * <p>GRASP：信息专家（Information Expert）与多态（Polymorphism）。通过 {@link ConstraintEvaluatorRegistry} 多态校验动态会话约束。
     *
     * @param directAssignedRoles   用户经验签的直接指派角色集合
     * @param explicitActiveRoleIds 客户端可选指定的激活角色列表
     * @param registry              多态约束评估器注册表
     * @return 经校验合法的初始直接激活角色 ID 列表
     */
    public List<Long> selectInitialRolesForLogin(
            Set<Long> directAssignedRoles,
            List<Long> explicitActiveRoleIds,
            ConstraintEvaluatorRegistry registry) {
        Long loginRootId = findEnabledLoginRoot();
        Set<Long> activatable = computeActivatableDirectRoles(directAssignedRoles);

        if (explicitActiveRoleIds != null) {
            if (explicitActiveRoleIds.isEmpty()) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "登录激活角色集合不能为空");
            }
            Set<Long> chosen = new LinkedHashSet<>(explicitActiveRoleIds);
            assertAllActivatable(chosen, activatable);
            Set<Long> effRoles = RbacDerivationAlgorithms.computeEnabledClosure(chosen, enabledRoleIds, globalAdjacency);
            if (!effectiveUi(effRoles).contains(loginRootId)) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "所选激活角色不含目标系统顶层 LOGIN 根权限");
            }
            assertDynamicCompliant(chosen, effRoles, registry);
            return List.copyOf(chosen);
        }

        if (activatable.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "用户在目标系统无任何可激活角色");
        }
        Set<Long> fullEff = RbacDerivationAlgorithms.computeEnabledClosure(activatable, enabledRoleIds, globalAdjacency);
        Set<Long> fullUi = effectiveUi(fullEff);
        if (fullUi.contains(loginRootId) && dynamicViolations(activatable, fullEff, registry).isEmpty()) {
            return List.copyOf(activatable);
        }
        for (Long single : activatable) {
            Set<Long> singleSet = Set.of(single);
            Set<Long> singleEff = RbacDerivationAlgorithms.computeEnabledClosure(singleSet, enabledRoleIds, globalAdjacency);
            if (effectiveUi(singleEff).contains(loginRootId)
                    && dynamicViolations(singleSet, singleEff, registry).isEmpty()) {
                return List.of(single);
            }
        }
        List<Long> ordered = List.copyOf(activatable);
        for (int i = 0; i < ordered.size(); i++) {
            for (int j = i + 1; j < ordered.size(); j++) {
                Set<Long> pair = new LinkedHashSet<>(List.of(ordered.get(i), ordered.get(j)));
                Set<Long> pairEff = RbacDerivationAlgorithms.computeEnabledClosure(pair, enabledRoleIds, globalAdjacency);
                if (effectiveUi(pairEff).contains(loginRootId)
                        && dynamicViolations(pair, pairEff, registry).isEmpty()) {
                    return List.copyOf(pair);
                }
            }
        }
        if (!fullUi.contains(loginRootId)) {
            throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "用户在目标系统缺少顶层 LOGIN 根权限");
        }
        assertDynamicCompliant(activatable, fullEff, registry);
        return List.copyOf(activatable);
    }

    /**
     * 校验会话运行期切换的目标直接激活角色集合（允许空集安全降权，非空集必须属于可激活直接角色且含 {@code LOGIN} 根菜单）。
     *
     * <p>职责：拦截越权激活未直接指派的继承子角色并强制核验动态会话约束。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param verifiedDirectAssignedRoles 用户经验签的直接指派角色集合
     * @param requestedSet                请求切换的目标直接激活角色集合
     * @param registry                    多态约束评估器注册表
     */
    public void validateReplacementActiveRoles(
            Set<Long> verifiedDirectAssignedRoles,
            Set<Long> requestedSet,
            ConstraintEvaluatorRegistry registry) {
        if (!systemEnabled) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，禁止切换会话角色");
        }
        Long loginRootId = findEnabledLoginRoot();
        Set<Long> activatable = computeActivatableDirectRoles(verifiedDirectAssignedRoles);
        assertAllActivatable(requestedSet, activatable);

        Set<Long> effClosure = RbacDerivationAlgorithms.computeEnabledClosure(requestedSet, enabledRoleIds, globalAdjacency);
        if (!requestedSet.isEmpty() && !effectiveUi(effClosure).contains(loginRootId)) {
            throw new BusinessException(
                    BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING,
                    "非空激活角色集合在目标系统必须包含顶层 LOGIN 根权限");
        }
        assertDynamicCompliant(requestedSet, effClosure, registry);
    }

    /**
     * 断言请求集合中的每个角色均属于当前系统可激活的直接指派角色。
     *
     * @param requested   请求激活角色集合
     * @param activatable 可激活直接角色全集
     */
    private static void assertAllActivatable(Set<Long> requested, Set<Long> activatable) {
        for (Long rid : requested) {
            if (!activatable.contains(rid)) {
                throw new BusinessException(
                        BusinessErrorCode.ROLE_NOT_ACTIVATABLE,
                        "角色 ID=" + rid + " 非用户直接指派的可激活角色（禁止跳过父角色直接激活继承子角色）");
            }
        }
    }

    /**
     * 计算指定角色闭包在本系统展开并裁剪后的有效 UI 资源 ID 集合。
     *
     * @param roleClosure 有效角色闭包
     * @return 有效 UI 资源 ID 集合
     */
    private Set<Long> effectiveUi(Set<Long> roleClosure) {
        Set<Long> raw = new LinkedHashSet<>();
        for (Long rid : roleClosure) {
            raw.addAll(systemDirectGrants.getOrDefault(rid, Set.of()));
        }
        return RbacDerivationAlgorithms.computeEffectiveUiIds(raw, systemUiNodes);
    }

    /**
     * 查找当前系统中处于启用态的顶层 {@code LOGIN} 根菜单 ID。
     *
     * @return 顶层 {@code LOGIN} 根菜单主键 ID
     */
    private Long findEnabledLoginRoot() {
        return systemUiNodes.values().stream()
                .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                .map(UiNodeSpec::id)
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "目标系统 " + systemCode + " 顶层 LOGIN 根菜单未启用"));
    }

    /**
     * 调用多态注册表计算指定会话激活组合触发的动态约束违规列表。
     *
     * @param activeDirect     候选直接激活角色集合
     * @param effectiveClosure 候选有效角色闭包
     * @param registry         约束评估器注册表
     * @return 违规明细列表
     */
    private List<ConstraintViolationDetail> dynamicViolations(
            Set<Long> activeDirect,
            Set<Long> effectiveClosure,
            ConstraintEvaluatorRegistry registry) {
        ConstraintEvaluationContext ctx = new ConstraintEvaluationContext(
                systemCode, enabledRoleIds, Map.of(), Map.of(), Map.of(), activeDirect, effectiveClosure);
        return registry.evaluateRules(
                enabledSwitchCategories, systemRules, EnforcementPhase.DYNAMIC_SESSION, ctx);
    }

    /**
     * 断言候选会话激活组合满足全部已开启的动态会话约束，否则抛出 {@code 409 SESSION_CONSTRAINT_VIOLATION}。
     *
     * @param activeDirect     候选直接激活角色集合
     * @param effectiveClosure 候选有效角色闭包
     * @param registry         约束评估器注册表
     */
    private void assertDynamicCompliant(
            Set<Long> activeDirect,
            Set<Long> effectiveClosure,
            ConstraintEvaluatorRegistry registry) {
        List<ConstraintViolationDetail> violations = dynamicViolations(activeDirect, effectiveClosure, registry);
        if (!violations.isEmpty()) {
            ConstraintViolationDetail first = violations.get(0);
            throw new BusinessException(
                    BusinessErrorCode.SESSION_CONSTRAINT_VIOLATION,
                    first.messageZh(),
                    Map.of("ruleCode", first.ruleCode(), "ruleName", first.ruleName(), "scope", first.key().scope()));
        }
    }
}
