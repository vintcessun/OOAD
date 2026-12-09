package com.xmu.rbac3.service.port.constraint;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 链路一核心入站用例契约：系统级六类 RBAC2 约束开关与双维度 11 种 scope 约束全生命周期管理（{@code ID-01}、{@code CON-01}、{@code CON-02}）。
 *
 * <p>严格遵守审查红线 1：启用、停用、删除与开关切换各自语义明确，无控制耦合。
 */
public interface ConstraintManagementUseCase {

    record SystemConstraintsViewResult(
            long systemId,
            String systemCode,
            String systemName,
            Map<String, Boolean> categorySwitches,
            List<ConstraintRuleSpec> rules
    ) {
    }

    record CreateConstraintCommand(
            String systemCode,
            String code,
            String name,
            String description,
            String dimension,
            String kind,
            String scope,
            Integer minCount,
            Integer maxCount,
            Long targetRoleId,
            Set<Long> memberRoleIds,
            Long antecedentRoleId,
            Set<Long> consequentRoleIds,
            Long targetUiResourceId,
            Set<Long> memberUiResourceIds,
            Long antecedentUiResourceId,
            Set<Long> consequentUiResourceIds
    ) {
    }

    record ChangeConstraintStatusCommand(long constraintId, long expectedVersion) {
    }

    record ToggleSystemSwitchCommand(long systemId, String category, boolean enabled, long expectedVersion) {
    }

    SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter);

    ConstraintRuleSpec createConstraint(CreateConstraintCommand command);

    ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command);

    ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command);

    void deleteDisabledConstraint(long constraintId);

    Map<String, Boolean> toggleSystemConstraintSwitch(ToggleSystemSwitchCommand command);
}
