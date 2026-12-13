package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationDecisionReport;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationTargetQuery;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;
import java.util.List;

/**
 * 范式一（{@code structured} 结构化事务脚本）：无状态鉴权模拟检查与五步决策路径解释服务（{@code AUTHZ-01}）。
 *
 * <p>遵循结构化范式标准流程：零 I/O 入参快检 -> 读取版本一致性快照 -> 校验操作者管辖部门子树 -> 调用纯领域判定策略 -> 组装响应 DTO。
 */
public class StructuredAuthorizationSimulationService implements AuthorizationSimulationUseCase {

    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final AuthorizationSimulationPolicy simulationPolicy;
    private final CurrentOperatorProvider operatorProvider;

    /**
     * 装配快照加载器、模拟鉴权纯领域策略与当前操作者提供方（由 {@code BackendParadigmCompositionConfig} 集中装配）。
     *
     * <p>职责：在结构化过程中直接串联入参快检、快照读取、部门子树核验与纯函数模拟计算。
     * <p>GRASP：控制器/过程协调（Controller）。
     *
     * @param snapshotLoader   关系库数据快照加载器
     * @param simulationPolicy 纯领域模拟鉴权与解释策略
     * @param operatorProvider 当前请求操作者上下文提供方
     */
    public StructuredAuthorizationSimulationService(
            RbacSnapshotPersistenceLoader snapshotLoader,
            AuthorizationSimulationPolicy simulationPolicy,
            CurrentOperatorProvider operatorProvider) {
        this.snapshotLoader = snapshotLoader;
        this.simulationPolicy = simulationPolicy;
        this.operatorProvider = operatorProvider;
    }

    /**
     * 执行无副作用的轻量级鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}）。
     *
     * <p>职责：完成前置校验与一致性快照读取，仅投影顶层 {@code allowed}、{@code reason} 与 {@code traceId}。
     * <p>GRASP：控制器（Controller）与信息专家（Information Expert）。
     *
     * @param command 模拟鉴权命令
     * @return 轻量级模拟鉴权检查结论
     */
    @Override
    public AuthorizationEvaluationResult evaluateAuthorization(AuthorizationSimulationCommand command) {
        SimulationDecisionReport report = executeSimulation(command);
        return new AuthorizationEvaluationResult(report.allowed(), report.reason(), report.traceId());
    }

    /**
     * 执行无副作用的完整五阶段鉴权决策路径解释（{@code POST /api/v1/authorization/explanations}）。
     *
     * <p>职责：复用同一套纯函数规则，完整输出状态、继承路径、约束检查、LOGIN 根启用链与 UI-API 映射轨迹。
     * <p>GRASP：控制器（Controller）与高内聚（High Cohesion）。
     *
     * @param command 模拟鉴权命令
     * @return 五阶段决策路径解释结果
     */
    @Override
    public AuthorizationExplanationResult explainAuthorization(AuthorizationSimulationCommand command) {
        SimulationDecisionReport report = executeSimulation(command);
        return toExplanationResult(report);
    }

    /**
     * 按 Fail-fast 顺序执行结构化模拟流程：入参快检 -> 加载一致快照 -> 核验部门子树代查资格 -> 纯内存推导。
     *
     * @param command 入站模拟命令
     * @return 纯领域模拟鉴权报告
     */
    private SimulationDecisionReport executeSimulation(AuthorizationSimulationCommand command) {
        SimulationTargetQuery query = toDomainQuery(command);
        simulationPolicy.validateQueryFast(query);
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        AuthorizationSimulationInputSnapshot snapshot = snapshotLoader.loadConsistentSimulationSnapshot(
                query.systemCode(), query.userId(), query.sessionId());
        simulationPolicy.assertOperatorCanInspectUser(actor, snapshot.userId(), snapshot.userDepartmentPath());
        return simulationPolicy.simulate(snapshot, query);
    }

    /**
     * 将入站命令转换为纯领域模拟查询对象。
     *
     * @param command 入站模拟鉴权命令
     * @return 纯领域模拟查询规约
     */
    public static SimulationTargetQuery toDomainQuery(AuthorizationSimulationCommand command) {
        if (command == null) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "模拟鉴权请求不能为空");
        }
        return new SimulationTargetQuery(
                command.systemCode(),
                command.userId(),
                command.sessionId(),
                command.simulatedActiveRoleIds(),
                command.uiPermissionCode(),
                command.apiOperationId(),
                command.httpMethod(),
                command.requestPath(),
                command.traceId());
    }

    /**
     * 将纯领域模拟决策报告映射为公共入站契约 {@link AuthorizationExplanationResult}。
     *
     * @param report 纯领域模拟决策报告
     * @return 公共契约五阶段解释结果
     */
    public static AuthorizationExplanationResult toExplanationResult(SimulationDecisionReport report) {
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
