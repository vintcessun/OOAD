package com.xmu.rbac3.infrastructure.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionException;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet MVC 平面独立提取的 JWT 验签、令牌撤销检查、作用域会话快照加载与 {@code sys_api_operation} 默认拒绝路由守门过滤器。
 *
 * <p>性能优化与职责边界：
 * <ul>
 *   <li>从 {@code ServletSecurityConfig} 抽离为独立安全基础设施组件，保持配置类专职声明 {@code SecurityFilterChain}；</li>
 *   <li>直接从 {@link CachedSessionAuthzSnapshot#effectiveRoleIds()} 读取已展开的有效角色 ID 集合，消除原每次请求全表加载 {@code sys_role} 的数据库开销；</li>
 *   <li>通过函数式接口接收错误状态码解析器，零耦合 {@code api} 包。</li>
 * </ul>
 */
public final class ServletJwtApiGateFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ServletJwtApiGateFilter.class);

    private final JwtTokenPort jwtTokenPort;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final UserJpaRepository userRepo;
    private final DepartmentJpaRepository departmentRepo;
    private final SystemJpaRepository systemRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final SessionAuthzSnapshotPort sessionAuthzSnapshotPort;
    private final ObjectMapper objectMapper;
    private final ToIntFunction<BusinessErrorCode> errorStatusResolver;
    private final String integrationServiceKey;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * 构造无状态 JWT 认证与路由级功能权限前置守门过滤器。
     *
     * <p>GRASP：控制器/前置守门（Gatekeeper）与低耦合（Low Coupling）。
     *
     * @param jwtTokenPort             RS256 JWT 验签端口
     * @param tokenRevocationRepo      令牌撤销表仓储
     * @param userRepo                 用户主表仓储
     * @param departmentRepo           部门表仓储
     * @param systemRepo               业务系统表仓储
     * @param apiOperationRepo         受控 API 路由登记表仓储
     * @param hmacSupport              用户行 HMAC 验签组件
     * @param sessionAuthzSnapshotPort 作用域会话快照与委派上界解析端口
     * @param objectMapper             JSON 序列化器
     * @param errorStatusResolver      业务错误码到 HTTP 状态码的解析函数
     * @param integrationServiceKey    内网服务间可信鉴权密钥（为空时拒绝所有 {@code /identity/*} 与 {@code /integration/*} 调用）
     */
    public ServletJwtApiGateFilter(
            JwtTokenPort jwtTokenPort,
            TokenRevocationJpaRepository tokenRevocationRepo,
            UserJpaRepository userRepo,
            DepartmentJpaRepository departmentRepo,
            SystemJpaRepository systemRepo,
            ApiOperationJpaRepository apiOperationRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            ObjectMapper objectMapper,
            ToIntFunction<BusinessErrorCode> errorStatusResolver,
            String integrationServiceKey) {
        this.jwtTokenPort = jwtTokenPort;
        this.tokenRevocationRepo = tokenRevocationRepo;
        this.userRepo = userRepo;
        this.departmentRepo = departmentRepo;
        this.systemRepo = systemRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.hmacSupport = hmacSupport;
        this.sessionAuthzSnapshotPort = sessionAuthzSnapshotPort;
        this.objectMapper = objectMapper;
        this.errorStatusResolver = errorStatusResolver;
        this.integrationServiceKey = integrationServiceKey == null ? "" : integrationServiceKey.trim();
    }

    /**
     * 执行单次 HTTP 请求的外层认证、路由级功能权限守门与 {@link OperatorContext} 组装。
     *
     * @param request     HTTP 请求
     * @param response    HTTP 响应
     * @param filterChain 下游过滤器链
     * @throws ServletException Servlet 处理异常
     * @throws IOException      响应写出异常
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String traceId = request.getHeader("X-Trace-Id");
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        MDC.put("traceId", traceId);
        response.setHeader("X-Trace-Id", traceId);
        response.setHeader("X-RBAC3-Plane", "servlet-mvc");

        try {
            if (HttpMethod.OPTIONS.matches(request.getMethod())) {
                filterChain.doFilter(request, response);
                return;
            }
            String normalizedPath = normalizeRequestPath(request.getRequestURI());
            if (("POST".equalsIgnoreCase(request.getMethod()) && "/auth/login".equals(normalizedPath))
                    || normalizedPath.startsWith("/actuator/")) {
                filterChain.doFilter(request, response);
                return;
            }

            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                writeFilterErrorJson(request, response, 401, "UNAUTHENTICATED", "请携带有效的 Bearer 访问令牌");
                return;
            }
            String rawJwt = authHeader.substring("Bearer ".length()).trim();
            VerifiedJwtClaims claims = jwtTokenPort.parseAndVerify(rawJwt);
            if (tokenRevocationRepo.existsByJti(claims.jti())) {
                writeFilterErrorJson(request, response, 401, "TOKEN_REVOKED", "访问令牌已退出撤销");
                return;
            }
            UserEntity userEntity = userRepo.findBySubject(claims.subject())
                    .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "令牌主体不存在"));
            hmacSupport.verifyUserIntegrity(userEntity);
            if (userEntity.getTokenVersion() != claims.tokenVersion()) {
                writeFilterErrorJson(request, response, 401, "TOKEN_REVOKED", "账号状态或口令已变更，旧令牌已失效");
                return;
            }

            if (normalizedPath.startsWith("/api/v1/") && !"rbac-center".equals(claims.audienceSystemCode())) {
                writeFilterErrorJson(request, response, 403, "CROSS_SYSTEM_AUDIENCE_MISMATCH",
                        "外部业务系统令牌不能访问权限中心管理接口");
                return;
            }

            CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                    claims.sessionId(), claims.audienceSystemCode());

            enforceRegisteredRouteAccess(request, request.getMethod(), normalizedPath, claims.audienceSystemCode(), snapshot);

            DepartmentEntity dept = departmentRepo.findById(userEntity.getDepartmentId())
                    .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
            Set<Long> effectiveRoleIds = new LinkedHashSet<>(snapshot.effectiveRoleIds());
            Map<String, Set<Long>> ceilings = "rbac-center".equals(claims.audienceSystemCode())
                    ? sessionAuthzSnapshotPort.computeCeilingUiIdsAcrossSystems(effectiveRoleIds)
                    : Map.of();

            OperatorContext operator = new OperatorContext(
                    snapshot.userId(),
                    snapshot.subject(),
                    snapshot.username(),
                    snapshot.decryptedName(),
                    dept.getId(),
                    dept.getPath(),
                    snapshot.sessionId(),
                    claims.audienceSystemCode(),
                    claims.tokenVersion(),
                    snapshot.sessionVersion(),
                    snapshot.conflict(),
                    new LinkedHashSet<>(snapshot.activeDirectRoleIds()),
                    effectiveRoleIds,
                    snapshot.effectiveRoleCodes(),
                    ceilings);

            List<SimpleGrantedAuthority> authorities = snapshot.effectiveApiOperationIds().stream()
                    .map(SimpleGrantedAuthority::new)
                    .toList();
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(operator, rawJwt, authorities));
            filterChain.doFilter(request, response);
        } catch (BusinessException bex) {
            int status = errorStatusResolver.applyAsInt(bex.errorCode());
            writeFilterErrorJson(request, response, status, bex.errorCode().name(), bex.getMessage());
        } catch (DataAccessException | TransactionException dae) {
            if (dae instanceof ConcurrencyFailureException || dae instanceof DataIntegrityViolationException) {
                throw dae;
            }
            logServletFilterDataResourceFailure(traceId, dae);
            int status = errorStatusResolver.applyAsInt(BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE);
            writeFilterErrorJson(
                    request,
                    response,
                    status,
                    BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE.name(),
                    "授权状态存储暂时不可用，请稍后重试");
        } finally {
            SecurityContextHolder.clearContext();
            MDC.remove("traceId");
        }
    }

    /**
     * 规范化请求 URI（合并连续斜杠并去除非根路径末尾斜杠），阻止通过尾随斜杠绕过路由模板匹配。
     *
     * @param uri 原始请求 URI
     * @return 规范化后的路径字符串
     */
    public static String normalizeRequestPath(String uri) {
        if (uri == null || uri.isBlank()) {
            return "/";
        }
        String clean = uri.trim().replaceAll("/+", "/");
        if (clean.length() > 1 && clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean;
    }

    /**
     * 按管理端 {@code /api/v1/*} 信封契约或外部 {@code /auth/*} 扁平契约写出过滤链错误 JSON 响应。
     *
     * @param request  HTTP 请求
     * @param response HTTP 响应
     * @param status   HTTP 状态码
     * @param code     业务错误码字符串
     * @param message  面向调用方的中文错误说明
     * @throws IOException 响应流写出异常
     */
    public void writeFilterErrorJson(
            HttpServletRequest request,
            HttpServletResponse response,
            int status,
            String code,
            String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        String traceId = MDC.get("traceId");
        String uri = request.getRequestURI();
        if (uri != null && uri.startsWith("/api/v1/")) {
            Map<String, Object> errorObj = new LinkedHashMap<>();
            errorObj.put("code", code);
            errorObj.put("message", message);
            errorObj.put("status", status);
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("error", errorObj);
            envelope.put("traceId", traceId);
            objectMapper.writeValue(response.getWriter(), envelope);
        } else {
            objectMapper.writeValue(response.getWriter(), Map.of("code", code, "message", message));
        }
    }

    /**
     * 按登记路由表与自助白名单校验当前会话是否有权访问目标 HTTP 方法与归一化路径。
     *
     * @param httpMethod         HTTP 请求动词
     * @param normalizedPath     归一化后的请求路径
     * @param audienceSystemCode 令牌受众系统编码
     * @param snapshot           当前会话一致性授权快照
     */
    private void enforceRegisteredRouteAccess(
            HttpServletRequest request,
            String httpMethod,
            String normalizedPath,
            String audienceSystemCode,
            CachedSessionAuthzSnapshot snapshot) {
        if (normalizedPath.startsWith("/identity/") || normalizedPath.startsWith("/integration/")) {
            requireTrustedServiceKey(request);
            return;
        }
        if (isSelfServiceAuthenticatedRoute(httpMethod, normalizedPath)) {
            return;
        }
        if (snapshot.conflict()) {
            throw new BusinessException(
                    BusinessErrorCode.SESSION_ROLE_CONFLICT,
                    "当前会话激活角色组合触发动态约束冲突，请重新选择激活角色: " + String.join("; ", snapshot.conflictReasons()));
        }
        if ("POST".equalsIgnoreCase(httpMethod) && "/auth/audit-logs".equals(normalizedPath)) {
            return;
        }
        if ("GET".equalsIgnoreCase(httpMethod) && "/auth/audit-logs".equals(normalizedPath)) {
            if (!snapshot.effectiveApiOperationIds().contains("AV")
                    && !snapshot.effectiveUiCodes().contains("MONGO_LOG_VIEW")) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "缺少审计日志查看（AV）权限");
            }
            return;
        }
        if (normalizedPath.startsWith("/auth/departments") || normalizedPath.startsWith("/auth/users/")) {
            if (!snapshot.effectiveApiOperationIds().contains("UL")
                    && !snapshot.effectiveApiOperationIds().contains("TEC")
                    && !snapshot.effectiveUiCodes().contains("USER_VIEW")
                    && !snapshot.effectiveUiCodes().contains("DEPT_VIEW")) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "缺少组织目录与用户查询（UL）权限");
            }
            return;
        }
        SystemEntity system = systemRepo.findByCode(audienceSystemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "系统未登记"));
        ApiOperationEntity matched = null;
        for (ApiOperationEntity op : apiOperationRepo.findBySystemIdOrderByIdAsc(system.getId())) {
            if (op.getMethod().equalsIgnoreCase(httpMethod)
                    && pathMatcher.match(op.getPathTemplate(), normalizedPath)) {
                matched = op;
                break;
            }
        }
        if (matched == null || !matched.isEnabled()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "请求路由未登记或已停用，按默认拒绝策略阻断");
        }
        if ("PROTECTED".equals(matched.getAccessPolicy())
                && !snapshot.effectiveApiOperationIds().contains(matched.getOperationId())) {
            throw new BusinessException(
                    BusinessErrorCode.FORBIDDEN,
                    "当前会话缺少调用操作「" + matched.getOperationId() + "」对应的有效菜单/按钮授权");
        }
    }

    /**
     * 判断请求是否命中仅需已认证（即使处于动态角色冲突或空激活集仍允许访问以在线自救）的自助端点白名单。
     *
     * @param method HTTP 请求方法
     * @param path   归一化请求路径
     * @return 命中自助白名单返回 {@code true}
     */
    private boolean isSelfServiceAuthenticatedRoute(String method, String path) {
        if ("POST".equalsIgnoreCase(method) && "/auth/logout".equals(path)) {
            return true;
        }
        if ("PUT".equalsIgnoreCase(method) && "/auth/me/password".equals(path)) {
            return true;
        }
        if ("GET".equalsIgnoreCase(method) && "/auth/me".equals(path)) {
            return true;
        }
        if ("GET".equalsIgnoreCase(method) && "/auth/api-permissions".equals(path)) {
            return true;
        }
        if ("GET".equalsIgnoreCase(method) && pathMatcher.match("/auth/api-permissions/{operationId}", path)) {
            return true;
        }
        if ("GET".equalsIgnoreCase(method) && pathMatcher.match("/auth/permissions/{permission}", path)) {
            return true;
        }
        if ("GET".equalsIgnoreCase(method) && "/api/v1/session/profile".equals(path)) {
            return true;
        }
        return ("GET".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method))
                && "/auth/session/active-roles".equals(path);
    }

    /**
     * 常数时间核验内网服务间请求携带的 {@code X-Audit-Service-Key} 或 {@code X-Internal-Service-Key}，缺失或失配一律 {@code 403} 拒绝。
     */
    private void requireTrustedServiceKey(HttpServletRequest request) {
        if (integrationServiceKey.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "未启用内网服务间可信密钥，拒绝内部解析接口访问");
        }
        String candidate = request.getHeader("X-Audit-Service-Key");
        if (candidate == null || candidate.isBlank()) {
            candidate = request.getHeader("X-Internal-Service-Key");
        }
        if (candidate == null || !java.security.MessageDigest.isEqual(
                integrationServiceKey.getBytes(StandardCharsets.UTF_8),
                candidate.trim().getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "服务间鉴权密钥缺失或无效");
        }
    }

    /**
     * 在认证过滤阶段捕获数据库资源故障时，遍历因果链记录底层驱动异常类名与 {@code SQLSTATE}。
     */
    private static void logServletFilterDataResourceFailure(String traceId, Throwable ex) {
        String driverType = ex.getClass().getName();
        String sqlState = "N/A";
        int vendorCode = 0;
        Throwable cursor = ex;
        while (cursor != null) {
            driverType = cursor.getClass().getName();
            if (cursor instanceof SQLException sqlEx) {
                if (sqlEx.getSQLState() != null && !sqlEx.getSQLState().isBlank()) {
                    sqlState = sqlEx.getSQLState();
                }
                vendorCode = sqlEx.getErrorCode();
                break;
            }
            cursor = cursor.getCause();
        }
        log.error(
                "Authorization state data resource unavailable in ServletJwtApiGateFilter [traceId={}, driverException={}, sqlState={}, vendorCode={}]: {}",
                traceId,
                driverType,
                sqlState,
                vendorCode,
                ex.getMessage(),
                ex);
    }
}
