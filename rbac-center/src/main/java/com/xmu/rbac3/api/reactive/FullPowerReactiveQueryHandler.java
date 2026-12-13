package com.xmu.rbac3.api.reactive;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.xmu.rbac3.api.common.AdminEnvelope;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase.AuthorizationSimulationCommand;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.reactive.ReactiveHighFrequencyQueryUseCase;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import java.util.List;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的 {@code Spring WebFlux} 高频只读请求处理器（与路由声明 {@link FullPowerReactiveRouterConfig} 职责分离）。
 *
 * <p>严格遵守包依赖边界：仅依赖 {@code service.port.*} 公共入站契约与令牌公钥端口，零基础设施耦合；
 * 所有响应与 Servlet MVC 平面保持字节级 JSON 契约一致。
 */
public class FullPowerReactiveQueryHandler {

    private final ReactiveHighFrequencyQueryUseCase reactiveQueryUseCase;
    private final JwtTokenPort jwtTokenPort;

    /**
     * 注入响应式高频查询入站用例与 JWKS 公钥端口。
     *
     * <p>职责：持有非阻塞查询契约与公钥输出端口，负责参数提取与 {@link ServerResponse} 序列化封装。
     * <p>GRASP：控制器（Controller）与高内聚（High Cohesion）。专职承担 WebFlux 请求参数解析与响应编组，不混杂路由表注册配置。
     *
     * @param reactiveQueryUseCase 响应式高频只读入站用例
     * @param jwtTokenPort         RS256 JWT 公钥集端口
     */
    public FullPowerReactiveQueryHandler(
            ReactiveHighFrequencyQueryUseCase reactiveQueryUseCase,
            JwtTokenPort jwtTokenPort) {
        this.reactiveQueryUseCase = reactiveQueryUseCase;
        this.jwtTokenPort = jwtTokenPort;
    }

    /**
     * 非阻塞返回平台当前 RS256 验签公钥 JWKS JSON。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleJwks(ServerRequest request) {
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(jwtTokenPort.publicJwks());
    }

    /**
     * 非阻塞处理 {@code GET /auth/me} 当前身份与合并权限查询。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleCurrentIdentity(ServerRequest request) {
        return reactiveQueryUseCase.getCurrentIdentityReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/api-permissions} 当前会话有效 API 操作列表查询。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleListApiPermissions(ServerRequest request) {
        return reactiveQueryUseCase.listCurrentApiPermissionsReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/api-permissions/{operationId}} 单项 API 权限核验。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleCheckApiPermission(ServerRequest request) {
        String operationId = request.pathVariable("operationId");
        return reactiveQueryUseCase.checkCurrentApiPermissionReactive(operationId)
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/permissions/{permission}} 单项 UI 权限短码核验。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleCheckUiPermission(ServerRequest request) {
        String permission = request.pathVariable("permission");
        return reactiveQueryUseCase.checkCurrentUiPermissionReactive(permission)
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/session/active-roles} 当前会话激活角色与动态约束状态查询。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleGetSessionActiveRoles(ServerRequest request) {
        return reactiveQueryUseCase.getSessionActiveRolesReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/departments} 启用态组织部门分页查询。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleListDepartments(ServerRequest request) {
        Long parentId = parseOptionalLong(request.queryParam("parentId"), "parentId");
        String keyword = request.queryParam("keyword").orElse(null);
        int page = parseIntOrDefault(request.queryParam("page"), 1, "page");
        int pageSize = parseIntOrDefault(request.queryParam("pageSize"), 100, "pageSize");
        return reactiveQueryUseCase
                .listEnabledDepartmentsReactive(new DepartmentDirectoryQuery(parentId, keyword, page, pageSize))
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/departments/{departmentId}/users} 指定部门活动用户分页查询。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleListDepartmentUsers(ServerRequest request) {
        long departmentId = parseRequiredLong(request.pathVariable("departmentId"), "departmentId");
        String keyword = request.queryParam("keyword").orElse(null);
        int page = parseIntOrDefault(request.queryParam("page"), 1, "page");
        int pageSize = parseIntOrDefault(request.queryParam("pageSize"), 8, "pageSize");
        return reactiveQueryUseCase
                .listEnabledDepartmentUsersReactive(new DepartmentUserQuery(departmentId, keyword, page, pageSize))
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/users/{userId}} 按永久 {@code subject} 解析用户档案查询。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    public Mono<ServerResponse> handleLookupUserBySubject(ServerRequest request) {
        String subject = request.pathVariable("userId");
        return reactiveQueryUseCase.lookupUserBySubjectReactive(subject)
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 响应式鉴权模拟检查请求体 DTO（经编译期 {@code CloneFactory} 转换为 {@link AuthorizationSimulationCommand}）。
     */
    @CopyTo(AuthorizationSimulationCommand.class)
    public record ReactiveSimulationRequestDto(
            String systemCode,
            Long userId,
            Long sessionId,
            List<Long> simulatedActiveRoleIds,
            String uiPermissionCode,
            String apiOperationId,
            String httpMethod,
            String requestPath
    ) {
    }

    /**
     * 非阻塞处理 {@code POST /api/v1/authorization/evaluations} 无状态鉴权模拟检查（{@code AUTHZ-01} &amp; {@code NFR-04} 第 9 项高频业务接口）。
     *
     * <p>职责：从 {@link ServerRequest} 异步反序列化请求体并绑定当前响应式请求的 {@code rbac3.traceId}，
     * 委托 {@link ReactiveHighFrequencyQueryUseCase#evaluateAuthorizationReactive} 执行只读模拟并封装为管理端 {@link AdminEnvelope}。
     * <p>GRASP：控制器（Controller）与保护变化（Protected Variations）。保持与 Servlet MVC 平面 100% 相同的信封结构与错误码语义。
     *
     * @param request WebFlux 请求对象
     * @return 200 管理端信封 JSON 响应流
     */
    public Mono<ServerResponse> handleEvaluateAuthorization(ServerRequest request) {
        String traceId = request.attribute("rbac3.traceId").map(Object::toString).orElse("");
        return request.bodyToMono(ReactiveSimulationRequestDto.class)
                .switchIfEmpty(Mono.error(new BusinessException(
                        BusinessErrorCode.INVALID_ARGUMENT, "模拟鉴权请求体不能为空")))
                .flatMap(dto -> {
                    if (dto.userId() == null) {
                        return Mono.error(new BusinessException(
                                BusinessErrorCode.INVALID_ARGUMENT, "userId 不能为空且必须为正整数"));
                    }
                    AuthorizationSimulationCommand seed = new AuthorizationSimulationCommand(
                            null, dto.userId(), null, null, null, null, null, null, traceId);
                    AuthorizationSimulationCommand cmd = CloneFactory.copy(seed, dto);
                    return reactiveQueryUseCase.evaluateAuthorizationReactive(cmd);
                })
                .flatMap(res -> ServerResponse.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(new AdminEnvelope<>(res, traceId)));
    }

    /**
     * 解析可选的长整型查询参数，为空白时返回 {@code null}，格式非法时抛出 {@code 400 INVALID_ARGUMENT}。
     *
     * @param opt  可选查询参数字符串
     * @param name 参数名称
     * @return 解析后的长整型值或 {@code null}
     */
    private static Long parseOptionalLong(Optional<String> opt, String name) {
        if (opt.isEmpty() || opt.get().isBlank()) {
            return null;
        }
        return parseRequiredLong(opt.get().trim(), name);
    }

    /**
     * 解析必填长整型路径或查询参数，非整数格式时快速失败返回 {@code 400 INVALID_ARGUMENT}。
     *
     * @param raw  原始字符串
     * @param name 参数名称
     * @return 解析后的长整型值
     */
    private static long parseRequiredLong(String raw, String name) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "参数 " + name + " 必须为有效整数");
        }
    }

    /**
     * 解析可选整型分页参数，缺省或空白时使用默认值，非整数格式时抛出 {@code 400 INVALID_ARGUMENT}。
     *
     * @param opt        可选查询参数字符串
     * @param defaultVal 缺省默认值
     * @param name       参数名称
     * @return 解析后的整型值
     */
    private static int parseIntOrDefault(Optional<String> opt, int defaultVal, String name) {
        if (opt.isEmpty() || opt.get().isBlank()) {
            return defaultVal;
        }
        try {
            return Integer.parseInt(opt.get().trim());
        } catch (NumberFormatException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "参数 " + name + " 必须为有效整数");
        }
    }
}
