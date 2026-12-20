package com.xmu.rbac3.service.port.constraint;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RBAC2 双维度六类（11 种内置子作用域，开放自定义扩展）约束引擎的公共契约模型与多态策略接口。
 */
public final class Rbac2ConstraintContracts {

    /**
     * 私有构造器，禁止实例化契约命名空间工具类。
     */
    private Rbac2ConstraintContracts() {
    }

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

        /**
         * 导出本约束键所属的系统级六类总开关名称（如 {@code USER_ROLE_MUTUAL_EXCLUSION}）。
         *
         * <p>职责：将约束维度与类别映射为 {@code sys_system_constraint_switch} 的标准开关类别名。
         * <p>GRASP：信息专家（Information Expert）。复合键自身持有 {@code dimension} 与 {@code kind}。
         *
         * @return 系统约束开关类别字符串
         */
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

        /**
         * 提取本规则对应的多态分派复合键 {@link ConstraintKey}。
         *
         * <p>职责：供 {@link ConstraintRuleEngine} 按键查找匹配的策略评估器。
         * <p>GRASP：信息专家（Information Expert）。
         *
         * @return 三元约束分派键
         */
        public ConstraintKey key() {
            return new ConstraintKey(dimension, kind, scope);
        }
    }

    /**
     * 统一约束评估上下文快照：提供评估时刻目标系统的非删除用户静态有效角色闭包、启用角色有效 UI 集合与当前会话有效角色闭包。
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
     * <p>新增任意约束子类型只需新增一个实现本接口的策略对象，{@link ConstraintRuleEngine} 自动完成发现与分派。
     */
    public interface ConstraintEvaluator {

        /**
         * 声明当前评估器唯一负责处理的 {@code (dimension, kind, scope)} 复合键。
         *
         * @return 唯一约束复合键
         */
        ConstraintKey supportedKey();

        /**
         * 声明当前约束规则生效的拦截阶段（静态配置写提交前 或 动态会话角色激活期）。
         *
         * @return 约束生效阶段枚举
         */
        EnforcementPhase phase();

        /** 规则生效时是否还需要检查存量数据或角色图。与会话运行时的评估阶段独立。 */
        default boolean requiresComplianceCheck() {
            return phase() == EnforcementPhase.STATIC_MUTATION;
        }

        /**
         * 在新建或导入规则时校验规则自身的参数定义（如上下限、成员个数、前提与结果不相交等）是否合法。
         *
         * @param spec 待校验的约束规则草稿
         */
        void validateDefinition(ConstraintRuleSpec spec);

        /**
         * 在给定的不可变评估上下文快照上执行约束合规核验，返回发现的全部违规明细列表（合规时返回空列表）。
         *
         * @param rule    已启用的约束规则规约
         * @param context 当前系统或会话的不可变评估上下文
         * @return 违规明细列表
         */
        List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext context);
    }
}
