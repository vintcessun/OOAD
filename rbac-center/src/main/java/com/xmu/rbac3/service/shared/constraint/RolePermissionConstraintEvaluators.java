package com.xmu.rbac3.service.shared.constraint;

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

/**
 * {@code ROLE_PERMISSION} 维度全部 4 种内置子作用域（基数 / 互斥 / 共现）的纯 JDK 多态评估器实现（{@code CON-02}，零 Spring 注解耦合）。
 */
public final class RolePermissionConstraintEvaluators {

    /**
     * 私有构造器，禁止实例化评估器集合外部容器。
     */
    private RolePermissionConstraintEvaluators() {
    }

    /** 8/11: 单角色在目标系统有效 UI 权限数上下限 {@code ROLE_PERMISSION_COUNT}。 */
    public static final class RolePermissionCountEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.ROLE_PERMISSION, ConstraintKind.CARDINALITY, "ROLE_PERMISSION_COUNT");

        /** 构造单角色有效权限数基数评估器。 */
        public RolePermissionCountEvaluator() {
        }

        /** 返回 {@code ROLE_PERMISSION_COUNT} 分派复合键。 */
        @Override
        public ConstraintKey supportedKey() {
            return KEY;
        }

        /** 声明在静态写变更提交前拦截。 */
        @Override
        public EnforcementPhase phase() {
            return EnforcementPhase.STATIC_MUTATION;
        }

        /**
         * 校验单角色权限数基数约束的上下限参数合法性。
         *
         * @param spec 待校验规则规约
         */
        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            UserRoleConstraintEvaluators.requireValidBounds(spec.minCount(), spec.maxCount());
        }

        /**
         * 检查各启用角色在当前系统的有效 UI 权限数量是否满足上下限。
         *
         * <p>GRASP：多态（Polymorphism）与信息专家（Information Expert）。
         *
         * @param rule 约束规则规约
         * @param ctx  评估上下文快照
         * @return 违规明细列表
         */
        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            List<ConstraintViolationDetail> out = new ArrayList<>();
            for (Long roleId : ctx.enabledRoleIds()) {
                int count = ctx.roleEffectiveUiByRole().getOrDefault(roleId, Set.of()).size();
                if (rule.minCount() != null && count < rule.minCount()) {
                    out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "role:" + roleId,
                            "角色 #" + roleId + " 在系统 " + ctx.systemCode() + " 的有效权限数 " + count + " 低于「" + rule.name() + "」下限 " + rule.minCount()));
                }
                if (rule.maxCount() != null && count > rule.maxCount()) {
                    out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "role:" + roleId,
                            "角色 #" + roleId + " 在系统 " + ctx.systemCode() + " 的有效权限数 " + count + " 超出「" + rule.name() + "」上限 " + rule.maxCount()));
                }
            }
            return out;
        }
    }

    /** 9/11: 指定敏感 UI 权限被启用角色有效拥有的角色总数上下限 {@code PERMISSION_ROLE_COUNT}。 */
    public static final class PermissionRoleCountEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.ROLE_PERMISSION, ConstraintKind.CARDINALITY, "PERMISSION_ROLE_COUNT");

        /** 构造指定权限被授予角色数基数评估器。 */
        public PermissionRoleCountEvaluator() {
        }

        /** 返回 {@code PERMISSION_ROLE_COUNT} 分派复合键。 */
        @Override
        public ConstraintKey supportedKey() {
            return KEY;
        }

        /** 声明在静态写变更提交前拦截。 */
        @Override
        public EnforcementPhase phase() {
            return EnforcementPhase.STATIC_MUTATION;
        }

        /**
         * 校验上下限合法且已指定唯一目标 UI 节点。
         *
         * @param spec 待校验规则规约
         */
        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            UserRoleConstraintEvaluators.requireValidBounds(spec.minCount(), spec.maxCount());
            if (spec.targetUiResourceId() == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "PERMISSION_ROLE_COUNT 必须指定唯一目标 UI 节点");
            }
        }

        /**
         * 统计目标 UI 节点在当前系统被多少个启用角色有效拥有并核对上下限。
         *
         * <p>GRASP：多态（Polymorphism）。
         *
         * @param rule 约束规则规约
         * @param ctx  评估上下文快照
         * @return 违规明细列表
         */
        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            long holders = ctx.enabledRoleIds().stream()
                    .filter(r -> ctx.roleEffectiveUiByRole().getOrDefault(r, Set.of()).contains(rule.targetUiResourceId()))
                    .count();
            List<ConstraintViolationDetail> out = new ArrayList<>();
            if (rule.minCount() != null && holders < rule.minCount()) {
                out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "ui:" + rule.targetUiResourceId(),
                        "违反权限最少授予角色数约束「" + rule.name() + "」：当前 " + holders + " 个角色 < 下限 " + rule.minCount()));
            }
            if (rule.maxCount() != null && holders > rule.maxCount()) {
                out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "ui:" + rule.targetUiResourceId(),
                        "违反权限最多授予角色数约束「" + rule.name() + "」：当前 " + holders + " 个角色 > 上限 " + rule.maxCount()));
            }
            return out;
        }
    }

    /** 10/11: 角色—权限互斥 {@code UI_MUTUAL_EXCLUSION}（防单角色直接或经继承同时集齐互斥菜单/按钮）。 */
    public static final class UiMutualExclusionEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.ROLE_PERMISSION, ConstraintKind.MUTUAL_EXCLUSION, "UI_MUTUAL_EXCLUSION");

        /** 构造角色—权限互斥评估器。 */
        public UiMutualExclusionEvaluator() {
        }

        /** 返回 {@code UI_MUTUAL_EXCLUSION} 分派复合键。 */
        @Override
        public ConstraintKey supportedKey() {
            return KEY;
        }

        /** 声明在静态写变更提交前拦截。 */
        @Override
        public EnforcementPhase phase() {
            return EnforcementPhase.STATIC_MUTATION;
        }

        /**
         * 校验互斥 UI 成员集合至少包含 2 个节点且 {@code 1 <= maxCount < 成员总数}。
         *
         * @param spec 待校验规则规约
         */
        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            Set<Long> members = spec.memberUiResourceIds();
            if (members == null || members.size() < 2) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "UI_MUTUAL_EXCLUSION 至少须包含 2 个同系统 MENU/BUTTON 节点");
            }
            if (spec.minCount() != null || spec.maxCount() == null || spec.maxCount() < 1 || spec.maxCount() >= members.size()) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "UI_MUTUAL_EXCLUSION 须满足 1 <= maxCount < 成员总数 且 minCount 为空");
            }
        }

        /**
         * 核验任一启用角色的有效 UI 集合命中互斥成员的数量均未超过 {@code maxCount}。
         *
         * <p>GRASP：多态（Polymorphism）。
         *
         * @param rule 约束规则规约
         * @param ctx  评估上下文快照
         * @return 违规明细列表
         */
        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            List<ConstraintViolationDetail> out = new ArrayList<>();
            for (Long roleId : ctx.enabledRoleIds()) {
                Set<Long> uiSet = ctx.roleEffectiveUiByRole().getOrDefault(roleId, Set.of());
                long hit = uiSet.stream().filter(rule.memberUiResourceIds()::contains).count();
                if (hit > rule.maxCount()) {
                    out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "role:" + roleId,
                            "违反角色-权限互斥约束「" + rule.name() + "」：角色 #" + roleId + " 同时有效拥有 " + hit + " 项互斥菜单/按钮（上限 " + rule.maxCount() + "）"));
                }
            }
            return out;
        }
    }

    /** 11/11: 角色—权限共现 {@code UI_CO_OCCURRENCE}（拥有前提按钮必须同时拥有关联前置查看菜单/按钮）。 */
    public static final class UiCoOccurrenceEvaluator implements ConstraintEvaluator {
        private static final ConstraintKey KEY = new ConstraintKey(
                ConstraintDimension.ROLE_PERMISSION, ConstraintKind.CO_OCCURRENCE, "UI_CO_OCCURRENCE");

        /** 构造角色—权限共现评估器。 */
        public UiCoOccurrenceEvaluator() {
        }

        /** 返回 {@code UI_CO_OCCURRENCE} 分派复合键。 */
        @Override
        public ConstraintKey supportedKey() {
            return KEY;
        }

        /** 声明在静态写变更提交前拦截。 */
        @Override
        public EnforcementPhase phase() {
            return EnforcementPhase.STATIC_MUTATION;
        }

        /**
         * 校验前提 UI 节点非空且绑定共现 UI 集合非空并不包含前提自身。
         *
         * @param spec 待校验规则规约
         */
        @Override
        public void validateDefinition(ConstraintRuleSpec spec) {
            if (spec.minCount() != null || spec.maxCount() != null) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "共现约束 minCount 与 maxCount 必须为空");
            }
            if (spec.antecedentUiResourceId() == null
                    || spec.consequentUiResourceIds() == null
                    || spec.consequentUiResourceIds().isEmpty()
                    || spec.consequentUiResourceIds().contains(spec.antecedentUiResourceId())) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "UI_CO_OCCURRENCE 必须指定前提 UI 节点与非空且不含前提的绑定 UI 集合");
            }
        }

        /**
         * 核验凡是有效拥有前提 UI 权限的启用角色必须同时有效拥有全部绑定共现 UI 权限。
         *
         * <p>GRASP：多态（Polymorphism）。
         *
         * @param rule 约束规则规约
         * @param ctx  评估上下文快照
         * @return 违规明细列表
         */
        @Override
        public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext ctx) {
            List<ConstraintViolationDetail> out = new ArrayList<>();
            for (Map.Entry<Long, Set<Long>> e : ctx.roleEffectiveUiByRole().entrySet()) {
                if (!ctx.enabledRoleIds().contains(e.getKey())) {
                    continue;
                }
                Set<Long> uiSet = e.getValue();
                if (uiSet.contains(rule.antecedentUiResourceId())
                        && !uiSet.containsAll(rule.consequentUiResourceIds())) {
                    out.add(new ConstraintViolationDetail(rule.code(), rule.name(), KEY, "role:" + e.getKey(),
                            "违反角色-权限共现约束「" + rule.name() + "」：角色 #" + e.getKey() + " 拥有前提权限但缺少前置共现权限"));
                }
            }
            return out;
        }
    }
}
