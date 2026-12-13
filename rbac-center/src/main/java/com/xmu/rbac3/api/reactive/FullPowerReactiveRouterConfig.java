package com.xmu.rbac3.api.reactive;

import com.xmu.rbac3.service.port.reactive.ReactiveHighFrequencyQueryUseCase;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;

/**
 * {@code fullpower} 范式专属的 {@code Spring WebFlux} 函数式路由表配置（将路由声明与请求处理器 {@link FullPowerReactiveQueryHandler} 分离）。
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerReactiveRouterConfig {

    /**
     * 构造响应式高频只读路由配置器。
     */
    public FullPowerReactiveRouterConfig() {
    }

    /**
     * 装配 {@code fullpower} WebFlux 高频只读请求处理器 Bean。
     *
     * <p>职责：注入响应式查询契约与公钥集端口以构建独立请求处理器。
     * <p>GRASP：创建者（Creator）与低耦合（Low Coupling）。
     *
     * @param reactiveQueryUseCase 响应式高频只读入站用例
     * @param jwtTokenPort         RS256 JWT 公钥集端口
     * @return 高频只读请求处理器
     */
    @Bean
    public FullPowerReactiveQueryHandler fullPowerReactiveQueryHandler(
            ReactiveHighFrequencyQueryUseCase reactiveQueryUseCase,
            JwtTokenPort jwtTokenPort) {
        return new FullPowerReactiveQueryHandler(reactiveQueryUseCase, jwtTokenPort);
    }

    /**
     * 声明 {@code fullpower} 响应式平面全部 9 项高频只读业务端点（{@code NFR-04}）及公开 JWKS 公钥端点的函数式路由表。
     *
     * <p>职责：集中声明 URL 路径与 HTTP 动词到 {@link FullPowerReactiveQueryHandler} 处理函数的绑定关系。
     *
     * @param handler 高频只读请求处理器
     * @return WebFlux 函数式路由表 Bean
     */
    @Bean
    public RouterFunction<ServerResponse> fullPowerHighFrequencyReadRouter(FullPowerReactiveQueryHandler handler) {
        return RouterFunctions.route()
                .GET("/.well-known/jwks.json", handler::handleJwks)
                .GET("/auth/me", handler::handleCurrentIdentity)
                .GET("/auth/api-permissions", handler::handleListApiPermissions)
                .GET("/auth/api-permissions/{operationId}", handler::handleCheckApiPermission)
                .GET("/auth/permissions/{permission}", handler::handleCheckUiPermission)
                .GET("/auth/session/active-roles", handler::handleGetSessionActiveRoles)
                .GET("/auth/departments", handler::handleListDepartments)
                .GET("/auth/departments/{departmentId}/users", handler::handleListDepartmentUsers)
                .GET("/auth/users/{userId}", handler::handleLookupUserBySubject)
                .POST("/api/v1/authorization/evaluations", handler::handleEvaluateAuthorization)
                .build();
    }
}
