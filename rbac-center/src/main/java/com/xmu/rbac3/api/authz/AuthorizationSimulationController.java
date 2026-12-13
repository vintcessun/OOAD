package com.xmu.rbac3.api.authz;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.xmu.rbac3.api.common.AdminEnvelope;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase.AuthorizationEvaluationResult;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase.AuthorizationExplanationResult;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase.AuthorizationSimulationCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 共享 HTTP 入口：鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}）与五步决策路径解释
 * （{@code POST /api/v1/authorization/explanations}）控制器（{@code AUTHZ-01}）。
 *
 * <p>设计边界：
 * <ul>
 *   <li>仅依赖 {@link AuthorizationSimulationUseCase} 纯契约接口，对 {@code structured} / {@code ddd} / {@code fullpower} 零耦合；</li>
 *   <li>将检查与解释拆分为两个独立端点与两个独立业务方法调用，零布尔控制耦合；</li>
 *   <li>在入口层统一提取当前请求 {@code traceId} 并经编译期 {@code CloneFactory} 注入命令对象，确保领域策略层完全无状态、不触碰 {@code MDC}。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/authorization")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AuthorizationSimulationController {

    private final AuthorizationSimulationUseCase simulationUseCase;

    /**
     * 装配跨三套后端范式共享的鉴权模拟与决策解释入站用例契约。
     *
     * <p>职责：持有稳定入站接口，屏蔽底层具体后端设计范式差异。
     * <p>GRASP：控制器（Controller）与多态（Polymorphism）。
     *
     * @param simulationUseCase 鉴权模拟与解释入站用例契约
     */
    public AuthorizationSimulationController(AuthorizationSimulationUseCase simulationUseCase) {
        this.simulationUseCase = simulationUseCase;
    }

    /**
     * 鉴权模拟与决策路径解释共享的 HTTP 请求体 DTO（经编译期 {@code @CopyTo} 生成到 {@link AuthorizationSimulationCommand} 的静态复制器）。
     *
     * @param systemCode             目标业务系统唯一编码
     * @param userId                 被查目标用户主键 ID
     * @param sessionId              可选参考会话主键 ID
     * @param simulatedActiveRoleIds 可选候选模拟激活直接角色列表
     * @param uiPermissionCode       可选待核验 UI 菜单/按钮短码
     * @param apiOperationId         可选待核验后端 API 操作标识
     * @param httpMethod             可选 HTTP 请求方法
     * @param requestPath            可选请求 URI 路径
     */
    @CopyTo(AuthorizationSimulationCommand.class)
    public record AuthorizationSimulationDto(
            @NotBlank String systemCode,
            @Positive long userId,
            Long sessionId,
            List<Long> simulatedActiveRoleIds,
            String uiPermissionCode,
            String apiOperationId,
            String httpMethod,
            String requestPath
    ) {
    }

    /**
     * 执行无副作用的鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}），返回 {@code allowed}、{@code reason} 与 {@code traceId}。
     *
     * <p>职责：通过编译期 {@link CloneFactory} 将 DTO 复制为命令并绑定当前请求 {@code traceId}，委托用例服务返回管理端信封。
     * <p>GRASP：控制器（Controller）。在传输边界完成参数绑定、追踪号提取与协议信封组装。
     *
     * @param dto 模拟鉴权请求体
     * @return 管理端标准响应信封
     */
    @PostMapping("/evaluations")
    public AdminEnvelope<AuthorizationEvaluationResult> evaluateAuthorization(
            @Valid @RequestBody AuthorizationSimulationDto dto) {
        AuthorizationSimulationCommand cmd = toCommandWithTraceId(dto);
        return AdminEnvelope.of(simulationUseCase.evaluateAuthorization(cmd));
    }

    /**
     * 执行无副作用的完整鉴权决策路径解释（{@code POST /api/v1/authorization/explanations}），返回五阶段判定轨迹与溯源详情。
     *
     * <p>职责：通过独立端点调用 {@link AuthorizationSimulationUseCase#explainAuthorization}，与轻量级检查方法彻底解耦。
     * <p>GRASP：控制器（Controller）。
     *
     * @param dto 模拟鉴权请求体
     * @return 包含五阶段决策轨迹的管理端响应信封
     */
    @PostMapping("/explanations")
    public AdminEnvelope<AuthorizationExplanationResult> explainAuthorization(
            @Valid @RequestBody AuthorizationSimulationDto dto) {
        AuthorizationSimulationCommand cmd = toCommandWithTraceId(dto);
        return AdminEnvelope.of(simulationUseCase.explainAuthorization(cmd));
    }

    /**
     * 利用编译期 {@link CloneFactory} 将请求 DTO 复制为 {@link AuthorizationSimulationCommand} 并填入当前请求 MDC {@code traceId}。
     *
     * <p>职责：集中维护 DTO -> Command 的编译期字段复制与追踪号注入。
     *
     * @param dto 校验通过的 HTTP 请求 DTO
     * @return 携带 {@code traceId} 的不可变模拟鉴权命令
     */
    private static AuthorizationSimulationCommand toCommandWithTraceId(AuthorizationSimulationDto dto) {
        String traceId = MDC.get("traceId");
        AuthorizationSimulationCommand seed = new AuthorizationSimulationCommand(
                null, 0L, null, null, null, null, null, null, traceId);
        return CloneFactory.copy(seed, dto);
    }
}
