package com.xmu.rbac3.service.port.constraint;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluator;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKey;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * RBAC2 双维度六类约束规则多态评估引擎纯契约接口（位于 {@code service.port.constraint}，保持端口包 100% 纯契约无具体实现）。
 */
public interface ConstraintRuleEngine {

    /**
     * 按三元复合键 {@link ConstraintKey} 查找已注册的唯一多态评估策略，未注册时抛出 {@code INVALID_CONSTRAINT_DEFINITION}。
     *
     * @param key 约束维度、类别与子作用域复合键
     * @return 匹配的约束评估器
     */
    ConstraintEvaluator getRequired(ConstraintKey key);

    /**
     * 返回当前引擎已注册的全部约束复合键集合。
     *
     * @return 不可变约束键集合
     */
    Set<ConstraintKey> registeredKeys();

    /**
     * 多态委派目标评估器校验约束规则草稿自身的参数定义结构是否合法。
     *
     * @param spec 待校验的约束规则规约
     */
    void validateRuleDefinition(ConstraintRuleSpec spec);

    /**
     * 过滤出目标系统当前开关已开启、规则已启用且匹配指定执行阶段的规则，逐一执行多态评估并汇总违规明细。
     *
     * @param enabledSwitchCategories 目标系统已开启的约束类别总开关集合
     * @param systemRules             目标系统的约束规则规约集合
     * @param targetPhase             目标拦截阶段（静态变更期 或 动态会话激活期）
     * @param context                 不可变评估上下文快照
     * @return 发现的全部违规明细列表（合规时为空列表）
     */
    List<ConstraintViolationDetail> evaluateRules(
            Set<String> enabledSwitchCategories,
            Collection<ConstraintRuleSpec> systemRules,
            EnforcementPhase targetPhase,
            ConstraintEvaluationContext context);
}
