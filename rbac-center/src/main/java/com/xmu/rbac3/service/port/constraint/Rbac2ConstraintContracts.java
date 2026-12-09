package com.xmu.rbac3.service.port.constraint;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RBAC2 双维度六类（11 种子作用域）约束引擎的公共契约模型与多态策略接口（成绩办法 V8 第 1 条：达成开闭原则 OCP）。
 */
public final class Rbac2ConstraintContracts {

    private Rbac2ConstraintContracts() {}

    /** 约束施加的关系维度。 */
    public enum ConstraintDimension {
        USER_ROLE,
        ROLE_PERMISSION
    }

    /** 约束的三大语义类别。 */
    public enum ConstraintKind {
        CARDINALITY,
        MUTUAL_EXCLUSION,
        CO_OCCURRENCE
    }

    /**
     * 定位唯一约束评估器的三元复合键；{@code scope} 为开放字符串，新增约束子类型无需改动枚举或已有代码。
     */
    public record ConstraintKey(ConstraintDimension dimension, ConstraintKind kind, String scope) {
        public String switchCategory() {
            return dimension.name() + "_" + kind.name();
        }
    }

    /** 约束执行阶段：静态写提交前强拦截 vs 会话动态激活拦截。 */
    public enum EnforcementPhase {
        STATIC_MUTATION,
        DYNAMIC_SESSION
    }

    /** 独立于 ORM 的约束规则不可变规约。 */
    public record ConstraintRuleSpec(
            Long id,
            long systemId,
            String systemCode,
            String code,
            String name,
            String description,
            ConstraintDimension dimension,
            ConstraintKind kind,
            String scope,
            Integer minCount,
            Integer maxCount,
            boolean enabled,
            long version,
            Long targetRoleId,
            Set<Long> memberRoleIds,
            Long antecedentRoleId,
            Set<Long> consequentRoleIds,
            Long targetUiResourceId,
            Set<Long> memberUiResourceIds,
            Long antecedentUiResourceId,
            Set<Long> consequentUiResourceIds
    ) {
        public ConstraintKey key() {
            return new ConstraintKey(dimension, kind, scope);
        }
    }

    /**
     * 统一约束评估上下文快照：提供评估时刻目标系统的非删除用户静态有效角色闭包、启用角色有效 UI 集合与当前会话有效角色闭包。
     *
     * @param systemCode 当前评估的目标业务系统编码
     * @param enabledRoleIds 当前全库所有 ENABLED 角色 ID 集合
     * @param staticUserClosures 非删除用户（含 ACTIVE 与 DISABLED，不含 DELETED）的静态有效角色闭包 userId -> effectiveRoleIds
     * @param staticRoleHolderUsers 按角色汇总的静态持有人数（含目标角色 DISABLED 时保留的静态名额）roleId -> Set<userId>
     * @param roleEffectiveUiByRole 启用角色在当前系统的有效 MENU/BUTTON 权限集合 roleId -> Set<uiResourceId>
     * @param sessionActiveDirectRoleIds 仅动态会话阶段非空：当前会话主动激活的直接角色集合
     * @param sessionEffectiveRoleIds 仅动态会话阶段非空：当前会话展开后的有效角色闭包
     */
    public record ConstraintEvaluationContext(
            String systemCode,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> staticUserClosures,
            Map<Long, Set<Long>> staticRoleHolderUsers,
            Map<Long, Set<Long>> roleEffectiveUiByRole,
            Set<Long> sessionActiveDirectRoleIds,
            Set<Long> sessionEffectiveRoleIds
    ) {
    }

    /** 单条约束违规诊断结果。 */
    public record ConstraintViolationDetail(
            String ruleCode,
            String ruleName,
            ConstraintKey key,
            String subjectRef,
            String messageZh
    ) {
    }

    /**
     * 满足开闭原则（OCP）的 RBAC2 约束多态策略接口。
     *
     * <p>新增任意约束子类型只需新增一个实现本接口的 Spring Bean，{@link ConstraintEvaluatorRegistry} 自动完成发现与分派，
     * 既有业务 Service、聚合根与仓储适配器零修改。
     */
    public interface ConstraintEvaluator {
        ConstraintKey supportedKey();

        EnforcementPhase phase();

        void validateDefinition(ConstraintRuleSpec spec);

        List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext context);
    }
}
