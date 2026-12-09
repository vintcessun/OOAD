package com.xmu.rbac3.api.reactive;

import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.reactive.ReactiveHighFrequencyQueryUseCase;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的 {@code Spring WebFlux} 函数式路由（{@link RouterFunction}）与高频只读处理器集合。
 *
 * <p>严格遵守包依赖边界：仅依赖 {@code service.port.*} 公共入站契约与令牌公钥端口，零基础设施耦合；
 * 所有响应与 Servlet MVC 平面保持字节级 JSON 契约一致。
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerReactiveRouterAndHandlers {

    private final ReactiveHighFrequencyQueryUseCase reactiveQueryUseCase;
    private final JwtTokenPort jwtTokenPort;

    /**
     * 注入响应式高频查询入站用例与 JWKS 公钥端口。
     *
     * <p>职责：持有非阻塞查询契约与公钥输出端口。
     * <p>GRASP：控制器（Controller）与低耦合（Low Coupling）。通过函数式路由将 HTTP 请求无阻塞映射至响应式数据流。
     *
     * @param reactiveQueryUseCase 响应式高频只读入站用例
     * @param jwtTokenPort         RS256 JWT 公钥集端口
     */
    public FullPowerReactiveRouterAndHandlers(
            ReactiveHighFrequencyQueryUseCase reactiveQueryUseCase,
            JwtTokenPort jwtTokenPort) {
        this.reactiveQueryUseCase = reactiveQueryUseCase;
        this.jwtTokenPort = jwtTokenPort;
    }

    /**
     * 声明 {@code fullpower} 响应式平面全部高频只读端点的函数式路由表。
     *
     * <p>职责：统一绑定 JWKS 公钥、当前身份、API/UI 权限判定、会话激活角色与组织目录查询端点。
     *
     * @return WebFlux 函数式路由表 Bean
     */
    @Bean
    public RouterFunction<ServerResponse> fullPowerHighFrequencyReadRouter() {
        return RouterFunctions.route()
                .GET("/.well-known/jwks.json", this::handleJwks)
                .GET("/auth/me", this::handleCurrentIdentity)
                .GET("/auth/api-permissions", this::handleListApiPermissions)
                .GET("/auth/api-permissions/{operationId}", this::handleCheckApiPermission)
                .GET("/auth/permissions/{permission}", this::handleCheckUiPermission)
                .GET("/auth/session/active-roles", this::handleGetSessionActiveRoles)
                .GET("/auth/departments", this::handleListDepartments)
                .GET("/auth/departments/{departmentId}/users", this::handleListDepartmentUsers)
                .GET("/auth/users/{userId}", this::handleLookupUserBySubject)
                .build();
    }

    /**
     * 非阻塞返回平台当前 RS256 验签公钥 JWKS JSON。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    private Mono<ServerResponse> handleJwks(ServerRequest request) {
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
    private Mono<ServerResponse> handleCurrentIdentity(ServerRequest request) {
        return reactiveQueryUseCase.getCurrentIdentityReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/api-permissions} 当前会话有效 API 操作列表查询。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    private Mono<ServerResponse> handleListApiPermissions(ServerRequest request) {
        return reactiveQueryUseCase.listCurrentApiPermissionsReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/api-permissions/{operationId}} 单项 API 权限核验。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    private Mono<ServerResponse> handleCheckApiPermission(ServerRequest request) {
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
    private Mono<ServerResponse> handleCheckUiPermission(ServerRequest request) {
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
    private Mono<ServerResponse> handleGetSessionActiveRoles(ServerRequest request) {
        return reactiveQueryUseCase.getSessionActiveRolesReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    /**
     * 非阻塞处理 {@code GET /auth/departments} 启用态组织部门分页查询。
     *
     * @param request WebFlux 请求对象
     * @return 200 JSON 响应流
     */
    private Mono<ServerResponse> handleListDepartments(ServerRequest request) {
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
    private Mono<ServerResponse> handleListDepartmentUsers(ServerRequest request) {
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
    private Mono<ServerResponse> handleLookupUserBySubject(ServerRequest request) {
        String subject = request.pathVariable("userId");
        return reactiveQueryUseCase.lookupUserBySubjectReactive(subject)
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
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
