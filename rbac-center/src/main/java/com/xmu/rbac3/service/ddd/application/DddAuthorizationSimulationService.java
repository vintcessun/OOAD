package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.service.ddd.domain.AuthorizationSimulationAggregate;
import com.xmu.rbac3.service.ddd.domain.DddAuthorizationSimulationRepository;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationDecisionReport;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationTargetQuery;
import java.util.List;

/**
 * 范式二（{@code ddd} 领域驱动设计）：鉴权模拟检查与五步决策路径解释应用服务（{@code AUTHZ-01}，零基础设施依赖）。
 *
 * <p>应用层仅负责入参前置快检、提取当前操作者、通过领域窄仓储加载 {@link AuthorizationSimulationAggregate}、
 * 协调领域聚合与纯策略完成判定，并在应用边界将领域报告单向映射为入站用例结果 DTO。
 */
public class DddAuthorizationSimulationService implements AuthorizationSimulationUseCase {

    private final DddAuthorizationSimulationRepository repository;
    private final AuthorizationSimulationPolicy simulationPolicy;
    private final CurrentOperatorProvider operatorProvider;

    /**
     * 装配 DDD 鉴权模拟窄仓储、纯领域模拟策略与操作者提供方。
     *
     * <p>职责：编排只读模拟用例流程，维持纯领域聚合与入站契约 DTO 的严格解耦。
     * <p>GRASP：控制器/应用协调（Controller）与低耦合（Low Coupling）。
     *
     * @param repository       DDD 鉴权模拟窄仓储
     * @param simulationPolicy 纯领域模拟鉴权策略
     * @param operatorProvider 当前操作者上下文提供方
     */
    public DddAuthorizationSimulationService(
            DddAuthorizationSimulationRepository repository,
            AuthorizationSimulationPolicy simulationPolicy,
            CurrentOperatorProvider operatorProvider) {
        this.repository = repository;
        this.simulationPolicy = simulationPolicy;
        this.operatorProvider = operatorProvider;
    }

    /**
     * 执行无副作用的轻量级鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}）。
     *
     * @param command 模拟鉴权命令
     * @return 轻量级模拟鉴权检查结论
     */
    @Override
    public AuthorizationEvaluationResult evaluateAuthorization(AuthorizationSimulationCommand command) {
        SimulationDecisionReport report = orchestrateSimulation(command);
        return new AuthorizationEvaluationResult(report.allowed(), report.reason(), report.traceId());
    }

    /**
     * 执行无副作用的完整五阶段鉴权决策路径解释（{@code POST /api/v1/authorization/explanations}）。
     *
     * @param command 模拟鉴权命令
     * @return 五阶段决策路径解释结果
     */
    @Override
    public AuthorizationExplanationResult explainAuthorization(AuthorizationSimulationCommand command) {
        SimulationDecisionReport report = orchestrateSimulation(command);
        return mapToExplanationResult(report);
    }

    /**
     * 协调入参快检、操作者提取、领域聚合装载与领域评估。
     */
    private SimulationDecisionReport orchestrateSimulation(AuthorizationSimulationCommand command) {
        if (command == null) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "模拟鉴权请求不能为空");
        }
        SimulationTargetQuery query = new SimulationTargetQuery(
                command.systemCode(),
                command.userId(),
                command.sessionId(),
                command.simulatedActiveRoleIds(),
                command.uiPermissionCode(),
                command.apiOperationId(),
                command.httpMethod(),
                command.requestPath(),
                command.traceId());
        simulationPolicy.validateQueryFast(query);
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        AuthorizationSimulationAggregate aggregate = repository.loadConsistentAggregate(
                query.systemCode(), query.userId(), query.sessionId());
        return aggregate.evaluateForOperator(actor, query, simulationPolicy);
    }

    /**
     * 在 DDD 应用层边界将纯领域决策报告映射为入站用例契约 {@link AuthorizationExplanationResult}。
     */
    private static AuthorizationExplanationResult mapToExplanationResult(SimulationDecisionReport report) {
        List<SimulatedRoleSummary> roles = report.activatableRoles().stream()
                .map(r -> new SimulatedRoleSummary(r.id(), r.code(), r.name()))
                .toList();
        List<DecisionStepTrace> steps = report.decisionSteps().stream()
                .map(s -> new DecisionStepTrace(s.stepCode(), s.stepTitle(), s.passed(), s.detail()))
                .toList();
        return new AuthorizationExplanationResult(
                report.allowed(),
                report.reason(),
                report.traceId(),
                report.systemCode(),
                report.systemStatus(),
                report.userId(),
                report.userSubject(),
                report.userStatus(),
                report.integrityVerified(),
                roles,
                report.simulatedActiveRoleIds(),
                report.effectiveRoleCodes(),
                report.inheritancePathsByRole(),
                report.userRoleConstraintViolations(),
                report.rolePermissionConstraintViolations(),
                report.loginRootSatisfied(),
                report.effectiveUiCodes(),
                report.matchedUiToApiMappings(),
                steps);
    }
}
