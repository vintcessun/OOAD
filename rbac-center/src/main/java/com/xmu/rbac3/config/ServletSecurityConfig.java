package com.xmu.rbac3.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet MVC 平面 Spring Security 外层入口认证与 {@code sys_ui_api_mapping} 路由准入守门配置。
 *
 * <p>严格遵循审查红线 2（「门锁装在门外，不装在屋里」）：
 * <ol>
 *   <li>外层过滤链一次性完成 RS256 JWT 验签、{@code sys_token_revocation} 撤销核验、{@code tokenVersion} 与会话核验；</li>
 *   <li>归一化匹配服务端登记的 {@code (systemCode, method, pathTemplate)}，对 {@code PROTECTED} 接口校验是否命中至少一个当前会话有效 UI 节点映射（并拦截 {@code SESSION_ROLE_CONFLICT} 返回 403）；</li>
 *   <li>对 {@code AUTHENTICATED} 自助恢复白名单（{@code /auth/me}、{@code /auth/session/active-roles}、{@code /auth/logout}、{@code /auth/api-permissions*}、{@code /auth/permissions/*}）放行冲突或空激活集会话；</li>
 *   <li>业务 Service / 领域层不再重复校验当前 API 功能权限，仅校验部门子树范围与当前会话授权委派上界。</li>
 * </ol>
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ServletSecurityConfig {

    private final JwtTokenPort jwtTokenPort;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final UserJpaRepository userRepo;
    private final DepartmentJpaRepository departmentRepo;
    private final RoleJpaRepository roleRepo;
    private final SystemJpaRepository systemRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final ObjectMapper objectMapper;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * 装配 Servlet 入口安全过滤链所需的最小仓储与快照/验签组件（不再依赖宽泛的共享仓储集合）。
     *
     * <p>职责：收拢请求准入、令牌撤销检查、会话快照构建与路由登记匹配所需的窄依赖。
     * <p>GRASP：保护变化（Protected Variations）与低耦合（Low Coupling）。只注入入口认证和路由守门实际使用的组件，避免依赖无关写表仓储。
     *
     * @param jwtTokenPort        RS256 JWT 解析与验签端口
     * @param tokenRevocationRepo 令牌撤销名单仓储
     * @param userRepo            用户主表仓储
     * @param departmentRepo      部门表仓储
     * @param roleRepo            角色表仓储
     * @param systemRepo          业务系统表仓储
     * @param apiOperationRepo    受控 API 路由登记表仓储
     * @param hmacSupport         用户行 HMAC-SHA256 验签组件
     * @param snapshotLoader      作用域会话快照与委派上界加载器
     * @param objectMapper        错误响应 JSON 序列化器
     */
    public ServletSecurityConfig(
            JwtTokenPort jwtTokenPort,
            @Lazy TokenRevocationJpaRepository tokenRevocationRepo,
            @Lazy UserJpaRepository userRepo,
            @Lazy DepartmentJpaRepository departmentRepo,
            @Lazy RoleJpaRepository roleRepo,
            @Lazy SystemJpaRepository systemRepo,
            @Lazy ApiOperationJpaRepository apiOperationRepo,
            @Lazy HmacIntegrityPersistenceSupport hmacSupport,
            @Lazy RbacSnapshotPersistenceLoader snapshotLoader,
            ObjectMapper objectMapper) {
        this.jwtTokenPort = jwtTokenPort;
        this.tokenRevocationRepo = tokenRevocationRepo;
        this.userRepo = userRepo;
        this.departmentRepo = departmentRepo;
        this.roleRepo = roleRepo;
        this.systemRepo = systemRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
        this.objectMapper = objectMapper;
    }

    /**
     * 向业务层与领域层提供不耦合 {@link SecurityContextHolder} 的当前操作者读取端口实现。
     *
     * <p>职责：从当前 Servlet 请求线程的 Spring Security 上下文提取已验签的 {@link OperatorContext}。
     * <p>GRASP：间接（Indirection）与保护变化（Protected Variations）。隔离 Spring Security 静态上下文 API，使业务层可纯单测、可跨运行时替换。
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
     * <p>职责：开放登录、JWKS 与健康检查公开端点，对全部其余请求挂载 {@link JwtAndApiRegistryGateFilter} 执行令牌与功能权限核验。
     * <p>GRASP：控制器/前置守门（Controller / Gatekeeper）。在进入任何业务 Controller 前统一完成认证与功能权限拦截。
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
                                writeErrorJson(req, resp, 401, "UNAUTHENTICATED", "请先登录权限中心"))
                        .accessDeniedHandler((req, resp, ex) ->
                                writeErrorJson(req, resp, 403, "FORBIDDEN", "没有权限调用该接口")))
                .addFilterBefore(new JwtAndApiRegistryGateFilter(), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /**
     * 单次请求内执行追踪号注入、JWT 验签、撤销核验、作用域会话快照加载与登记路由功能鉴权的前置过滤器。
     */
    private final class JwtAndApiRegistryGateFilter extends OncePerRequestFilter {

        /**
         * 执行单次 HTTP 请求的外层认证、路由级功能权限守门与 {@link OperatorContext} 组装。
         *
         * <p>职责：绑定 {@code traceId}，校验 Bearer JWT 与 {@code tokenVersion}，强制核对管理接口受众，
         * 检查路由登记表访问策略并将操作者上下文写入 {@link SecurityContextHolder}。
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

            try {
                if (HttpMethod.OPTIONS.matches(request.getMethod())) {
                    filterChain.doFilter(request, response);
                    return;
                }
                String normalizedPath = normalizeRequestPath(request.getRequestURI());
                if (("POST".equalsIgnoreCase(request.getMethod()) && "/auth/login".equals(normalizedPath))
                        || ("GET".equalsIgnoreCase(request.getMethod()) && "/.well-known/jwks.json".equals(normalizedPath))
                        || normalizedPath.startsWith("/actuator/")) {
                    filterChain.doFilter(request, response);
                    return;
                }

                String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
                if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                    writeErrorJson(request, response, 401, "UNAUTHENTICATED", "请携带有效的 Bearer 访问令牌");
                    return;
                }
                String rawJwt = authHeader.substring("Bearer ".length()).trim();
                VerifiedJwtClaims claims = jwtTokenPort.parseAndVerify(rawJwt);
                if (tokenRevocationRepo.existsByJti(claims.jti())) {
                    writeErrorJson(request, response, 401, "TOKEN_REVOKED", "访问令牌已退出撤销");
                    return;
                }
                UserEntity userEntity = userRepo.findBySubject(claims.subject())
                        .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "令牌主体不存在"));
                hmacSupport.verifyUserIntegrity(userEntity);
                if (userEntity.getTokenVersion() != claims.tokenVersion()) {
                    writeErrorJson(request, response, 401, "TOKEN_REVOKED", "账号状态或口令已变更，旧令牌已失效");
                    return;
                }

                if (normalizedPath.startsWith("/api/v1/") && !"rbac-center".equals(claims.audienceSystemCode())) {
                    writeErrorJson(request, response, 403, "CROSS_SYSTEM_AUDIENCE_MISMATCH",
                            "外部业务系统令牌不能访问权限中心管理接口");
                    return;
                }

                CachedSessionAuthzSnapshot snapshot = snapshotLoader.loadOrComputeSessionSnapshot(
                        claims.sessionId(), claims.audienceSystemCode());

                enforceRegisteredRouteAccess(request.getMethod(), normalizedPath, claims.audienceSystemCode(), snapshot);

                DepartmentEntity dept = departmentRepo.findById(userEntity.getDepartmentId())
                        .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
                Map<String, RoleEntity> rolesByCode = roleRepo.findAllByOrderByIdAsc().stream()
                        .collect(Collectors.toMap(RoleEntity::getCode, r -> r));
                Set<Long> effectiveRoleIds = snapshot.effectiveRoleCodes().stream()
                        .map(rolesByCode::get)
                        .filter(Objects::nonNull)
                        .map(RoleEntity::getId)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                Map<String, Set<Long>> ceilings = "rbac-center".equals(claims.audienceSystemCode())
                        ? snapshotLoader.computeCeilingUiIdsAcrossSystems(effectiveRoleIds)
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
                writeErrorJson(request, response, bex.httpStatus(), bex.errorCode().name(), bex.getMessage());
            } finally {
                SecurityContextHolder.clearContext();
                MDC.remove("traceId");
            }
        }
    }

    /**
     * 按登记路由表与自助白名单校验当前会话是否有权访问目标 HTTP 方法与归一化路径。
     *
     * <p>职责：放行自助恢复端点；对处于动态约束冲突的会话阻断受保护业务请求（{@code 403 SESSION_ROLE_CONFLICT}）；
     * 对管理接口按 {@code sys_api_operation} 执行默认拒绝（Default-Deny）的功能权限检查。
     * <p>GRASP：信息专家（Information Expert）。结合路由登记表与当前会话有效推导 API 集合一次性裁决入口功能准入。
     *
     * @param httpMethod         HTTP 请求动词
     * @param normalizedPath     归一化后的请求路径
     * @param audienceSystemCode 令牌受众系统编码
     * @param snapshot           当前会话一致性授权快照
     */
    private void enforceRegisteredRouteAccess(
            String httpMethod,
            String normalizedPath,
            String audienceSystemCode,
            CachedSessionAuthzSnapshot snapshot) {
        if (isSelfServiceAuthenticatedRoute(httpMethod, normalizedPath)) {
            return;
        }
        if (snapshot.conflict()) {
            throw new BusinessException(
                    BusinessErrorCode.SESSION_ROLE_CONFLICT,
                    "当前会话激活角色组合触发动态约束冲突，请重新选择激活角色: " + String.join("; ", snapshot.conflictReasons()));
        }
        if (normalizedPath.startsWith("/auth/departments") || normalizedPath.startsWith("/auth/users/")) {
            if (!snapshot.effectiveApiOperationIds().contains("UL")
                    && !snapshot.effectiveUiCodes().contains("USER_VIEW")) {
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
     * <p>职责：保证用户在遭遇 {@code SESSION_ROLE_CONFLICT} 时仍能读取身份、查询可激活角色、切换激活角色、改密或退出登录。
     *
     * @param method HTTP 请求方法
     * @param path   归一化请求路径
     * @return 若属于自助认证白名单则返回 {@code true}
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
        return ("GET".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method))
                && "/auth/session/active-roles".equals(path);
    }

    /**
     * 规范化请求 URI（合并连续斜杠并去除非根路径末尾斜杠），阻止通过尾随斜杠绕过路由模板匹配。
     *
     * <p>职责：统一入口路径格式。
     *
     * @param uri 原始请求 URI
     * @return 规范化后的路径字符串
     */
    static String normalizeRequestPath(String uri) {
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
     * 按管理端 {@code /api/v1/*} 信封契约或外部 {@code /auth/*} 扁平错误契约写出统一 JSON 错误响应。
     *
     * <p>职责：保证过滤链拦截的 401/403/503 错误与全局异常处理器输出完全一致的报文格式。
     *
     * @param request  HTTP 请求
     * @param response HTTP 响应
     * @param status   HTTP 状态码
     * @param code     业务错误码字符串
     * @param message  面向调用方的中文错误说明
     * @throws IOException 响应流写出异常
     */
    private void writeErrorJson(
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
}
