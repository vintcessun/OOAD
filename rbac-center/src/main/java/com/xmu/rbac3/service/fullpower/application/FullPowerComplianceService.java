package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerComplianceGateway;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.port.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;

/**
 * FullPower 范式在业务层的合规与委派上界协作网关实现。
 *
 * <p>设计迁移说明（落实审查项 #1）：把授权委派上界裁决与 RBAC2 静态约束裁决保留在 {@code service.fullpower.application} 业务层，
 * 底层 JPA 适配器只负责提供不可变数据快照，彻底杜绝持久化适配器承担业务规则抛错。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerComplianceService implements FullPowerComplianceGateway {

    private final FullPowerRolePersistencePort persistencePort;
    private final ConstraintEvaluatorRegistry evaluatorRegistry;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;

    /**
     * 装配 FullPower 角色持久化快照读取端口、约束评估注册表与纯业务策略。
     *
     * <p>职责：桥接满血领域对象的合规协作网关请求与纯业务策略裁决。
     * <p>GRASP：间接（Indirection）与高内聚（High Cohesion）。将快照获取与纯内存规则判断组合在业务层，保持持久化适配器纯粹。
     *
     * @param persistencePort   FullPower 角色与约束快照读取端口
     * @param evaluatorRegistry 多态约束评估器注册表
     * @param ceilingPolicy     操作者授权委派上界与根部门保护策略
     * @param compliancePolicy  全局静态约束与角色-权限约束合规策略
     */
    public FullPowerComplianceService(
            FullPowerRolePersistencePort persistencePort,
            ConstraintEvaluatorRegistry evaluatorRegistry,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy) {
        this.persistencePort = persistencePort;
        this.evaluatorRegistry = evaluatorRegistry;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
    }

    /**
     * 委托多态约束注册表执行零 I/O 规则结构合法性校验。
     *
     * @param draft 约束规则草稿
     */
    @Override
    public void validateConstraintDefinition(ConstraintRuleSpec draft) {
        evaluatorRegistry.validateRuleDefinition(draft);
    }

    /**
     * 判断给定约束规则是否在静态变更期立即生效。
     *
     * @param spec 约束规则规约
     * @return 静态变更期规则返回 {@code true}
     */
    @Override
    public boolean isStaticMutationRule(ConstraintRuleSpec spec) {
        return evaluatorRegistry.getRequired(spec.key()).phase() == EnforcementPhase.STATIC_MUTATION;
    }

    /**
     * 核验操作者的根部门全局配置写资格与内置 {@code SUPER_ADMIN} 角色保护规则。
     *
     * @param actor              当前操作者上下文
     * @param touchesBuiltinRole 是否触及内置角色
     */
    @Override
    public void assertRootOperatorAndSuperAdminProtection(OperatorContext actor, boolean touchesBuiltinRole) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, touchesBuiltinRole);
    }

    /**
     * 核验角色直接赋权新增的 UI 资源未超出操作者当前会话在目标系统的授权委派上界。
     *
     * @param actor           当前操作者上下文
     * @param systemCode      目标业务系统编码
     * @param newlyAddedUiIds 新增授予的 UI 资源 ID 集合
     */
    @Override
    public void assertDeltaUiWithinCeiling(OperatorContext actor, String systemCode, Set<Long> newlyAddedUiIds) {
        ceilingPolicy.assertDeltaUiWithinOperatorCeiling(actor, systemCode, newlyAddedUiIds);
    }

    /**
     * 从持久化端口读取启用系统快照后，委托 {@link OperatorPrivilegeCeilingPolicy} 裁决加边带来的新增权限是否未超上界。
     *
     * @param actor     当前操作者上下文
     * @param beforeAdj 加边前的全局邻接表
     * @param afterAdj  加边后的候选全局邻接表
     * @param seniorId  上级角色主键 ID
     */
    @Override
    public void assertHierarchyDeltaWithinCeiling(
            OperatorContext actor,
            Map<Long, Set<Long>> beforeAdj,
            Map<Long, Set<Long>> afterAdj,
            long seniorId) {
        ceilingPolicy.assertHierarchyDeltaWithinOperatorCeiling(
                actor,
                persistencePort.loadEnabledRoleIds(),
                beforeAdj,
                afterAdj,
                seniorId,
                persistencePort.loadEnabledSystemUiGrantSnapshots());
    }

    /**
     * 从持久化端口读取经三表 HMAC 验签的全局静态合规快照，并委托 {@link StaticConstraintCompliancePolicy} 裁决静态与角色权限约束。
     *
     * @param candidateAdjacency  候选全局继承邻接表
     * @param overrideSystemId    可选被覆写系统 ID
     * @param overrideRoleId      可选被覆写角色 ID
     * @param overrideDirectUiIds 可选被覆写直接 UI ID 集合
     * @param violationCode       违规时抛出的业务错误码
     */
    @Override
    public void assertAllSystemsStaticAndRolePermCompliant(
            Map<Long, Set<Long>> candidateAdjacency,
            Long overrideSystemId,
            Long overrideRoleId,
            Set<Long> overrideDirectUiIds,
            BusinessErrorCode violationCode) {
        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                candidateAdjacency,
                overrideSystemId,
                overrideRoleId,
                overrideDirectUiIds,
                violationCode);
    }
}
