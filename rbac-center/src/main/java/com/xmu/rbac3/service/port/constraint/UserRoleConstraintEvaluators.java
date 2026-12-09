package com.xmu.rbac3.service.port.constraint;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluator;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKey;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * {@code USER_ROLE} 维度全部 7 种子作用域（3 类：基数 / 互斥 / 共现）的完整多态评估器实现（CON-01）。
 */
public final class UserRoleConstraintEvaluators {

    private UserRoleConstraintEvaluators() {}

    static void requireValidBounds(Integer minCount, Integer maxCount) {
        if (minCount == null && maxCount == null) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "基数约束至少须指定 minCount 或 maxCount");
        }
        if (minCount != null && minCount < 0) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "基数约束 minCount 不能为负数");
        }
        if (maxCount != null && maxCount < 1) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "基数约束 maxCount 至少为 1");
        }
        if (minCount != null && maxCount != null && maxCount < Math.max(1, minCount)) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "基数约束须满足 maxCount >= max(1, minCount)");
        }
    }

    /** 1/11: 单角色持有人数上下限 {@code ROLE_HOLDER_COUNT}（静态基数）。 */
    @Component
    public static class RoleHolderCountEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.USER_ROLE, ConstraintKind.CARDINALITY, "ROLE_HOLDER_COUNT");

        @Override public ConstraintKey supportedKey() { return KEY; }
        @Override public EnforcementPhase phase() { return EnforcementPhase.STATIC_MUTATION; }

        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            requireValidBounds(spec.minCount(), spec.maxCount());
            if (spec.targetRoleId() == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "ROLE_HOLDER_COUNT 必须指定唯一目标角色");
            }
        }

        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            int holders = ctx.staticRoleHolderUsers().getOrDefault(rule.targetRoleId(), Set.of()).size();
            List<ConstraintViolationDetail> out = new ArrayList<>();
            if (rule.minCount() != null && holders < rule.minCount()) {
                out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "role:" + rule.targetRoleId(),
                        "违反角色最少持有人数约束「" + rule.name() + "」：当前 " + holders + " 人 < 下限 " + rule.minCount()));
            }
            if (rule.maxCount() != null && holders > rule.maxCount()) {
                out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "role:" + rule.targetRoleId(),
                        "违反角色最多持有人数约束「" + rule.name() + "」：当前 " + holders + " 人 > 上限 " + rule.maxCount()));
            }
            return out;
        }
    }

    /** 2/11: 单用户有效角色数上下限 {@code USER_ROLE_COUNT}（静态基数）。 */
    @Component
    public static class UserRoleCountEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.USER_ROLE, ConstraintKind.CARDINALITY, "USER_ROLE_COUNT");

        @Override public ConstraintKey supportedKey() { return KEY; }
        @Override public EnforcementPhase phase() { return EnforcementPhase.STATIC_MUTATION; }

        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            requireValidBounds(spec.minCount(), spec.maxCount());
        }

        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            List<ConstraintViolationDetail> out = new ArrayList<>();
            for (Map.Entry<Long, Set<Long>> e : ctx.staticUserClosures().entrySet()) {
                int count = e.getValue().size();
                if (rule.minCount() != null && count < rule.minCount()) {
                    out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "user:" + e.getKey(),
                            "用户 #" + e.getKey() + " 有效角色数 " + count + " 低于约束「" + rule.name() + "」下限 " + rule.minCount()));
                }
                if (rule.maxCount() != null && count > rule.maxCount()) {
                    out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "user:" + e.getKey(),
                            "用户 #" + e.getKey() + " 有效角色数 " + count + " 超出约束「" + rule.name() + "」上限 " + rule.maxCount()));
                }
            }
            return out;
        }
    }

    /** 3/11: 单会话激活直接角色数上下限 {@code SESSION_ROLE_COUNT}（动态会话基数）。 */
    @Component
    public static class SessionRoleCountEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.USER_ROLE, ConstraintKind.CARDINALITY, "SESSION_ROLE_COUNT");

        @Override public ConstraintKey supportedKey() { return KEY; }
        @Override public EnforcementPhase phase() { return EnforcementPhase.DYNAMIC_SESSION; }

        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            requireValidBounds(spec.minCount(), spec.maxCount());
        }

        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            int count = ctx.sessionActiveDirectRoleIds() == null ? 0 : ctx.sessionActiveDirectRoleIds().size();
            List<ConstraintViolationDetail> out = new ArrayList<>();
            if (rule.minCount() != null && count < rule.minCount()) {
                out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "session",
                        "当前会话激活直接角色数 " + count + " 低于「" + rule.name() + "」下限 " + rule.minCount()));
            }
            if (rule.maxCount() != null && count > rule.maxCount()) {
                out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "session",
                        "当前会话激活直接角色数 " + count + " 超出「" + rule.name() + "」上限 " + rule.maxCount()));
            }
            return out;
        }
    }

    /** 4/11: 静态职责分离 {@code SSD}（用户静态有效角色闭包互斥）。 */
    @Component
    public static class SsdMutualExclusionEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.USER_ROLE, ConstraintKind.MUTUAL_EXCLUSION, "SSD");

        @Override public ConstraintKey supportedKey() { return KEY; }
        @Override public EnforcementPhase phase() { return EnforcementPhase.STATIC_MUTATION; }

        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            Set<Long> members = spec.memberRoleIds();
            if (members == null || members.size() < 2) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "SSD 互斥角色集合至少包含 2 个角色");
            }
            if (spec.minCount() != null || spec.maxCount() == null || spec.maxCount() < 1 || spec.maxCount() >= members.size()) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "SSD 须满足 1 <= maxCount < 成员总数 且 minCount 为空");
            }
        }

        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            List<ConstraintViolationDetail> out = new ArrayList<>();
            for (Map.Entry<Long, Set<Long>> e : ctx.staticUserClosures().entrySet()) {
                long hit = e.getValue().stream().filter(rule.memberRoleIds()::contains).count();
                if (hit > rule.maxCount()) {
                    out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "user:" + e.getKey(),
                            "违反静态职责分离约束「" + rule.name() + "」：用户 #" + e.getKey() + " 同时有效拥有 " + hit + " 个互斥角色（上限 " + rule.maxCount() + "）"));
                }
            }
            return out;
        }
    }

    /** 5/11: 动态职责分离 {@code DSD}（单会话有效角色闭包互斥）。 */
    @Component
    public static class DsdMutualExclusionEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.USER_ROLE, ConstraintKind.MUTUAL_EXCLUSION, "DSD");

        @Override public ConstraintKey supportedKey() { return KEY; }
        @Override public EnforcementPhase phase() { return EnforcementPhase.DYNAMIC_SESSION; }

        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            Set<Long> members = spec.memberRoleIds();
            if (members == null || members.size() < 2) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "DSD 互斥角色集合至少包含 2 个角色");
            }
            if (spec.minCount() != null || spec.maxCount() == null || spec.maxCount() < 1 || spec.maxCount() >= members.size()) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "DSD 须满足 1 <= maxCount < 成员总数 且 minCount 为空");
            }
        }

        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            Set<Long> sessionEffective = ctx.sessionEffectiveRoleIds() == null ? Set.of() : ctx.sessionEffectiveRoleIds();
            long hit = sessionEffective.stream().filter(rule.memberRoleIds()::contains).count();
            if (hit > rule.maxCount()) {
                return List.of(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "session",
                        "违反动态职责分离约束「" + rule.name() + "」：当前会话同时激活生效了 " + hit + " 个互斥角色（上限 " + rule.maxCount() + "）"));
            }
            return List.of();
        }
    }

    /** 6/11: 静态角色共现 {@code STATIC_CO}。 */
    @Component
    public static class StaticCoOccurrenceEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.USER_ROLE, ConstraintKind.CO_OCCURRENCE, "STATIC_CO");

        @Override public ConstraintKey supportedKey() { return KEY; }
        @Override public EnforcementPhase phase() { return EnforcementPhase.STATIC_MUTATION; }

        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            if (spec.minCount() != null || spec.maxCount() != null) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "共现约束 minCount 与 maxCount 必须为空");
            }
            if (spec.antecedentRoleId() == null || spec.consequentRoleIds() == null || spec.consequentRoleIds().isEmpty()
                    || spec.consequentRoleIds().contains(spec.antecedentRoleId())) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "STATIC_CO 必须指定前提角色与非空且不含前提的目标角色集合");
            }
        }

        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            List<ConstraintViolationDetail> out = new ArrayList<>();
            for (Map.Entry<Long, Set<Long>> e : ctx.staticUserClosures().entrySet()) {
                Set<Long> closure = e.getValue();
                if (closure.contains(rule.antecedentRoleId()) && !closure.containsAll(rule.consequentRoleIds())) {
                    out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "user:" + e.getKey(),
                            "违反静态共现约束「" + rule.name() + "」：用户 #" + e.getKey() + " 拥有前提角色但缺少共现绑定角色"));
                }
            }
            return out;
        }
    }

    /** 7/11: 动态会话角色共现 {@code DYNAMIC_CO}。 */
    @Component
    public static class DynamicCoOccurrenceEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.USER_ROLE, ConstraintKind.CO_OCCURRENCE, "DYNAMIC_CO");

        @Override public ConstraintKey supportedKey() { return KEY; }
        @Override public EnforcementPhase phase() { return EnforcementPhase.DYNAMIC_SESSION; }

        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            if (spec.minCount() != null || spec.maxCount() != null) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "共现约束 minCount 与 maxCount 必须为空");
            }
            if (spec.antecedentRoleId() == null || spec.consequentRoleIds() == null || spec.consequentRoleIds().isEmpty()
                    || spec.consequentRoleIds().contains(spec.antecedentRoleId())) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "DYNAMIC_CO 必须指定前提角色与非空且不含前提的目标角色集合");
            }
        }

        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            Set<Long> sessionEffective = ctx.sessionEffectiveRoleIds() == null ? Set.of() : ctx.sessionEffectiveRoleIds();
            if (sessionEffective.contains(rule.antecedentRoleId()) && !sessionEffective.containsAll(rule.consequentRoleIds())) {
                return List.of(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "session",
                        "违反动态会话共现约束「" + rule.name() + "」：激活前提角色时必须同时有效激活绑定共现角色"));
            }
            return List.of();
        }
    }
}
