package com.xmu.rbac3.service.shared.policy;

import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.OperableSuperAdminSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.RootAdminCandidateSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 守护系统至少保留一名根部门可正常激活登录的超级管理员（{@code SUPER_ADMIN}）的纯领域底线策略（零 Spring 注解耦合）。
 */
public final class OperableSuperAdminPolicy {

    private final ConstraintRuleEngine constraintRuleEngine;

    /**
     * 注入纯契约约束评估引擎以验证候选超级管理员能否合法激活登录。
     *
     * <p>职责：持有约束评估引擎接口，用于验证候选超管的激活角色组合不违反权限中心已启用的动态会话约束。
     * <p>GRASP：多态（Polymorphism）。通过契约接口评估动态约束（DSD / DYNAMIC_CO / SESSION_ROLE_COUNT），保持策略与具体注册表解耦。
     *
     * @param constraintRuleEngine 约束评估引擎契约
     */
    public OperableSuperAdminPolicy(ConstraintRuleEngine constraintRuleEngine) {
        this.constraintRuleEngine = Objects.requireNonNull(constraintRuleEngine, "constraintRuleEngine must not be null");
    }

    /**
     * 裁决快照中是否至少仍有一名根部门活动用户可在 {@code rbac-center} 合法激活 {@code SUPER_ADMIN} 并通过 {@code LOGIN} 根菜单与动态约束校验。
     *
     * <p>职责：核验 {@code rbac-center} 系统与 {@code SUPER_ADMIN} 角色启用态、顶层 {@code LOGIN} 根菜单有效性，
     * 以及是否存在至少一名根部门活动用户能通过某个直接角色激活出 {@code SUPER_ADMIN}；否则抛出 {@code LAST_SUPER_ADMIN} 回滚事务。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。将“可操作超管”的四项充要条件集中在一处纯业务策略内，
     * 不混入 SQL 查询或审计副作用。
     *
     * @param snapshot 权限中心超管底线快照
     */
    public void assertAtLeastOneOperableSuperAdminRemains(OperableSuperAdminSnapshot snapshot) {
        if (!snapshot.rbacCenterEnabled()
                || snapshot.superAdminRoleId() == null
                || !snapshot.enabledRoleIds().contains(snapshot.superAdminRoleId())) {
            throw new BusinessException(BusinessErrorCode.LAST_SUPER_ADMIN, "必须保留启用态 rbac-center 与内置 SUPER_ADMIN 角色");
        }
        long superRoleId = snapshot.superAdminRoleId();
        Long loginRootId = snapshot.centerUiNodes().values().stream()
                .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                .map(UiNodeSpec::id)
                .findFirst()
                .orElse(null);
        if (loginRootId == null) {
            throw new BusinessException(BusinessErrorCode.LAST_SUPER_ADMIN, "rbac-center 顶层 LOGIN 根菜单不可失效");
        }

        for (RootAdminCandidateSnapshot candidate : snapshot.activeRootDepartmentUsers()) {
            for (Long directRole : candidate.directEnabledRoleIds()) {
                Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                        List.of(directRole), snapshot.enabledRoleIds(), snapshot.globalAdjacency());
                if (!closure.contains(superRoleId)) {
                    continue;
                }
                Set<Long> rawUi = new LinkedHashSet<>();
                for (Long roleInClosure : closure) {
                    rawUi.addAll(snapshot.centerDirectGrants().getOrDefault(roleInClosure, Set.of()));
                }
                Set<Long> effectiveUi = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, snapshot.centerUiNodes());
                if (!effectiveUi.contains(loginRootId)) {
                    continue;
                }
                ConstraintEvaluationContext dynCtx = new ConstraintEvaluationContext(
                        "rbac-center", snapshot.enabledRoleIds(), Map.of(), Map.of(), Map.of(), Set.of(directRole), closure);
                if (constraintRuleEngine.evaluateRules(
                        snapshot.centerEnabledSwitches(), snapshot.centerRules(), EnforcementPhase.DYNAMIC_SESSION, dynCtx).isEmpty()) {
                    return;
                }
            }
        }
        throw new BusinessException(
                BusinessErrorCode.LAST_SUPER_ADMIN,
                "操作被拒绝：系统必须至少保留一名根部门可正常激活登录的超级管理员（SUPER_ADMIN）");
    }
}
