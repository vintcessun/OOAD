package com.xmu.rbac3.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.api.common.DataResourceExceptionDiagnostics;
import com.xmu.rbac3.api.common.HttpErrorStatusMapper;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.Stage;
import com.xmu.rbac3.infrastructure.mongo.MongoOperationalLogAdapter;
import com.xmu.rbac3.infrastructure.security.ReactiveSessionAuthzResolver;
import com.xmu.rbac3.infrastructure.security.ServletJwtApiGateFilter;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort.OperationLogEntry;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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

    private static final Logger log = LoggerFactory.getLogger(ReactiveFullPowerSecurityConfig.class);

    public static final String EXCHANGE_TRACE_ID_ATTR = "rbac3.traceId";
    public static final String EXCHANGE_ACTOR_ATTR = "rbac3.actorSubject";
    public static final String EXCHANGE_AUDIENCE_ATTR = "rbac3.audienceSystem";

    private final JwtTokenPort jwtTokenPort;
    private final ReactiveSessionAuthzResolver sessionAuthzResolver;
    private final MongoOperationalLogAdapter mongoLogAdapter;
    private final ObjectMapper objectMapper;
    private final ReactiveReadMetrics metrics;
    private final Duration requestTimeout;
    private final Duration operationLogTimeout;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * 装配 RS256 令牌验签端口、响应式会话快照解析器、响应式 MongoDB 日志适配器与 JSON 序列化器。
     *
     * <p>职责：将 WebFlux 认证准入与非阻塞运行日志采集收拢在入口外层，业务处理函数不再重复鉴权。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param jwtTokenPort         RS256 JWT 解析与验签端口
     * @param sessionAuthzResolver 响应式会话授权快照解析器
     * @param mongoLogAdapter      非阻塞 MongoDB 运行日志适配器
     * @param objectMapper         JSON 序列化器
     */
    public ReactiveFullPowerSecurityConfig(
            JwtTokenPort jwtTokenPort,
            ReactiveSessionAuthzResolver sessionAuthzResolver,
            MongoOperationalLogAdapter mongoLogAdapter,
            ObjectMapper objectMapper,
            ReactiveReadMetrics metrics,
            @Value("${app.reactive.request-timeout:10s}") Duration requestTimeout,
            @Value("${app.reactive.operation-log-timeout:5s}") Duration operationLogTimeout) {
        this.jwtTokenPort = jwtTokenPort;
        this.sessionAuthzResolver = sessionAuthzResolver;
        this.mongoLogAdapter = mongoLogAdapter;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        if (requestTimeout.isNegative() || requestTimeout.isZero()
                || operationLogTimeout.isNegative() || operationLogTimeout.isZero()) {
            throw new IllegalArgumentException("Reactive request and operation-log timeouts must be positive");
        }
        this.requestTimeout = requestTimeout;
        this.operationLogTimeout = operationLogTimeout;
    }

    /**
     * 构建无状态 WebFlux 安全过滤链，放行 OPTIONS 与健康检查，对全部高频读路由执行响应式 JWT + R2DBC 准入校验。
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

    /** 在鉴权和 MongoDB 日志之前拒绝溢出，请求失败格式与现有协议一致。 */
    @Bean
    @Order(-300)
    @ConditionalOnProperty(name = "app.reactive.admission.enabled", havingValue = "true")
    public WebFilter reactiveAdmissionFilter(
            @Value("${app.reactive.admission.max-inflight:30}") int limit, MeterRegistry meters) {
        return new ReactiveAdmissionFilter(limit, meters, exchange -> {
            exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, "1");
            exchange.getResponse().getHeaders().set("X-RBAC3-Plane", "fullpower-reactive");
            return writeReactiveErrorJson(exchange, 503, "OVERLOADED", "服务繁忙，请稍后重试");
        });
    }

    /**
     * 最外层非阻塞运行日志 {@link WebFilter}，生成 {@code traceId} 回写 {@code X-Trace-Id} 响应头，并在流结束后非阻塞落盘 MongoDB。
     *
     * @return 响应式运行日志 WebFilter
     */
    @Bean
    @Order(-200)
    public WebFilter reactiveMongoOperationLoggingFilter() {
        return (exchange, chain) -> metrics.observe(Stage.REQUEST, Mono.defer(() -> {
            String headerTrace = exchange.getRequest().getHeaders().getFirst("X-Trace-Id");
            String traceId = (headerTrace == null || headerTrace.isBlank())
                    ? UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                    : headerTrace.trim();
            exchange.getAttributes().put(EXCHANGE_TRACE_ID_ATTR, traceId);
            exchange.getResponse().getHeaders().set("X-Trace-Id", traceId);
            exchange.getResponse().getHeaders().set("X-RBAC3-Plane", "fullpower-reactive");

            long startNs = System.nanoTime();
            Mono<Void> response = Mono.defer(() -> chain.filter(exchange))
                    .timeout(requestTimeout, Mono.defer(() -> Mono.error(new RequestDeadlineExceeded())));
            return metrics.observe(Stage.RESPONSE, response).materialize().flatMap(signal -> {
                Throwable error = signal.getThrowable();
                Mono<Void> operationLog = recordReactiveRequestSpan(exchange, traceId, startNs, error);
                if (error instanceof RequestDeadlineExceeded && !exchange.getResponse().isCommitted()) {
                    return writeReactiveErrorJson(exchange, 503, BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE.name(),
                            DataResourceExceptionDiagnostics.CLIENT_UNAVAILABLE_MESSAGE)
                            .timeout(requestTimeout)
                            .onErrorResume(writeError -> operationLog.then(Mono.error(writeError)))
                            .then(operationLog);
                }
                return error == null ? operationLog : operationLog.then(Mono.error(error));
            });
        }));
    }

    /** 区分整个响应处理时限与数据驱动的连接获取超时。 */
    private static final class RequestDeadlineExceeded extends RuntimeException {
    }

    /**
     * 全局响应式异常转换器（{@code @Order(-2)} 优先于 Spring Boot 默认错误处理器），通过 {@link HttpErrorStatusMapper} 映射状态码。
     *
     * @return 响应式全局异常处理器
     */
    @Bean
    @Order(-2)
    public ErrorWebExceptionHandler reactiveBusinessErrorWebExceptionHandler() {
        return (exchange, ex) -> {
            if (exchange.getResponse().isCommitted()) {
                return Mono.error(ex);
            }
            if (ex instanceof RequestDeadlineExceeded) {
                return writeReactiveErrorJson(exchange, 503, BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE.name(),
                        DataResourceExceptionDiagnostics.CLIENT_UNAVAILABLE_MESSAGE);
            }
            if (ex instanceof BusinessException bex) {
                int status = HttpErrorStatusMapper.toHttpStatusCode(bex.errorCode());
                return writeReactiveErrorJson(exchange, status, bex.errorCode().name(), bex.getMessage());
            }
            if (ex instanceof org.springframework.web.server.ServerWebInputException) {
                return writeReactiveErrorJson(exchange, 400, BusinessErrorCode.INVALID_ARGUMENT.name(), "请求体 JSON 格式或参数不合法");
            }
            if (DataResourceExceptionDiagnostics.isDataResourceFailure(ex)) {
                Object attrTrace = exchange.getAttributes().get(EXCHANGE_TRACE_ID_ATTR);
                String traceId = attrTrace != null ? attrTrace.toString() : "";
                BusinessErrorCode code = DataResourceExceptionDiagnostics.logAndResolveErrorCode(
                        log, "fullpower-reactive", traceId, ex);
                int status = HttpErrorStatusMapper.toHttpStatusCode(code);
                return writeReactiveErrorJson(
                        exchange, status, code.name(), DataResourceExceptionDiagnostics.CLIENT_UNAVAILABLE_MESSAGE);
            }
            log.error("Unhandled reactive request exception [traceId={}]: {}",
                    exchange.getAttributes().get(EXCHANGE_TRACE_ID_ATTR), ex.getMessage(), ex);
            return writeReactiveErrorJson(exchange, 500, "INTERNAL_ERROR", "服务器响应式处理异常");
        };
    }

    /**
     * 构造执行 RS256 JWT 验签、响应式会话快照加载及路由级准入守门的响应式认证过滤器。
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
            String path = ServletJwtApiGateFilter.normalizeRequestPath(exchange.getRequest().getURI().getPath());
            if (path.startsWith("/actuator/")) {
                return chain.filter(exchange);
            }

            String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return writeReactiveErrorJson(exchange, 401, "UNAUTHENTICATED", "请携带有效的 Bearer 访问令牌");
            }
            String rawJwt = authHeader.substring("Bearer ".length()).trim();
            VerifiedJwtClaims claims;
            try {
                claims = metrics.measure(Stage.JWT, () -> jwtTokenPort.parseAndVerify(rawJwt));
            } catch (BusinessException bex) {
                int status = HttpErrorStatusMapper.toHttpStatusCode(bex.errorCode());
                return writeReactiveErrorJson(exchange, status, bex.errorCode().name(), bex.getMessage());
            }

            exchange.getAttributes().put(EXCHANGE_ACTOR_ATTR, claims.subject());
            exchange.getAttributes().put(EXCHANGE_AUDIENCE_ATTR, claims.audienceSystemCode());

            return sessionAuthzResolver.authenticateReactive(
                            claims.jti(),
                            claims.subject(),
                            claims.sessionId(),
                            claims.audienceSystemCode(),
                            claims.tokenVersion())
                    .flatMap(ctx -> enforceReactiveRouteGate(method, path, ctx.session())
                            .thenReturn(ctx))
                    .flatMap(ctx -> {
                        List<SimpleGrantedAuthority> authorities = ctx.session().effectiveApiOperationIds().stream()
                                .map(SimpleGrantedAuthority::new)
                                .toList();
                        UsernamePasswordAuthenticationToken authentication =
                                new UsernamePasswordAuthenticationToken(ctx.operator(), rawJwt, authorities);
                        authentication.setDetails(ctx.session());
                        return chain.filter(exchange)
                                .contextWrite(ReactiveSecurityContextHolder.withAuthentication(authentication));
                    })
                    .onErrorResume(BusinessException.class, bex -> {
                        int status = HttpErrorStatusMapper.toHttpStatusCode(bex.errorCode());
                        return writeReactiveErrorJson(exchange, status, bex.errorCode().name(), bex.getMessage());
                    })
                    .onErrorResume(DataResourceExceptionDiagnostics::isDataResourceFailure, err -> {
                        Object attrTrace = exchange.getAttributes().get(EXCHANGE_TRACE_ID_ATTR);
                        String traceId = attrTrace != null ? attrTrace.toString() : "";
                        BusinessErrorCode code = DataResourceExceptionDiagnostics.logAndResolveErrorCode(
                                log, "fullpower-reactive", traceId, err);
                        int status = HttpErrorStatusMapper.toHttpStatusCode(code);
                        return writeReactiveErrorJson(
                                exchange, status, code.name(), DataResourceExceptionDiagnostics.CLIENT_UNAVAILABLE_MESSAGE);
                    });
        };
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
        if (path.startsWith("/api/v1/") && !"rbac-center".equals(session.systemCode())) {
            return Mono.error(new BusinessException(
                    BusinessErrorCode.CROSS_SYSTEM_AUDIENCE_MISMATCH, "外部业务系统令牌不能访问权限中心管理接口"));
        }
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
                    && !session.effectiveUiCodes().contains("USER_VIEW")
                    && !session.effectiveUiCodes().contains("DEPT_VIEW")) {
                return Mono.error(new BusinessException(BusinessErrorCode.FORBIDDEN, "缺少组织目录与用户查询（UL）权限"));
            }
            return Mono.empty();
        }
        if ("POST".equalsIgnoreCase(method) && "/api/v1/authorization/evaluations".equals(path)) {
            if (!session.effectiveApiOperationIds().contains("evaluateAuthorization")) {
                return Mono.error(new BusinessException(
                        BusinessErrorCode.FORBIDDEN, "当前会话缺少调用操作「evaluateAuthorization」对应的有效菜单/按钮授权"));
            }
            return Mono.empty();
        }
        return Mono.error(new BusinessException(BusinessErrorCode.FORBIDDEN, "未在响应式只读平面开放的路由: " + path));
    }

    /**
     * 判断请求是否命中响应式只读平面的自助认证路由白名单。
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
            status = HttpErrorStatusMapper.toHttpStatusCode(bex.errorCode());
            errorCode = bex.errorCode().name();
            exName = bex.getClass().getSimpleName();
        } else if (err instanceof RequestDeadlineExceeded) {
            if (!exchange.getResponse().isCommitted()) {
                status = 503;
            }
            errorCode = BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE.name();
            exName = err.getClass().getSimpleName();
        } else if (DataResourceExceptionDiagnostics.isDataResourceFailure(err)) {
            status = HttpErrorStatusMapper.toHttpStatusCode(BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE);
            errorCode = BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE.name();
            exName = DataResourceExceptionDiagnostics.inspectDriverFailure(err).driverSimpleName();
        } else if (err != null) {
            status = 500;
            errorCode = "INTERNAL_ERROR";
            exName = err.getClass().getSimpleName();
        }
        String outcome = status >= 500 || err instanceof RequestDeadlineExceeded
                ? "SERVER_ERROR" : (status >= 400 ? "CLIENT_ERROR" : "OK");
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
                "FullPowerReactiveQueryHandler",
                "handleReactiveRead",
                durationMs,
                outcome,
                status,
                errorCode,
                exName,
                Instant.now()), operationLogTimeout, metrics);
    }

    /**
     * 按请求路径分层写出错误 JSON：管理端 {@code /api/v1/*} 返回 {@code {error: {code, message, status}, traceId}} 信封，
     * 外部 {@code /auth/*} 返回扁平 {@code {code, message}}，与 Servlet MVC 平面保持字节级一致。
     */
    private Mono<Void> writeReactiveErrorJson(
            ServerWebExchange exchange, int status, String code, String message) {
        ServerHttpResponse resp = exchange.getResponse();
        if (resp.isCommitted()) {
            return Mono.empty();
        }
        resp.setStatusCode(HttpStatus.valueOf(status));
        resp.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String rawPath = exchange.getRequest().getURI().getPath();
        Object attrTrace = exchange.getAttributes().get(EXCHANGE_TRACE_ID_ATTR);
        String traceId = attrTrace != null ? attrTrace.toString() : "";
        if (traceId.isBlank()) {
            String headerTrace = resp.getHeaders().getFirst("X-Trace-Id");
            traceId = (headerTrace == null || headerTrace.isBlank())
                    ? UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                    : headerTrace;
            exchange.getAttributes().put(EXCHANGE_TRACE_ID_ATTR, traceId);
            resp.getHeaders().set("X-Trace-Id", traceId);
        }
        Map<String, Object> payload;
        if (rawPath != null && rawPath.startsWith("/api/v1/")) {
            Map<String, Object> errObj = new LinkedHashMap<>();
            errObj.put("code", code);
            errObj.put("message", message);
            errObj.put("status", status);
            payload = new LinkedHashMap<>();
            payload.put("error", errObj);
            payload.put("traceId", traceId);
        } else {
            payload = Map.of("code", code, "message", message);
        }
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(payload);
        } catch (JsonProcessingException ex) {
            bytes = ("{\"code\":\"" + code + "\",\"message\":\"error\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = resp.bufferFactory().wrap(bytes);
        return resp.writeWith(Mono.just(buffer));
    }
}
