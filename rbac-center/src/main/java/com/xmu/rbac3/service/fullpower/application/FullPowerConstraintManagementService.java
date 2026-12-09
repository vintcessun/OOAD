package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.fullpower.domain.FullPowerConstraintRule;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式三（{@code fullpower} 满血模型）：RBAC2 约束规则与系统约束开关超薄用例服务。
 *
 * <p>仅保留事务、审计与超管底线切面边界，实例级行为全部转发至 {@link FullPowerConstraintRule} 满血对象执行。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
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
     * 开启写事务与超管底线守护，转发至满血约束规则对象 {@link FullPowerConstraintRule#enableSelf}。
     *
     * @param command 变更约束状态命令
     * @return 启用后的最新约束规则规约
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_ENABLED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command) {
        ConstraintRuleSpec saved = catalog.loadConstraint(command.constraintId()).enableSelf(command.expectedVersion());
        auditRecorder.recordMutation(
                String.valueOf(saved.id()),
                "[FullPower] 启用约束 " + saved.code(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED"));
        return saved;
    }

    /**
     * 开启写事务，转发至满血约束规则对象 {@link FullPowerConstraintRule#disableSelf}。
     *
     * @param command 变更约束状态命令
     * @return 停用后的最新约束规则规约
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DISABLED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command) {
        ConstraintRuleSpec saved = catalog.loadConstraint(command.constraintId()).disableSelf(command.expectedVersion());
        auditRecorder.recordMutation(
                String.valueOf(saved.id()),
                "[FullPower] 停用约束 " + saved.code(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED"));
        return saved;
    }

    /**
     * 开启写事务，转发至满血约束规则对象 {@link FullPowerConstraintRule#deleteSelf()}。
     *
     * @param constraintId 待删除约束规则主键 ID
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DELETED", objectType = "CONSTRAINT_RULE")
    public void deleteDisabledConstraint(long constraintId) {
        FullPowerConstraintRule rule = catalog.loadConstraint(constraintId);
        rule.deleteSelf();
        auditRecorder.recordMutation(
                String.valueOf(constraintId),
                "[FullPower] 删除停用约束 " + rule.spec().code(),
                Map.of("code", rule.spec().code()),
                Map.of("deleted", true));
    }

    /**
     * 开启写事务与超管底线守护，委托目录服务切换系统约束总开关并登记审计。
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
