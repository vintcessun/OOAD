package com.xmu.rbac3.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.mongo.MongoOperationalLogAdapter;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveReadPort;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort.OperationLogEntry;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的 {@code Spring WebFlux} 响应式安全过滤链、非阻塞 MongoDB 运行日志过滤器与全局异常处理器。
 */
@Configuration
@EnableWebFluxSecurity
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class ReactiveFullPowerSecurityConfig {

    public static final String EXCHANGE_TRACE_ID_ATTR = "rbac3.traceId";
    public static final String EXCHANGE_ACTOR_ATTR = "rbac3.actorSubject";
    public static final String EXCHANGE_AUDIENCE_ATTR = "rbac3.audienceSystem";

    private final JwtTokenPort jwtTokenPort;
    private final FullPowerReactiveReadPort reactiveReadPort;
    private final MongoOperationalLogAdapter mongoLogAdapter;
    private final ObjectMapper objectMapper;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * 装配 RS256 令牌验签端口、R2DBC 只读网关、响应式 MongoDB 日志适配器与 JSON 序列化器。
     *
     * <p>职责：将 WebFlux 认证准入与非阻塞运行日志采集收拢在入口外层，业务处理函数不再重复鉴权。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param jwtTokenPort     RS256 JWT 解析与验签端口
     * @param reactiveReadPort 响应式 R2DBC 只读端口
     * @param mongoLogAdapter  非阻塞 MongoDB 运行日志适配器
     * @param objectMapper     JSON 序列化器
     */
    public ReactiveFullPowerSecurityConfig(
            JwtTokenPort jwtTokenPort,
            FullPowerReactiveReadPort reactiveReadPort,
            MongoOperationalLogAdapter mongoLogAdapter,
            ObjectMapper objectMapper) {
        this.jwtTokenPort = jwtTokenPort;
        this.reactiveReadPort = reactiveReadPort;
        this.mongoLogAdapter = mongoLogAdapter;
        this.objectMapper = objectMapper;
    }

    /**
     * 构建无状态 WebFlux 安全过滤链，放行 JWKS 公钥与 OPTIONS，对高频读路由执行响应式 JWT + R2DBC 准入校验。
     *
     * @param http WebFlux 安全构建器
     * @return 响应式安全过滤链
     */
    @Bean
    public SecurityWebFilterChain reactiveSecurityWebFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(ex -> ex
                        .pathMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .pathMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()
                        .pathMatchers("/actuator/health", "/actuator/prometheus").permitAll()
                        .anyExchange().authenticated())
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint((exchange, ex) ->
                                writeReactiveErrorJson(exchange, 401, "UNAUTHENTICATED", "请携带有效的 Bearer 访问令牌"))
                        .accessDeniedHandler((exchange, ex) ->
                                writeReactiveErrorJson(exchange, 403, "FORBIDDEN", "没有权限调用该接口")))
                .addFilterAt(reactiveJwtAndRouteGateFilter(), SecurityWebFiltersOrder.AUTHENTICATION)
                .build();
    }

    /**
     * 最外层非阻塞运行日志 {@link WebFilter}，生成 {@code traceId} 回写 {@code X-Trace-Id} 响应头，并在流结束后非阻塞落盘 MongoDB。
     *
     * @return 响应式运行日志 WebFilter
     */
    @Bean
    @Order(-10)
    public WebFilter reactiveMongoOperationLoggingFilter() {
        return (exchange, chain) -> {
            String headerTrace = exchange.getRequest().getHeaders().getFirst("X-Trace-Id");
            String traceId = (headerTrace == null || headerTrace.isBlank())
                    ? UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                    : headerTrace.trim();
            exchange.getAttributes().put(EXCHANGE_TRACE_ID_ATTR, traceId);
            exchange.getResponse().getHeaders().set("X-Trace-Id", traceId);

            long startNs = System.nanoTime();
            AtomicReference<Throwable> capturedError = new AtomicReference<>();

            return chain.filter(exchange)
                    .doOnError(capturedError::set)
                    .then(Mono.defer(() -> recordReactiveRequestSpan(exchange, traceId, startNs, null)))
                    .onErrorResume(err -> recordReactiveRequestSpan(exchange, traceId, startNs, err)
                            .then(Mono.error(err)));
        };
    }

    /**
     * 全局响应式异常转换器（{@code @Order(-2)} 优先于 Spring Boot 默认错误处理器），确保 WebFlux 与 MVC 字节级错误码一致。
     *
     * @return 响应式全局异常处理器
     */
    @Bean
    @Order(-2)
    public ErrorWebExceptionHandler reactiveBusinessErrorWebExceptionHandler() {
        return (exchange, ex) -> {
            if (ex instanceof BusinessException bex) {
                return writeReactiveErrorJson(exchange, bex.httpStatus(), bex.errorCode().name(), bex.getMessage());
            }
            return writeReactiveErrorJson(exchange, 500, "INTERNAL_ERROR", "服务器响应式处理异常");
        };
    }

    /**
     * 构造执行 RS256 JWT 验签、R2DBC 撤销与行 HMAC 核验及路由级准入守门的响应式认证过滤器。
     *
     * <p>职责：验证 Bearer 令牌并将 {@link OperatorContext} 写入 {@link ReactiveSecurityContextHolder}。
     *
     * @return 响应式 JWT 与路由准入 WebFilter
     */
    private WebFilter reactiveJwtAndRouteGateFilter() {
        return (exchange, chain) -> {
            HttpMethod methodObj = exchange.getRequest().getMethod();
            String method = methodObj != null ? methodObj.name() : "GET";
            if ("OPTIONS".equalsIgnoreCase(method)) {
                return chain.filter(exchange);
            }
            String path = ServletSecurityConfig.normalizeRequestPath(exchange.getRequest().getURI().getPath());
            if (("GET".equalsIgnoreCase(method) && "/.well-known/jwks.json".equals(path))
                    || path.startsWith("/actuator/")) {
                return chain.filter(exchange);
            }

            String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return writeReactiveErrorJson(exchange, 401, "UNAUTHENTICATED", "请携带有效的 Bearer 访问令牌");
            }
            String rawJwt = authHeader.substring("Bearer ".length()).trim();
            VerifiedJwtClaims claims;
            try {
                claims = jwtTokenPort.parseAndVerify(rawJwt);
            } catch (BusinessException bex) {
                return writeReactiveErrorJson(exchange, bex.httpStatus(), bex.errorCode().name(), bex.getMessage());
            }

            exchange.getAttributes().put(EXCHANGE_ACTOR_ATTR, claims.subject());
            exchange.getAttributes().put(EXCHANGE_AUDIENCE_ATTR, claims.audienceSystemCode());

            return reactiveReadPort.verifyTokenAndBuildOperatorReactive(
                            claims.jti(),
                            claims.subject(),
                            claims.sessionId(),
                            claims.audienceSystemCode(),
                            claims.tokenVersion())
                    .flatMap(operator -> reactiveReadPort.loadFullPowerSessionReactive(
                                    claims.sessionId(), claims.audienceSystemCode())
                            .flatMap(session -> enforceReactiveRouteGate(method, path, session)
                                    .thenReturn(new AuthenticatedReactivePair(operator, session))))
                    .flatMap(pair -> {
                        List<SimpleGrantedAuthority> authorities = pair.session().effectiveApiOperationIds().stream()
                                .map(SimpleGrantedAuthority::new)
                                .toList();
                        UsernamePasswordAuthenticationToken authentication =
                                new UsernamePasswordAuthenticationToken(pair.operator(), rawJwt, authorities);
                        return chain.filter(exchange)
                                .contextWrite(ReactiveSecurityContextHolder.withAuthentication(authentication));
                    })
                    .onErrorResume(BusinessException.class, bex ->
                            writeReactiveErrorJson(exchange, bex.httpStatus(), bex.errorCode().name(), bex.getMessage()));
        };
    }

    /**
     * 绑定已认证响应式操作者上下文与当前满血会话对象的内部元组。
     */
    private record AuthenticatedReactivePair(OperatorContext operator, FullPowerUserSession session) {
    }

    /**
     * 执行响应式高频只读路由准入检查：放行自助只读端点、拦截动态冲突会话并核验组织目录 {@code UL} 权限。
     *
     * @param method  HTTP 请求动词
     * @param path    归一化请求路径
     * @param session 当前满血用户会话对象
     * @return 校验通过时完成，被拒绝时发出业务异常的 {@link Mono}
     */
    private Mono<Void> enforceReactiveRouteGate(String method, String path, FullPowerUserSession session) {
        if (isSelfServiceReadRoute(method, path)) {
            return Mono.empty();
        }
        if (session.conflict()) {
            return Mono.error(new BusinessException(
                    BusinessErrorCode.SESSION_ROLE_CONFLICT,
                    "当前会话激活角色组合触发动态约束冲突，请重新选择激活角色: " + String.join("; ", session.conflictReasons())));
        }
        if (path.startsWith("/auth/departments") || path.startsWith("/auth/users/")) {
            if (!session.effectiveApiOperationIds().contains("UL")
                    && !session.effectiveUiCodes().contains("USER_VIEW")) {
                return Mono.error(new BusinessException(BusinessErrorCode.FORBIDDEN, "缺少组织目录与用户查询（UL）权限"));
            }
            return Mono.empty();
        }
        return Mono.error(new BusinessException(BusinessErrorCode.FORBIDDEN, "未在响应式只读平面开放的路由: " + path));
    }

    /**
     * 判断请求是否命中响应式只读平面的自助认证路由白名单。
     *
     * @param method HTTP 请求方法
     * @param path   归一化请求路径
     * @return 命中自助白名单返回 {@code true}
     */
    private boolean isSelfServiceReadRoute(String method, String path) {
        if (!"GET".equalsIgnoreCase(method)) {
            return false;
        }
        return "/auth/me".equals(path)
                || "/auth/api-permissions".equals(path)
                || pathMatcher.match("/auth/api-permissions/{operationId}", path)
                || pathMatcher.match("/auth/permissions/{permission}", path)
                || "/auth/session/active-roles".equals(path);
    }

    /**
     * 采集单次响应式请求的耗时、HTTP 状态码与错误摘要，并非阻塞写入 MongoDB {@code rbac_operation_logs} 集合。
     *
     * @param exchange 当前 WebFlux 交换上下文
     * @param traceId  全链路追踪号
     * @param startNs  请求开始纳秒时间
     * @param err      捕获到的异常（成功时为 {@code null}）
     * @return 非阻塞日志写入完成信号
     */
    private Mono<Void> recordReactiveRequestSpan(
            ServerWebExchange exchange, String traceId, long startNs, Throwable err) {
        long durationMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
        int status = exchange.getResponse().getStatusCode() != null
                ? exchange.getResponse().getStatusCode().value()
                : 200;
        String errorCode = null;
        String exName = null;
        if (err instanceof BusinessException bex) {
            status = bex.httpStatus();
            errorCode = bex.errorCode().name();
            exName = bex.getClass().getSimpleName();
        } else if (err != null) {
            status = 500;
            errorCode = "INTERNAL_ERROR";
            exName = err.getClass().getSimpleName();
        }
        String outcome = status >= 500 ? "SERVER_ERROR" : (status >= 400 ? "CLIENT_ERROR" : "OK");
        HttpMethod m = exchange.getRequest().getMethod();
        return mongoLogAdapter.recordOperationLogReactive(new OperationLogEntry(
                null,
                traceId,
                "fullpower-reactive",
                "REACTIVE_WEBFLUX",
                (String) exchange.getAttributes().getOrDefault(EXCHANGE_AUDIENCE_ATTR, "rbac-center"),
                m != null ? m.name() : "GET",
                exchange.getRequest().getURI().getPath(),
                (String) exchange.getAttributes().get(EXCHANGE_ACTOR_ATTR),
                "FullPowerReactiveRouterAndHandlers",
                "handleReactiveRead",
                durationMs,
                outcome,
                status,
                errorCode,
                exName,
                Instant.now()));
    }

    /**
     * 非阻塞写出与外部 {@code /auth/*} 错误契约对齐的 {@code {code, message}} JSON 响应。
     *
     * @param exchange 当前 WebFlux 交换上下文
     * @param status   HTTP 状态码
     * @param code     业务错误码字符串
     * @param message  面向调用方的中文错误说明
     * @return 响应流写出完成信号
     */
    private Mono<Void> writeReactiveErrorJson(
            ServerWebExchange exchange, int status, String code, String message) {
        ServerHttpResponse resp = exchange.getResponse();
        if (resp.isCommitted()) {
            return Mono.empty();
        }
        resp.setStatusCode(HttpStatus.valueOf(status));
        resp.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(Map.of("code", code, "message", message));
        } catch (JsonProcessingException ex) {
            bytes = ("{\"code\":\"" + code + "\",\"message\":\"error\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = resp.bufferFactory().wrap(bytes);
        return resp.writeWith(Mono.just(buffer));
    }
}
