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
 * {@code fullpower} 范式专属的 {@code Spring WebFlux} 函数式路由（{@link RouterFunction}）与高频只读处理器集合
 * （成绩办法 V8 第 5、6、7 条）。
 *
 * <p>严格遵守包依赖边界：仅依赖 {@code service.port.*} 公共入站契约与令牌公钥端口，零基础设施耦合；
 * 所有响应与 Servlet MVC 平面保持 100% 字节级 JSON 契约一致。
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerReactiveRouterAndHandlers {

    private final ReactiveHighFrequencyQueryUseCase reactiveQueryUseCase;
    private final JwtTokenPort jwtTokenPort;

    /**
     * 责任：注入响应式高频查询入站用例与 JWKS 公钥端口。
     *
     * <p>GRASP：控制器与低耦合（Controller &amp; Low Coupling）。通过函数式路由将 HTTP 请求无阻塞映射至响应式数据流。
     */
    public FullPowerReactiveRouterAndHandlers(
            ReactiveHighFrequencyQueryUseCase reactiveQueryUseCase,
            JwtTokenPort jwtTokenPort) {
        this.reactiveQueryUseCase = reactiveQueryUseCase;
        this.jwtTokenPort = jwtTokenPort;
    }

    /**
     * 责任：声明 {@code fullpower} 响应式平面全部高频只读端点函数式路由表。
     *
     * <p>遵循 {@code reactor-webflux} 规范：处理器返回组合后的 {@link Mono}，由 WebFlux 框架完成终端订阅。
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

    private Mono<ServerResponse> handleJwks(ServerRequest request) {
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(jwtTokenPort.publicJwks());
    }

    private Mono<ServerResponse> handleCurrentIdentity(ServerRequest request) {
        return reactiveQueryUseCase.getCurrentIdentityReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    private Mono<ServerResponse> handleListApiPermissions(ServerRequest request) {
        return reactiveQueryUseCase.listCurrentApiPermissionsReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    private Mono<ServerResponse> handleCheckApiPermission(ServerRequest request) {
        String operationId = request.pathVariable("operationId");
        return reactiveQueryUseCase.checkCurrentApiPermissionReactive(operationId)
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    private Mono<ServerResponse> handleCheckUiPermission(ServerRequest request) {
        String permission = request.pathVariable("permission");
        return reactiveQueryUseCase.checkCurrentUiPermissionReactive(permission)
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    private Mono<ServerResponse> handleGetSessionActiveRoles(ServerRequest request) {
        return reactiveQueryUseCase.getSessionActiveRolesReactive()
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    private Mono<ServerResponse> handleListDepartments(ServerRequest request) {
        Long parentId = parseOptionalLong(request.queryParam("parentId"), "parentId");
        String keyword = request.queryParam("keyword").orElse(null);
        int page = parseIntOrDefault(request.queryParam("page"), 1, "page");
        int pageSize = parseIntOrDefault(request.queryParam("pageSize"), 100, "pageSize");
        return reactiveQueryUseCase
                .listEnabledDepartmentsReactive(new DepartmentDirectoryQuery(parentId, keyword, page, pageSize))
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    private Mono<ServerResponse> handleListDepartmentUsers(ServerRequest request) {
        long departmentId = parseRequiredLong(request.pathVariable("departmentId"), "departmentId");
        String keyword = request.queryParam("keyword").orElse(null);
        int page = parseIntOrDefault(request.queryParam("page"), 1, "page");
        int pageSize = parseIntOrDefault(request.queryParam("pageSize"), 8, "pageSize");
        return reactiveQueryUseCase
                .listEnabledDepartmentUsersReactive(new DepartmentUserQuery(departmentId, keyword, page, pageSize))
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    private Mono<ServerResponse> handleLookupUserBySubject(ServerRequest request) {
        String subject = request.pathVariable("userId");
        return reactiveQueryUseCase.lookupUserBySubjectReactive(subject)
                .flatMap(res -> ServerResponse.ok().contentType(MediaType.APPLICATION_JSON).bodyValue(res));
    }

    private static Long parseOptionalLong(Optional<String> opt, String name) {
        if (opt.isEmpty() || opt.get().isBlank()) {
            return null;
        }
        return parseRequiredLong(opt.get().trim(), name);
    }

    private static long parseRequiredLong(String raw, String name) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "参数 " + name + " 必须为有效整数");
        }
    }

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
