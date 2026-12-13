package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationDecisionReport;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationTargetQuery;
import java.util.List;

/**
 * 范式三（{@code fullpower} 满血模型，Servlet MVC 平面）：超薄鉴权模拟与决策路径解释转发服务（{@code AUTHZ-01}）。
 *
 * <p>仅负责提取当前操作者、从 {@link FullPowerAuthorizationCatalogService} 打开满血模拟主体对象并转发调用，
 * 在应用边界将领域报告投影为入站用例契约 DTO。
 */
public class FullPowerAuthorizationSimulationService implements AuthorizationSimulationUseCase {

    private final FullPowerAuthorizationCatalogService catalogService;
    private final CurrentOperatorProvider operatorProvider;

    /**
     * 装配满血鉴权模拟目录服务与当前操作者提供方。
     *
     * <p>职责：维持极薄应用转发边界，业务校验与快照协同全部下沉至满血领域对象。
     * <p>GRASP：间接（Indirection）。
     *
     * @param catalogService   满血鉴权模拟目录服务
     * @param operatorProvider 当前请求操作者提供方
     */
    public FullPowerAuthorizationSimulationService(
            FullPowerAuthorizationCatalogService catalogService,
            CurrentOperatorProvider operatorProvider) {
        this.catalogService = catalogService;
        this.operatorProvider = operatorProvider;
    }

    /**
     * 转发至满血模拟主体对象完成轻量级鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}）。
     *
     * @param command 模拟鉴权命令
     * @return 轻量级模拟鉴权检查结论
     */
    @Override
    public AuthorizationEvaluationResult evaluateAuthorization(AuthorizationSimulationCommand command) {
        SimulationDecisionReport report = forwardToFullPowerSubject(command);
        return new AuthorizationEvaluationResult(report.allowed(), report.reason(), report.traceId());
    }

    /**
     * 转发至满血模拟主体对象完成完整五阶段鉴权决策路径解释（{@code POST /api/v1/authorization/explanations}）。
     *
     * @param command 模拟鉴权命令
     * @return 五阶段决策路径解释结果
     */
    @Override
    public AuthorizationExplanationResult explainAuthorization(AuthorizationSimulationCommand command) {
        SimulationDecisionReport report = forwardToFullPowerSubject(command);
        return mapToExplanationResult(report);
    }

    /**
     * 提取当前操作者并委托满血模拟主体对象执行模拟推导。
     */
    private SimulationDecisionReport forwardToFullPowerSubject(AuthorizationSimulationCommand command) {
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
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        return catalogService
                .openSimulatedSubject(command.systemCode(), command.userId())
                .simulateAccess(actor, query);
    }

    /**
     * 在应用边界将纯领域模拟报告映射为入站用例契约 {@link AuthorizationExplanationResult}。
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
