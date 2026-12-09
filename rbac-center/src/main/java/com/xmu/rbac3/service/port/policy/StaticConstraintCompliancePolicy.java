package com.xmu.rbac3.service.port.policy;

import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.SystemStaticConstraintSnapshot;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.UserDirectRoleSnapshot;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * RBAC2 全局静态用户-角色约束与多系统角色-权限约束的纯业务合规裁决策略。
 *
 * <p>设计迁移说明：原实现将快照读取与业务抛错混合在持久化底座中；现拆分为“持久化加载器读取 {@link GlobalStaticComplianceSnapshot}
 * + 本策略类做纯内存规则裁决”，使规则演进不再牵动数据访问层。
 */
@Component
public class StaticConstraintCompliancePolicy {

    private final ConstraintEvaluatorRegistry constraintEvaluatorRegistry;

    /**
     * 装配多态约束评估器注册表。
     *
     * <p>职责：持有开放扩展的 RBAC2 约束评估器分派中心，供静态变更阶段执行规则核验。
     * <p>GRASP：多态（Polymorphism）与保护变化（Protected Variations）。策略自身不按 {@code scope} 硬编码分支，
     * 新增第 12 种约束子作用域时本类无需改动。
     *
     * @param constraintEvaluatorRegistry 约束评估器注册表
     */
    public StaticConstraintCompliancePolicy(ConstraintEvaluatorRegistry constraintEvaluatorRegistry) {
        this.constraintEvaluatorRegistry = constraintEvaluatorRegistry;
    }

    /**
     * 基于候选角色继承邻接表与可选的单角色直接 UI 授权覆写，裁决全部启用系统是否满足静态约束与角色-权限约束。
     *
     * <p>职责：在纯内存快照上计算各用户的有效角色闭包、各角色的静态持有人集合及各系统角色有效 UI 集合，
     * 委托 {@link ConstraintEvaluatorRegistry} 执行 {@link EnforcementPhase#STATIC_MUTATION} 校验；一旦违规立即抛出指定业务错误码。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。围绕不可变快照一次性完成闭包推导与合规判定，
     * 不掺杂任何数据库查询、行锁或缓存失效副作用。
     *
     * @param snapshot            从权威关系库验签加载的全局静态合规快照
     * @param candidateAdjacency  拟生效的全局角色继承邻接表
     * @param overrideSystemId    若本次操作为单角色系统赋权，则为被覆写系统 ID；否则为 {@code null}
     * @param overrideRoleId      若本次操作为单角色系统赋权，则为被覆写角色 ID；否则为 {@code null}
     * @param overrideDirectUiIds 若本次操作为单角色系统赋权，则为拟生效的直接 UI ID 集合；否则为 {@code null}
     * @param violationCode       发生违规时抛出的语义化业务错误码
     */
    public void assertAllEnabledSystemsCompliant(
            GlobalStaticComplianceSnapshot snapshot,
            Map<Long, Set<Long>> candidateAdjacency,
            Long overrideSystemId,
            Long overrideRoleId,
            Set<Long> overrideDirectUiIds,
            BusinessErrorCode violationCode) {
        Map<Long, Set<Long>> staticUserClosures = new HashMap<>();
        Map<Long, Set<Long>> staticRoleHolders = new HashMap<>();
        for (UserDirectRoleSnapshot user : snapshot.nonDeletedUsers()) {
            Set<Long> enabledClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                    user.directRoleIds(), snapshot.enabledRoleIds(), candidateAdjacency);
            staticUserClosures.put(user.userId(), enabledClosure);

            // ROLE_HOLDER_COUNT 规则在目标角色处于 DISABLED 时仍统计其静态持有人，防止重新启用时突破人数上限
            Set<Long> holderClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                    user.directRoleIds(), snapshot.allRoleIds(), candidateAdjacency);
            for (Long heldRoleId : holderClosure) {
                staticRoleHolders.computeIfAbsent(heldRoleId, k -> new HashSet<>()).add(user.userId());
            }
        }

        for (SystemStaticConstraintSnapshot system : snapshot.enabledSystems()) {
            if (system.rules().isEmpty()) {
                continue;
            }
            Map<Long, Set<Long>> directGrants = new HashMap<>(system.directGrantsByRole());
            if (Objects.equals(overrideSystemId, system.systemId()) && overrideRoleId != null) {
                directGrants.put(overrideRoleId, overrideDirectUiIds == null ? Set.of() : overrideDirectUiIds);
            }
            Map<Long, Set<Long>> roleEffectiveUi = new HashMap<>();
            for (Long roleId : snapshot.enabledRoleIds()) {
                Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                        List.of(roleId), snapshot.enabledRoleIds(), candidateAdjacency);
                Set<Long> rawUnion = new LinkedHashSet<>();
                for (Long reachableRole : closure) {
                    rawUnion.addAll(directGrants.getOrDefault(reachableRole, Set.of()));
                }
                roleEffectiveUi.put(roleId, RbacDerivationAlgorithms.computeEffectiveUiIds(rawUnion, system.uiNodes()));
            }
            ConstraintEvaluationContext evalCtx = new ConstraintEvaluationContext(
                    system.systemCode(),
                    snapshot.enabledRoleIds(),
                    staticUserClosures,
                    staticRoleHolders,
                    roleEffectiveUi,
                    Set.of(),
                    Set.of());
            List<ConstraintViolationDetail> violations = constraintEvaluatorRegistry.evaluateRules(
                    system.enabledSwitchCategories(), system.rules(), EnforcementPhase.STATIC_MUTATION, evalCtx);
            if (!violations.isEmpty()) {
                ConstraintViolationDetail first = violations.get(0);
                throw new BusinessException(
                        violationCode,
                        first.messageZh(),
                        Map.of(
                                "systemCode", system.systemCode(),
                                "ruleCode", first.ruleCode(),
                                "ruleName", first.ruleName(),
                                "scope", first.key().scope()));
            }
        }
    }
}
