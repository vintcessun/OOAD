package com.xmu.rbac3.service.shared.constraint;

import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluator;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKey;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RBAC2 约束评估器多态注册表（{@link ConstraintRuleEngine} 的纯 JDK 共享领域实现，零 Spring 注解耦合）。
 *
 * <p>在 {@code structured}、{@code ddd}、{@code fullpower} 三套实现中共用：不含任何 {@code switch(scope)} 或 {@code if-else} 类型判断，
 * 由外层 {@code SharedDomainPolicyConfig} 统一收集容器中全部 {@link ConstraintEvaluator} 注入本注册表。
 */
public final class ConstraintEvaluatorRegistry implements ConstraintRuleEngine {

    private final Map<ConstraintKey, ConstraintEvaluator> evaluatorsByKey;

    /**
     * 收集全部已注册的 {@link ConstraintEvaluator} 实现并校验 {@link ConstraintKey} 唯一性。
     *
     * <p>GRASP：多态（Polymorphism）与保护变化（Protected Variations）。将具体规则种类的增减封装在注册表背后，
     * 新增第 12 种约束仅需注册新策略对象，无需触碰任何调用方代码。
     *
     * @param discoveredEvaluators 已发现的约束评估器策略集合
     */
    public ConstraintEvaluatorRegistry(List<ConstraintEvaluator> discoveredEvaluators) {
        Map<ConstraintKey, ConstraintEvaluator> map = new HashMap<>();
        for (ConstraintEvaluator evaluator : discoveredEvaluators) {
            ConstraintEvaluator existing = map.putIfAbsent(evaluator.supportedKey(), evaluator);
            if (existing != null) {
                throw new IllegalStateException(
                        "Duplicate ConstraintEvaluator registered for key: " + evaluator.supportedKey());
            }
        }
        this.evaluatorsByKey = Map.copyOf(map);
    }

    /**
     * 按 {@link ConstraintKey} 查找对应评估策略，未知 {@code scope} 立即抛出 {@code INVALID_CONSTRAINT_DEFINITION}。
     *
     * @param key 三元约束分派键
     * @return 匹配的约束评估策略
     */
    @Override
    public ConstraintEvaluator getRequired(ConstraintKey key) {
        ConstraintEvaluator evaluator = evaluatorsByKey.get(key);
        if (evaluator == null) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION,
                    "不支持的约束类型组合: " + key.dimension() + "/" + key.kind() + "/" + key.scope());
        }
        return evaluator;
    }

    /**
     * 返回当前注册表中已装载的全部约束键值集合。
     *
     * @return 不可变约束键集合
     */
    @Override
    public Set<ConstraintKey> registeredKeys() {
        return evaluatorsByKey.keySet();
    }

    /**
     * 在校验规则定义结构时多态委派给对应评估器。
     *
     * @param spec 待校验的约束规则规约
     */
    @Override
    public void validateRuleDefinition(ConstraintRuleSpec spec) {
        getRequired(spec.key()).validateDefinition(spec);
    }

    /**
     * 过滤出目标系统当前开关已开启、规则已启用且匹配指定执行阶段（静态写 vs 动态会话）的全部规则，执行多态评估。
     *
     * <p>GRASP：多态（Polymorphism）。按系统级六类开关（{@code enabledSwitchCategories}）与规则状态统一调度。
     *
     * @param enabledSwitchCategories 已开启的约束类别开关集合
     * @param systemRules             系统约束规则集合
     * @param targetPhase             目标拦截阶段
     * @param context                 不可变评估上下文快照
     * @return 发现的全部违规明细列表
     */
    @Override
    public List<ConstraintViolationDetail> evaluateRules(
            Set<String> enabledSwitchCategories,
            Collection<ConstraintRuleSpec> systemRules,
            EnforcementPhase targetPhase,
            ConstraintEvaluationContext context) {
        List<ConstraintViolationDetail> violations = new ArrayList<>();
        for (ConstraintRuleSpec rule : systemRules) {
            if (!rule.enabled()) {
                continue;
            }
            if (!enabledSwitchCategories.contains(rule.key().switchCategory())) {
                continue;
            }
            ConstraintEvaluator evaluator = getRequired(rule.key());
            if (evaluator.phase() != targetPhase) {
                continue;
            }
            violations.addAll(evaluator.evaluate(rule, context));
        }
        return List.copyOf(violations);
    }
}
