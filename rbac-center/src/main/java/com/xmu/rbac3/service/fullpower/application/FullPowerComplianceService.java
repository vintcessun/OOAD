package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerComplianceGateway;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import java.util.Map;
import java.util.Set;

/**
 * FullPower 范式在业务层的合规与委派上界协作网关实现（由 {@code BackendParadigmCompositionConfig} 集中装配，零基础设施耦合）。
 *
 * <p>设计迁移说明：把授权委派上界裁决与 RBAC2 静态约束裁决保留在 {@code service.fullpower.application} 业务层，
 * 仅依赖纯契约 {@link ConstraintRuleEngine} 与纯领域策略 {@link OperatorPrivilegeCeilingPolicy} /
 * {@link StaticConstraintCompliancePolicy}，底层持久化适配器只提供不可变数据快照。
 */
public class FullPowerComplianceService implements FullPowerComplianceGateway {

    private final FullPowerRolePersistencePort persistencePort;
    private final ConstraintRuleEngine constraintRuleEngine;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;

    /**
     * 装配 FullPower 角色持久化快照读取端口、约束评估引擎契约与纯业务策略。
     *
     * <p>职责：桥接满血领域对象的合规协作网关请求与纯业务策略裁决。
     * <p>GRASP：间接（Indirection）与高内聚（High Cohesion）。将快照获取与纯内存规则判断组合在业务层，保持持久化适配器纯粹。
     *
     * @param persistencePort      FullPower 角色与约束快照读取端口
     * @param constraintRuleEngine 多态约束评估引擎契约
     * @param ceilingPolicy        操作者授权委派上界与根部门保护策略
     * @param compliancePolicy     全局静态约束与角色-权限约束合规策略
     */
    public FullPowerComplianceService(
            FullPowerRolePersistencePort persistencePort,
            ConstraintRuleEngine constraintRuleEngine,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy) {
        this.persistencePort = persistencePort;
        this.constraintRuleEngine = constraintRuleEngine;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
    }

    /**
     * 委托约束评估引擎契约执行零 I/O 规则结构合法性校验。
     *
     * <p>职责：校验成员数量、上下界与参数完整性。
     * <p>GRASP：多态（Polymorphism）。按规则键分发至具体评估器定义校验逻辑。
     *
     * @param draft 约束规则草稿
     */
    @Override
    public void validateConstraintDefinition(ConstraintRuleSpec draft) {
        constraintRuleEngine.validateRuleDefinition(draft);
    }

    /**
     * 判断规则生效时是否需要复核存量数据或角色图。
     *
     * <p>职责：查询规则键绑定的强制生效阶段是否为 {@code STATIC_MUTATION}。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param spec 约束规则规约
     * @return 静态规则或 DSD 规则返回 {@code true}
     */
    @Override
    public boolean requiresComplianceCheck(ConstraintRuleSpec spec) {
        return constraintRuleEngine.getRequired(spec.key()).requiresComplianceCheck();
    }

    /**
     * 核验操作者的根部门（{@code /1/}）全局配置写资格。
     *
     * <p>职责：阻断非根部门管理用户修改全局角色、继承图或约束配置。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param actor 当前操作者上下文
     */
    @Override
    public void assertRootDepartmentOperator(OperatorContext actor) {
        ceilingPolicy.assertRootDepartmentOperator(actor);
    }

    /**
     * 核验触及内置 {@code SUPER_ADMIN} 角色的操作者具备根部门资格与当前会话有效超级管理员身份。
     *
     * <p>职责：阻断无 {@code SUPER_ADMIN} 有效角色的根部门管理员触碰内置角色或其关联继承边。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param actor 当前操作者上下文
     */
    @Override
    public void assertSuperAdminForBuiltinRole(OperatorContext actor) {
        ceilingPolicy.assertSuperAdminForBuiltinRole(actor);
    }

    /**
     * 核验角色直接赋权新增的 UI 资源未超出操作者当前会话在目标系统的授权委派上界。
     *
     * <p>职责：防止操作者授予自身当前会话未持有的权限。
     * <p>GRASP：信息专家（Information Expert）。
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
     * <p>职责：跨越全部启用系统核算继承闭包增量并拦截越界扩权。
     * <p>GRASP：间接（Indirection）与信息专家（Information Expert）。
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
     * <p>职责：统一复核全部启用系统的静态用户-角色约束与角色-权限约束。
     * <p>GRASP：间接（Indirection）与高内聚（High Cohesion）。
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
