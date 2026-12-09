package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.ddd.domain.ConstraintRuleAggregate;
import com.xmu.rbac3.service.ddd.domain.DddConstraintRuleRepository;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.port.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：RBAC2 约束规则与系统约束总开关应用服务。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
public class DddConstraintManagementService implements ConstraintManagementUseCase {

    private final DddConstraintRuleRepository repository;
    private final ConstraintEvaluatorRegistry evaluatorRegistry;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配 DDD 约束规则专属仓储、多态评估器注册表、纯业务策略、当前操作者提供方与显式审计登记端口。
     *
     * <p>职责：聚焦约束规则生命周期与系统开关协调，不依赖角色继承或身份目录的无关仓储方法。
     * <p>GRASP：控制器（Controller）与多态（Polymorphism）。通过窄仓储与多态策略注册表编排约束配置变更。
     *
     * @param repository        DDD 约束规则领域仓储
     * @param evaluatorRegistry 多态约束评估器注册表
     * @param ceilingPolicy     根部门操作者资格策略
     * @param compliancePolicy  全局静态约束合规裁决策略
     * @param operatorProvider  当前请求操作者上下文提供方
     * @param auditRecorder     显式业务变更审计登记端口
     */
    public DddConstraintManagementService(
            DddConstraintRuleRepository repository,
            ConstraintEvaluatorRegistry evaluatorRegistry,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.repository = repository;
        this.evaluatorRegistry = evaluatorRegistry;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 查询指定业务系统的约束类别总开关与按维度过滤后的规则列表。
     *
     * <p>职责：委托约束仓储读取系统约束只读总览。
     *
     * @param systemCode      目标业务系统编码
     * @param dimensionFilter 可选的维度过滤参数
     * @return 系统约束开关与规则列表结果
     */
    @Override
    @Transactional(readOnly = true)
    public SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter) {
        return repository.loadSystemConstraintsView(systemCode, dimensionFilter);
    }

    /**
     * 创建并立即启用一条新的 RBAC2 约束规则，对静态规则在纯业务策略层复核全库现存数据合规性。
     *
     * <p>职责：校验根部门资格与规则定义合法性，申请 L3 协调锁持久化新规则，对静态规则委托 {@link StaticConstraintCompliancePolicy} 裁决并登记审计。
     * <p>GRASP：控制器（Controller）。挂载 {@link PreserveOperableSuperAdmin} 确保新增动态规则不会锁死全部根部门超级管理员。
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
        evaluatorRegistry.validateRuleDefinition(draft);
        repository.acquireGlobalGraphLock();
        ConstraintRuleSpec saved = repository.persistNewConstraint(draft);
        if (evaluatorRegistry.getRequired(saved.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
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
     * <p>职责：加载聚合根执行版本核验，调用语义明确的 {@link DddConstraintRuleRepository#enableConstraintRule}，复核存量静态合规并登记审计。
     * <p>GRASP：控制器（Controller）。叠加 {@link PreserveOperableSuperAdmin} 保护超管可操作底线。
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
        if (evaluatorRegistry.getRequired(updated.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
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
     * <p>职责：调用聚合核对版本，通过语义明确的 {@link DddConstraintRuleRepository#disableConstraintRule} 停用规则并登记审计。
     * <p>GRASP：控制器（Controller）。停用约束属于放宽限制，不触发最后超管全表扫描。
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
     * <p>职责：委托聚合根拦截对启用态规则的直接删除，校验通过后由仓储清理主表与成员子表并登记审计。
     * <p>GRASP：控制器（Controller）。删除前置条件由聚合根自身守护。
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
     * 切换业务系统的单类约束总开关目标状态，开启时由策略层复核全库现存数据静态合规并守护最后超管。
     *
     * <p>职责：锁定全局协调行、持久化开关状态变更，在开启开关时委托 {@link StaticConstraintCompliancePolicy} 核验存量数据。
     * <p>GRASP：控制器（Controller）。叠加 {@link PreserveOperableSuperAdmin} 守护权限中心可操作超管底线。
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

    /**
     * 解析约束维度字符串为强类型枚举，非法输入快速失败返回 {@code 400 INVALID_CONSTRAINT_DEFINITION}。
     *
     * @param val 请求维度文本
     * @return 约束维度枚举
     */
    private static ConstraintDimension parseDim(String val) {
        try {
            return ConstraintDimension.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束维度: " + val);
        }
    }

    /**
     * 解析约束类别字符串为强类型枚举，非法输入快速失败返回 {@code 400 INVALID_CONSTRAINT_DEFINITION}。
     *
     * @param val 请求类别文本
     * @return 约束类别枚举
     */
    private static ConstraintKind parseKind(String val) {
        try {
            return ConstraintKind.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束类别: " + val);
        }
    }
}
