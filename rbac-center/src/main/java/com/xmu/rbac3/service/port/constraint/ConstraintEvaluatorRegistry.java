package com.xmu.rbac3.service.port.constraint;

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
import org.springframework.stereotype.Component;

/**
 * RBAC2 约束评估器多态注册表（开闭原则 OCP 核心枢纽）。
 *
 * <p>在 {@code structured}、{@code ddd}、{@code fullpower} 三套实现中共用：不含任何 {@code switch(scope)} 或 {@code if-else} 类型判断。
 */
@Component
public class ConstraintEvaluatorRegistry {

    private final Map<ConstraintKey, ConstraintEvaluator> evaluatorsByKey;

    /**
     * 责任：在容器启动期自动收集全部 {@link ConstraintEvaluator} 实现并校验 {@link ConstraintKey} 唯一性。
     *
     * <p>GRASP：多态（Polymorphism）与保护变化（Protected Variations）。将具体规则种类的增减封装在注册表背后，
     * 新增第 12 种约束仅需注册新 Bean，无需触碰任何调用方代码。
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
     * 责任：按 {@link ConstraintKey} 查找对应评估策略，未知 {@code scope} 立即返回 {@code 400 INVALID_CONSTRAINT_DEFINITION}。
     */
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
     * 责任：返回当前注册表中已装载的全部约束键值集合（供白盒测试与前端元数据核验）。
     */
    public Set<ConstraintKey> registeredKeys() {
        return evaluatorsByKey.keySet();
    }

    /**
     * 责任：在校验规则定义结构时多态委派给对应评估器。
     */
    public void validateRuleDefinition(ConstraintRuleSpec spec) {
        getRequired(spec.key()).validateDefinition(spec);
    }

    /**
     * 责任：过滤出目标系统当前开关已开启、规则已启用且匹配指定执行阶段（静态写 vs 动态会话）的全部规则，执行多态评估。
     *
     * <p>GRASP：多态（Polymorphism）。按系统级六类开关（{@code enabledCategories}）与规则状态统一调度。
     */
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
