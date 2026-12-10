package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.service.ddd.domain.ConstraintRuleAggregate;
import com.xmu.rbac3.service.ddd.domain.DddConstraintRuleRepository;
import com.xmu.rbac3.service.ddd.domain.DddConstraintRuleRepository.DomainSystemConstraintsSnapshot;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：RBAC2 约束规则与系统约束总开关应用服务（零基础设施依赖，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class DddConstraintManagementService implements ConstraintManagementUseCase {

    private final DddConstraintRuleRepository repository;
    private final ConstraintRuleEngine ruleEngine;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配 DDD 约束规则专属仓储、约束评估引擎契约、纯领域策略、当前操作者提供方与显式审计登记端口。
     *
     * @param repository       DDD 约束规则领域仓储
     * @param ruleEngine       多态约束评估引擎契约
     * @param ceilingPolicy    根部门操作者资格策略
     * @param compliancePolicy 全局静态约束合规裁决策略
     * @param operatorProvider 当前请求操作者上下文提供方
     * @param auditRecorder    显式业务变更审计登记端口
     */
    public DddConstraintManagementService(
            DddConstraintRuleRepository repository,
            ConstraintRuleEngine ruleEngine,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.repository = repository;
        this.ruleEngine = ruleEngine;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 查询指定业务系统的约束类别总开关与按维度过滤后的规则列表，并将领域快照转换为公共契约结果。
     *
     * @param systemCode      目标业务系统编码
     * @param dimensionFilter 可选的维度过滤参数
     * @return 系统约束开关与规则列表结果
     */
    @Override
    @Transactional(readOnly = true)
    public SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter) {
        DomainSystemConstraintsSnapshot snap = repository.loadSystemConstraintsSnapshot(systemCode, dimensionFilter);
        return new SystemConstraintsViewResult(
                snap.systemId(), snap.systemCode(), snap.systemName(), snap.switches(), snap.rules());
    }

    /**
     * 创建并立即启用一条新的 RBAC2 约束规则，对静态规则在纯领域策略层复核全库现存数据合规性。
     *
     * @param cmd 创建约束规则命令
     * @return 已落库的约束规则规约
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_CREATED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec createConstraint(CreateConstraintCommand cmd) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ConstraintDimension dim = parseDim(cmd.dimension());
        ConstraintKind kind = parseKind(cmd.kind());
        ConstraintRuleSpec draft = new ConstraintRuleSpec(
                null, 0L, cmd.systemCode(), cmd.code().trim(), cmd.name().trim(), cmd.description(),
                dim, kind, cmd.scope().trim(), cmd.minCount(), cmd.maxCount(), true, 0L,
                cmd.targetRoleId(),
                cmd.memberRoleIds() == null ? Set.of() : Set.copyOf(cmd.memberRoleIds()),
                cmd.antecedentRoleId(),
                cmd.consequentRoleIds() == null ? Set.of() : Set.copyOf(cmd.consequentRoleIds()),
                cmd.targetUiResourceId(),
                cmd.memberUiResourceIds() == null ? Set.of() : Set.copyOf(cmd.memberUiResourceIds()),
                cmd.antecedentUiResourceId(),
                cmd.consequentUiResourceIds() == null ? Set.of() : Set.copyOf(cmd.consequentUiResourceIds()));
        ruleEngine.validateRuleDefinition(draft);
        repository.acquireGlobalGraphLock();
        ConstraintRuleSpec saved = repository.persistNewConstraint(draft);
        if (ruleEngine.getRequired(saved.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
            BusinessErrorCode err = dim == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            compliancePolicy.assertAllEnabledSystemsCompliant(
                    repository.loadGlobalStaticComplianceSnapshot(),
                    repository.loadGlobalAdjacency(),
                    null,
                    null,
                    null,
                    err);
        }
        auditRecorder.recordMutation(
                String.valueOf(saved.id()),
                "[DDD] 创建约束规则 " + saved.code(),
                Map.of(),
                Map.of("code", saved.code(), "scope", saved.scope()));
        return saved;
    }

    /**
     * 编排 {@link ConstraintRuleAggregate} 校验乐观锁版本后启用约束规则，并复核静态规则存量合规。
     *
     * @param command 变更约束状态命令
     * @return 启用后的最新约束规则规约
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_ENABLED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        repository.acquireGlobalGraphLock();
        ConstraintRuleAggregate agg = repository.loadConstraintAggregate(command.constraintId());
        agg.assertVersionMatches(command.expectedVersion());
        ConstraintRuleSpec updated = repository.enableConstraintRule(command.constraintId());
        if (ruleEngine.getRequired(updated.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
            BusinessErrorCode err = updated.dimension() == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            compliancePolicy.assertAllEnabledSystemsCompliant(
                    repository.loadGlobalStaticComplianceSnapshot(),
                    repository.loadGlobalAdjacency(),
                    null,
                    null,
                    null,
                    err);
        }
        auditRecorder.recordMutation(
                String.valueOf(updated.id()),
                "[DDD] 启用约束 " + updated.code(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED"));
        return updated;
    }

    /**
     * 编排 {@link ConstraintRuleAggregate} 校验乐观锁版本后停用约束规则。
     *
     * @param command 变更约束状态命令
     * @return 停用后的最新约束规则规约
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DISABLED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ConstraintRuleAggregate agg = repository.loadConstraintAggregate(command.constraintId());
        agg.assertVersionMatches(command.expectedVersion());
        ConstraintRuleSpec updated = repository.disableConstraintRule(command.constraintId());
        auditRecorder.recordMutation(
                String.valueOf(updated.id()),
                "[DDD] 停用约束 " + updated.code(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED"));
        return updated;
    }

    /**
     * 编排 {@link ConstraintRuleAggregate#assertDeletable()} 状态机守卫后物理删除停用态约束规则。
     *
     * @param constraintId 待删除约束规则主键 ID
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DELETED", objectType = "CONSTRAINT_RULE")
    public void deleteDisabledConstraint(long constraintId) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ConstraintRuleAggregate agg = repository.loadConstraintAggregate(constraintId);
        agg.assertDeletable();
        repository.removeDisabledConstraint(constraintId);
        auditRecorder.recordMutation(
                String.valueOf(constraintId),
                "[DDD] 删除停用约束 " + agg.spec().code(),
                Map.of("code", agg.spec().code()),
                Map.of("deleted", true));
    }

    /**
     * 切换业务系统的单类约束总开关目标状态。
     *
     * @param command 切换系统约束类别开关命令
     * @return 更新后该系统的全部 6 类约束开关状态映射
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "SYSTEM_CONSTRAINT_SWITCH_TOGGLED", objectType = "SYSTEM_SWITCH")
    public Map<String, Boolean> toggleSystemConstraintSwitch(ToggleSystemSwitchCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        repository.acquireGlobalGraphLock();
        Map<String, Boolean> updated = repository.updateSystemSwitch(
                command.systemId(), command.category(), command.enabled(), command.expectedVersion());
        if (command.enabled()) {
            BusinessErrorCode err = command.category().startsWith("ROLE_PERMISSION")
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            compliancePolicy.assertAllEnabledSystemsCompliant(
                    repository.loadGlobalStaticComplianceSnapshot(),
                    repository.loadGlobalAdjacency(),
                    null,
                    null,
                    null,
                    err);
        }
        auditRecorder.recordMutation(
                command.systemId() + ":" + command.category(),
                "[DDD] 切换系统约束开关",
                Map.of(),
                Map.of("category", command.category(), "enabled", command.enabled()));
        return updated;
    }

    /** 解析约束维度字符串为强类型枚举。 */
    private static ConstraintDimension parseDim(String val) {
        try {
            return ConstraintDimension.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束维度: " + val);
        }
    }

    /** 解析约束类别字符串为强类型枚举。 */
    private static ConstraintKind parseKind(String val) {
        try {
            return ConstraintKind.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束类别: " + val);
        }
    }
}
