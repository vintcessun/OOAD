package com.xmu.rbac3.service.shared.policy;

import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SessionAuthzInputSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 单会话动态约束评估、可激活直接角色计算与有效 UI/API 授权推导的纯领域策略（零 Spring 注解耦合）。
 *
 * <p>设计迁移说明（落实审查项 P1 #6）：将原散落在 JPA {@code RbacSnapshotPersistenceLoader} 与 R2DBC 适配器中的
 * {@code DYNAMIC_SESSION} 动态冲突裁决、闭包展开和 UI-API 推导统一上移至本纯领域策略类，
 * 使持久化层彻底回归纯粹的数据读取与行级 HMAC 验签职责。
 */
public final class SessionAuthorizationPolicy {

    private final ConstraintRuleEngine constraintRuleEngine;

    /**
     * 注入纯契约约束评估引擎以执行动态会话约束（DSD / DYNAMIC_CO / SESSION_ROLE_COUNT）判定。
     *
     * <p>职责：持有约束评估引擎接口，确保 MVC 同步平面与 WebFlux 响应式平面共享同一套无歧义的会话授权推导规则。
     * <p>GRASP：信息专家（Information Expert）与多态（Polymorphism）。
     *
     * @param constraintRuleEngine 约束评估引擎契约
     */
    public SessionAuthorizationPolicy(ConstraintRuleEngine constraintRuleEngine) {
        this.constraintRuleEngine = Objects.requireNonNull(constraintRuleEngine, "constraintRuleEngine must not be null");
    }

    /**
     * 基于持久化层验签读取的原始输入快照，在纯内存中推导会话可激活角色、动态约束冲突状态及有效角色/UI/API 快照。
     *
     * <p>职责：过滤可激活直接角色、展开有效角色闭包、评估动态会话约束，并在冲突或空激活集时按 Fail-closed 原则清空有效授权集合。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。把单会话运行期授权推导的全部业务规则集中于纯内存领域策略。
     *
     * @param input 经持久化层行级 HMAC 验签后的原始会话输入快照
     * @return 可写入作用域版本化缓存的一致性会话授权快照
     */
    public CachedSessionAuthzSnapshot deriveSessionSnapshot(SessionAuthzInputSnapshot input) {
        Set<Long> enabledRoleIds = input.enabledRoleIds();
        Map<Long, Set<Long>> adj = input.globalAdjacency();
        Map<Long, UiNodeSpec> uiNodes = input.uiNodes();
        Map<Long, Set<Long>> directGrants = input.directGrantsByRole();

        Set<Long> directAssignedEnabled = input.verifiedUserDirectRoleIds().stream()
                .filter(enabledRoleIds::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        List<Long> activatableDirectIds = new ArrayList<>();
        for (Long directRoleId : directAssignedEnabled) {
            Set<Long> singleClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                    List.of(directRoleId), enabledRoleIds, adj);
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long r : singleClosure) {
                rawUi.addAll(directGrants.getOrDefault(r, Set.of()));
            }
            if (!RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, uiNodes).isEmpty()) {
                activatableDirectIds.add(directRoleId);
            }
        }

        Set<Long> validActiveDirect = input.recordedActiveDirectRoleIds().stream()
                .filter(directAssignedEnabled::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> closureRoleIds = RbacDerivationAlgorithms.computeEnabledClosure(
                validActiveDirect, enabledRoleIds, adj);

        ConstraintEvaluationContext dynCtx = new ConstraintEvaluationContext(
                input.systemCode(),
                enabledRoleIds,
                Map.of(),
                Map.of(),
                Map.of(),
                validActiveDirect,
                closureRoleIds);
        List<ConstraintViolationDetail> dynViolations = constraintRuleEngine.evaluateRules(
                input.enabledSwitchCategories(),
                input.systemRules(),
                EnforcementPhase.DYNAMIC_SESSION,
                dynCtx);
        boolean conflict = !dynViolations.isEmpty();
        List<String> conflictReasons = dynViolations.stream()
                .map(v -> v.ruleCode() + ": " + v.messageZh())
                .toList();

        List<Long> effectiveRoleIds;
        List<String> effectiveRoleCodes;
        List<String> effectiveUiCodes;
        List<String> effectiveApiOps;
        if (conflict || validActiveDirect.isEmpty()) {
            effectiveRoleIds = List.of();
            effectiveRoleCodes = List.of();
            effectiveUiCodes = List.of();
            effectiveApiOps = List.of();
        } else {
            effectiveRoleIds = List.copyOf(closureRoleIds);
            effectiveRoleCodes = closureRoleIds.stream()
                    .map(input.roleCodesById()::get)
                    .filter(Objects::nonNull)
                    .toList();
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long r : closureRoleIds) {
                rawUi.addAll(directGrants.getOrDefault(r, Set.of()));
            }
            Set<Long> effUiIds = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, uiNodes);
            effectiveUiCodes = effUiIds.stream()
                    .map(uiNodes::get)
                    .filter(Objects::nonNull)
                    .map(UiNodeSpec::code)
                    .toList();
            effectiveApiOps = new ArrayList<>(
                    RbacDerivationAlgorithms.deriveEffectiveApiOperationIds(effUiIds, input.apiMappings()));
        }

        return new CachedSessionAuthzSnapshot(
                input.userId(),
                input.subject(),
                input.username(),
                input.decryptedName(),
                input.sessionId(),
                input.systemCode(),
                input.sessionVersion(),
                conflict,
                conflictReasons,
                List.copyOf(activatableDirectIds),
                List.copyOf(validActiveDirect),
                effectiveRoleIds,
                effectiveRoleCodes,
                effectiveUiCodes,
                List.copyOf(effectiveApiOps));
    }
}
