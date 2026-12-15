package com.xmu.rbac3.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.api.common.HttpErrorStatusMapper;
import com.xmu.rbac3.infrastructure.integration.CourseIntegrationProxyFilter;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.infrastructure.security.ServletJwtApiGateFilter;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Servlet MVC 平面 Spring Security 无状态安全过滤链装配配置（请求过滤与路由鉴权逻辑已解耦至 {@link ServletJwtApiGateFilter}）。
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ServletSecurityConfig {

    private final ServletJwtApiGateFilter jwtApiGateFilter;
    private final CourseIntegrationProxyFilter courseIntegrationProxyFilter;

    /**
     * 装配 Servlet 入口安全过滤链所需的独立认证与路由守门过滤器。
     *
     * <p>职责：构建 {@link ServletJwtApiGateFilter}，不再每次请求全表加载 {@code sys_role}，亦不在配置类中内嵌庞大过滤器。
     * <p>GRASP：高内聚（High Cohesion）与低耦合（Low Coupling）。
     *
     * @param jwtTokenPort             RS256 JWT 解析与验签端口
     * @param tokenRevocationRepo      令牌撤销名单仓储
     * @param userRepo                 用户主表仓储
     * @param departmentRepo           部门表仓储
     * @param systemRepo               业务系统表仓储
     * @param apiOperationRepo         受控 API 路由登记表仓储
     * @param hmacSupport              用户行 HMAC-SHA256 验签组件
     * @param sessionAuthzSnapshotPort 作用域会话快照与委派上界解析端口
     * @param objectMapper             错误响应 JSON 序列化器
     */
    public ServletSecurityConfig(
            JwtTokenPort jwtTokenPort,
            @Lazy TokenRevocationJpaRepository tokenRevocationRepo,
            @Lazy UserJpaRepository userRepo,
            @Lazy DepartmentJpaRepository departmentRepo,
            @Lazy SystemJpaRepository systemRepo,
            @Lazy ApiOperationJpaRepository apiOperationRepo,
            @Lazy HmacIntegrityPersistenceSupport hmacSupport,
            @Lazy SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            ObjectMapper objectMapper,
            @Value("${app.integration.service-key:}") String integrationServiceKey,
            @Value("${app.course.upstream:}") String courseUpstream) {
        this.jwtApiGateFilter = new ServletJwtApiGateFilter(
                jwtTokenPort,
                tokenRevocationRepo,
                userRepo,
                departmentRepo,
                systemRepo,
                apiOperationRepo,
                hmacSupport,
                sessionAuthzSnapshotPort,
                objectMapper,
                HttpErrorStatusMapper::toHttpStatusCode,
                integrationServiceKey);
        this.courseIntegrationProxyFilter = new CourseIntegrationProxyFilter(
                courseUpstream,
                jwtTokenPort,
                tokenRevocationRepo,
                userRepo,
                hmacSupport,
                sessionAuthzSnapshotPort,
                objectMapper,
                HttpErrorStatusMapper::toHttpStatusCode);
    }

    /**
     * 向业务层与领域层提供不耦合 {@link SecurityContextHolder} 的当前操作者读取端口实现。
     *
     * <p>职责：从当前 Servlet 请求线程的 Spring Security 上下文提取已验签的 {@link OperatorContext}。
     * <p>GRASP：间接（Indirection）与保护变化（Protected Variations）。
     *
     * @return Servlet 平面的当前操作者提供者 Bean
     */
    @Bean
    public CurrentOperatorProvider servletCurrentOperatorProvider() {
        return new CurrentOperatorProvider() {
            @Override
            public OperatorContext requireCurrentOperator() {
                OperatorContext ctx = currentOperatorOrNull();
                if (ctx == null) {
                    throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "未登录或访问令牌缺失");
                }
                return ctx;
            }

            @Override
            public OperatorContext currentOperatorOrNull() {
                Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                if (auth != null && auth.getPrincipal() instanceof OperatorContext operator) {
                    return operator;
                }
                return null;
            }
        };
    }

    /**
     * 构建无状态 JWT 认证与登记路由默认拒绝守门的 Servlet {@link SecurityFilterChain}。
     *
     * <p>职责：开放登录、JWKS 与健康检查公开端点，对全部其余请求挂载 {@link ServletJwtApiGateFilter}。
     * <p>GRASP：前置守门（Gatekeeper）。
     *
     * @param http Spring Security HTTP 构建器
     * @return 已装配的无状态安全过滤链
     * @throws Exception 安全配置构建异常
     */
    @Bean
    public SecurityFilterChain servletSecurityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(reg -> reg
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/auth/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/prometheus").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint((req, resp, ex) ->
                                jwtApiGateFilter.writeFilterErrorJson(req, resp, 401, "UNAUTHENTICATED", "请先登录权限中心"))
                        .accessDeniedHandler((req, resp, ex) ->
                                jwtApiGateFilter.writeFilterErrorJson(req, resp, 403, "FORBIDDEN", "没有权限调用该接口")))
                .addFilterBefore(jwtApiGateFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(courseIntegrationProxyFilter, ServletJwtApiGateFilter.class);
        return http.build();
    }
}
