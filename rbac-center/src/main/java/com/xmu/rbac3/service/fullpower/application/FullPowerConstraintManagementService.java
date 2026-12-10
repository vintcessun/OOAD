package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerConstraintRule;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.Map;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式三（{@code fullpower} 满血模型）：RBAC2 约束规则与系统约束开关超薄用例服务（零基础设施依赖，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 *
 * <p>仅保留事务、审计与超管底线切面边界，显式提取 {@link OperatorContext} 后将实例级行为转发至 {@link FullPowerConstraintRule} 满血对象执行。
 */
public class FullPowerConstraintManagementService implements ConstraintManagementUseCase {

    private final FullPowerRoleCatalogService catalog;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配满血角色与约束目录服务及显式审计登记端口。
     *
     * <p>职责：维持超薄事务代理入口。
     * <p>GRASP：间接（Indirection）。
     *
     * @param catalog       满血目录服务
     * @param auditRecorder 显式业务变更审计登记端口
     */
    public FullPowerConstraintManagementService(
            FullPowerRoleCatalogService catalog,
            MutationAuditRecorder auditRecorder) {
        this.catalog = catalog;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 开启只读事务查询指定业务系统的约束总开关与规则列表。
     *
     * <p>职责：委托目录服务读取快照并投影为公共视图。
     * <p>GRASP：间接（Indirection）。
     *
     * @param systemCode      业务系统编码
     * @param dimensionFilter 可选的维度过滤参数
     * @return 系统约束总览视图
     */
    @Override
    @Transactional(readOnly = true)
    public SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter) {
        return catalog.viewSystemConstraints(systemCode, dimensionFilter);
    }

    /**
     * 开启写事务与超管底线守护，委托集合级目录服务新建约束规则并登记审计。
     *
     * <p>职责：维护事务、超管底线与审计边界，集合创建委托目录服务。
     * <p>GRASP：间接（Indirection）与创建者（Creator）。
     *
     * @param command 创建约束规则命令
     * @return 已落库的约束规则规约
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_CREATED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec createConstraint(CreateConstraintCommand command) {
        ConstraintRuleSpec saved = catalog.createNewConstraint(command);
        auditRecorder.recordMutation(
                String.valueOf(saved.id()),
                "[FullPower] 创建约束 " + saved.code(),
                Map.of(),
                Map.of("code", saved.code(), "scope", saved.scope()));
        return saved;
    }

    /**
     * 开启写事务与超管底线守护，显式传入 {@code actor} 转发至满血约束规则对象 {@link FullPowerConstraintRule#enableSelf}。
     *
     * <p>职责：收紧规则约束后叠加超管底线保护并登记审计。
     * <p>GRASP：间接（Indirection）与信息专家（Information Expert）。
     *
     * @param command 变更约束状态命令
     * @return 启用后的最新约束规则规约
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_ENABLED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command) {
        OperatorContext actor = catalog.requireCurrentOperator();
        ConstraintRuleSpec saved = catalog.loadConstraint(command.constraintId())
                .enableSelf(actor, command.expectedVersion());
        auditRecorder.recordMutation(
                String.valueOf(saved.id()),
                "[FullPower] 启用约束 " + saved.code(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED"));
        return saved;
    }

    /**
     * 开启写事务，显式传入 {@code actor} 转发至满血约束规则对象 {@link FullPowerConstraintRule#disableSelf}。
     *
     * <p>职责：维持事务与审计登记，乐观锁校验与停用落库交由满血约束对象自身完成。
     * <p>GRASP：间接（Indirection）与信息专家（Information Expert）。
     *
     * @param command 变更约束状态命令
     * @return 停用后的最新约束规则规约
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DISABLED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command) {
        OperatorContext actor = catalog.requireCurrentOperator();
        ConstraintRuleSpec saved = catalog.loadConstraint(command.constraintId())
                .disableSelf(actor, command.expectedVersion());
        auditRecorder.recordMutation(
                String.valueOf(saved.id()),
                "[FullPower] 停用约束 " + saved.code(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED"));
        return saved;
    }

    /**
     * 开启写事务，显式传入 {@code actor} 转发至满血约束规则对象 {@link FullPowerConstraintRule#deleteSelf}。
     *
     * <p>职责：维持事务与审计边界，“仅停用态允许物理删除”不变量由满血约束对象自守。
     * <p>GRASP：间接（Indirection）与信息专家（Information Expert）。
     *
     * @param constraintId 待删除约束规则主键 ID
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DELETED", objectType = "CONSTRAINT_RULE")
    public void deleteDisabledConstraint(long constraintId) {
        OperatorContext actor = catalog.requireCurrentOperator();
        FullPowerConstraintRule rule = catalog.loadConstraint(constraintId);
        rule.deleteSelf(actor);
        auditRecorder.recordMutation(
                String.valueOf(constraintId),
                "[FullPower] 删除停用约束 " + rule.spec().code(),
                Map.of("code", rule.spec().code()),
                Map.of("deleted", true));
    }

    /**
     * 开启写事务与超管底线守护，委托目录服务切换系统约束总开关并登记审计。
     *
     * <p>职责：开启开关时通过切面核验超管底线并登记审计。
     * <p>GRASP：间接（Indirection）。
     *
     * @param command 切换系统约束类别开关命令
     * @return 更新后该系统的全部 6 类约束开关状态映射
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "SYSTEM_CONSTRAINT_SWITCH_TOGGLED", objectType = "SYSTEM_SWITCH")
    public Map<String, Boolean> toggleSystemConstraintSwitch(ToggleSystemSwitchCommand command) {
        Map<String, Boolean> switches = catalog.toggleSwitch(command);
        auditRecorder.recordMutation(
                command.systemId() + ":" + command.category(),
                "[FullPower] 切换系统约束开关",
                Map.of(),
                Map.of("category", command.category(), "enabled", command.enabled()));
        return switches;
    }
}
