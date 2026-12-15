package com.xmu.rbac3.infrastructure.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.infrastructure.security.ServletJwtApiGateFilter;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 课程项目管理系统（{@code course-project-management}）同源网关反向代理与入口粗粒度操作鉴权过滤器。
 *
 * <p>当部署配置了 {@code app.course.upstream}（对应环境变量 {@code COURSE_UPSTREAM}）时激活：
 * 拦截前端发往 {@code /api/*}（排除权限中心内部 {@code /api/v1/*} 管理路由）的课程业务请求，
 * 对照固定版本路由清单（{@code course-integration-routes.tsv}）解析 {@code operationId}，
 * 完成 RS256 JWT 验签、令牌撤销校验与当前会话有效 API 权限核验后转发至课程后端，并剥离任何客户端伪造的服务密钥头。
 */
public final class CourseIntegrationProxyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(CourseIntegrationProxyFilter.class);
    private static final String COURSE_SYSTEM = "course-project-management";
    private static final int MAX_BODY_BYTES = 10 * 1024 * 1024;
    private static final Set<String> SAFE_UPSTREAM_RESPONSE_HEADERS = Set.of(
            "content-type", "content-disposition", "x-request-id", "x-audit-state", "etag", "location");

    /** 单条课程路由模板规则。 */
    private record PinnedCourseRoute(String method, String[] segments, String operationId) {
    }

    private final String upstreamBaseUrl;
    private final JwtTokenPort jwtTokenPort;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final UserJpaRepository userRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final SessionAuthzSnapshotPort sessionAuthzSnapshotPort;
    private final ObjectMapper objectMapper;
    private final ToIntFunction<BusinessErrorCode> errorStatusResolver;
    private final HttpClient httpClient;
    private final List<PinnedCourseRoute> pinnedRoutes;

    /**
     * 构造课程业务路由反向代理与前置操作权限守门过滤器。
     *
     * <p>职责：加载固定课程路由映射表并初始化有限超时的 JDK {@link HttpClient}。
     * <p>GRASP：间接（Indirection）与保护变化（Protected Variations）。将下游课程系统的同源网关转发与权限中心内部管理业务解耦。
     *
     * @param upstreamBaseUrl          下游课程后端基础地址（为空或空白时过滤器自动旁路放行）
     * @param jwtTokenPort             RS256 JWT 验签端口
     * @param tokenRevocationRepo      令牌撤销仓储
     * @param userRepo                 用户主表仓储
     * @param hmacSupport              用户行 HMAC 验签辅助组件
     * @param sessionAuthzSnapshotPort 作用域会话权限快照端口
     * @param objectMapper             JSON 序列化器
     * @param errorStatusResolver      业务错误码到 HTTP 状态码映射函数
     */
    public CourseIntegrationProxyFilter(
            String upstreamBaseUrl,
            JwtTokenPort jwtTokenPort,
            TokenRevocationJpaRepository tokenRevocationRepo,
            UserJpaRepository userRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            ObjectMapper objectMapper,
            ToIntFunction<BusinessErrorCode> errorStatusResolver) {
        this.upstreamBaseUrl = upstreamBaseUrl == null ? "" : upstreamBaseUrl.trim().replaceAll("/+$", "");
        this.jwtTokenPort = jwtTokenPort;
        this.tokenRevocationRepo = tokenRevocationRepo;
        this.userRepo = userRepo;
        this.hmacSupport = hmacSupport;
        this.sessionAuthzSnapshotPort = sessionAuthzSnapshotPort;
        this.objectMapper = objectMapper;
        this.errorStatusResolver = errorStatusResolver;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.pinnedRoutes = loadPinnedRoutes();
    }

    /**
     * 拦截 {@code /api/*}（不含 {@code /api/v1} 及 {@code /api/v1/*}）课程业务请求，执行中心权限核验并安全转发至课程后端。
     *
     * @param request     HTTP 请求
     * @param response    HTTP 响应
     * @param filterChain 下游过滤器链
     * @throws ServletException Servlet 异常
     * @throws IOException      I/O 异常
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        if (upstreamBaseUrl.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }
        String contextPath = request.getContextPath() == null ? "" : request.getContextPath();
        String rawPath = request.getRequestURI().substring(contextPath.length());
        if (!rawPath.startsWith("/api/") || "/api/v1".equals(rawPath) || rawPath.startsWith("/api/v1/")) {
            filterChain.doFilter(request, response);
            return;
        }

        String traceId = request.getHeader("X-Trace-Id");
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        response.setHeader("X-Trace-Id", traceId);
        response.setHeader("X-Content-Type-Options", "nosniff");

        String coursePath = ServletJwtApiGateFilter.normalizeRequestPath(rawPath.substring("/api".length()));
        String operationId = resolveCourseOperation(request.getMethod(), coursePath);
        if (operationId == null || "courseLogin".equals(operationId)) {
            writeCourseProxyError(response, 404, "COURSE_OPERATION_NOT_FOUND", "未登记的课程业务路由");
            return;
        }

        Enumeration<String> authHeaders = request.getHeaders(HttpHeaders.AUTHORIZATION);
        String bearer = authHeaders.hasMoreElements() ? authHeaders.nextElement() : "";
        if (!bearer.startsWith("Bearer ") || bearer.length() <= 7 || authHeaders.hasMoreElements()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            writeCourseProxyError(response, 401, "TOKEN_REQUIRED", "请携带单一有效的 Bearer 访问令牌");
            return;
        }

        try {
            authorizeCourseOperation(bearer.substring("Bearer ".length()).trim(), operationId);
        } catch (BusinessException bex) {
            int status = errorStatusResolver.applyAsInt(bex.errorCode());
            if (status == 401) {
                response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            }
            writeCourseProxyError(response, status, bex.errorCode().name(), bex.getMessage());
            return;
        }

        byte[] body;
        try {
            body = readBoundedBody(request.getInputStream());
        } catch (IllegalArgumentException tooLarge) {
            writeCourseProxyError(response, 413, "PAYLOAD_TOO_LARGE", "课程请求体超出 10MB 限制");
            return;
        } catch (IOException unreadable) {
            writeCourseProxyError(response, 400, "COURSE_REQUEST_UNREADABLE", "课程请求体读取失败");
            return;
        }

        try {
            String query = request.getQueryString();
            URI targetUri = URI.create(upstreamBaseUrl + coursePath + (query == null || query.isEmpty() ? "" : "?" + query));
            HttpRequest.Builder builder = HttpRequest.newBuilder(targetUri)
                    .timeout(Duration.ofSeconds(30))
                    .header(HttpHeaders.AUTHORIZATION, bearer)
                    .header("X-Trace-Id", traceId);
            copySafeHeaderIfPresent(request, builder, HttpHeaders.CONTENT_TYPE);
            copySafeHeaderIfPresent(request, builder, HttpHeaders.ACCEPT);
            copySafeHeaderIfPresent(request, builder, "X-Request-ID");
            builder.method(request.getMethod(), body.length == 0
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body));

            HttpResponse<byte[]> upstreamResp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            response.setStatus(upstreamResp.statusCode());
            upstreamResp.headers().map().forEach((name, values) -> {
                if (SAFE_UPSTREAM_RESPONSE_HEADERS.contains(name.toLowerCase())) {
                    for (String val : values) {
                        response.addHeader(name, val);
                    }
                }
            });
            if (!response.containsHeader(HttpHeaders.CACHE_CONTROL)) {
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            }
            if (upstreamResp.body() != null && upstreamResp.body().length > 0) {
                response.getOutputStream().write(upstreamResp.body());
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            writeCourseProxyError(response, 503, "COURSE_PROXY_UNAVAILABLE", "课程后端转发被中断");
        } catch (Exception ex) {
            log.warn("Forwarding course request {} {} failed: {}", request.getMethod(), coursePath, ex.getMessage());
            writeCourseProxyError(response, 503, "COURSE_PROXY_UNAVAILABLE", "课程后端服务暂不可达");
        }
    }

    /**
     * 校验课程受众 JWT、撤销列表、用户行 HMAC 与当前会话对目标课程 {@code operationId} 的调用资格。
     */
    private void authorizeCourseOperation(String rawJwt, String operationId) {
        VerifiedJwtClaims claims = jwtTokenPort.parseAndVerify(rawJwt);
        if (!COURSE_SYSTEM.equals(claims.audienceSystemCode())) {
            throw new BusinessException(BusinessErrorCode.CROSS_SYSTEM_AUDIENCE_MISMATCH, "令牌受众必须为课程项目管理系统");
        }
        if (tokenRevocationRepo.existsByJti(claims.jti())) {
            throw new BusinessException(BusinessErrorCode.TOKEN_REVOKED, "访问令牌已退出撤销");
        }
        UserEntity user = userRepo.findBySubject(claims.subject())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "令牌主体不存在"));
        hmacSupport.verifyUserIntegrity(user);
        if (user.getTokenVersion() != claims.tokenVersion()) {
            throw new BusinessException(BusinessErrorCode.TOKEN_REVOKED, "用户状态已变更，旧令牌已失效");
        }
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                claims.sessionId(), COURSE_SYSTEM);
        if (snapshot.conflict()) {
            throw new BusinessException(BusinessErrorCode.SESSION_ROLE_CONFLICT,
                    "当前会话存在动态角色冲突: " + String.join("; ", snapshot.conflictReasons()));
        }
        if (!snapshot.effectiveApiOperationIds().contains(operationId)) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "当前会话无权调用课程操作: " + operationId);
        }
    }

    /**
     * 按 HTTP 方法与路径段匹配固定课程路由清单中的 {@code operationId}（字面量段优先于占位段 {@code {}}）。
     */
    String resolveCourseOperation(String method, String normalizedCoursePath) {
        String[] actual = splitSegments(normalizedCoursePath);
        PinnedCourseRoute best = null;
        int bestLiteralScore = -1;
        for (PinnedCourseRoute candidate : pinnedRoutes) {
            if (!candidate.method().equalsIgnoreCase(method) || candidate.segments().length != actual.length) {
                continue;
            }
            int score = 0;
            boolean matched = true;
            for (int i = 0; i < actual.length; i++) {
                String pat = candidate.segments()[i];
                if ("{}".equals(pat)) {
                    if (actual[i].isEmpty()) {
                        matched = false;
                        break;
                    }
                } else if (pat.equals(actual[i])) {
                    score += (1 << (actual.length - i));
                } else {
                    matched = false;
                    break;
                }
            }
            if (matched && score > bestLiteralScore) {
                bestLiteralScore = score;
                best = candidate;
            }
        }
        return best == null ? null : best.operationId();
    }

    /** 从类路径 {@code /course-integration-routes.tsv} 加载全部 80 条固定课程路由映射。 */
    private static List<PinnedCourseRoute> loadPinnedRoutes() {
        try (InputStream in = CourseIntegrationProxyFilter.class.getResourceAsStream("/course-integration-routes.tsv")) {
            if (in == null) {
                throw new IllegalStateException("Missing /course-integration-routes.tsv on classpath");
            }
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            List<PinnedCourseRoute> list = new ArrayList<>();
            for (String line : content.split("\n")) {
                String trimmed = line.strip();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String[] parts = trimmed.split("\t");
                String[] methodAndPath = parts[0].split(" ", 2);
                list.add(new PinnedCourseRoute(methodAndPath[0], splitSegments(methodAndPath[1]), parts[1]));
            }
            return List.copyOf(list);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load /course-integration-routes.tsv", ex);
        }
    }

    /** 将归一化路径拆分为非空路径段数组。 */
    private static String[] splitSegments(String path) {
        String trimmed = path.startsWith("/") ? path.substring(1) : path;
        return trimmed.isEmpty() ? new String[0] : trimmed.split("/");
    }

    /** 有界读取请求体字节流，超过 10MB 立即中断拒绝防内存耗尽。 */
    private static byte[] readBoundedBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > MAX_BODY_BYTES) {
                throw new IllegalArgumentException("Body exceeds max bytes");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** 复制非空安全请求头至转发请求构建器。 */
    private static void copySafeHeaderIfPresent(HttpServletRequest req, HttpRequest.Builder builder, String name) {
        String val = req.getHeader(name);
        if (val != null && !val.isBlank()) {
            builder.header(name, val);
        }
    }

    /** 按课程系统扁平错误契约写出 JSON 错误响应。 */
    private void writeCourseProxyError(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        objectMapper.writeValue(response.getOutputStream(), Map.of("code", code, "message", message));
    }
}
