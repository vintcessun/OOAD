package com.xmu.rbac3.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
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
 *   <li>对 {@code AUTHENTICATED} 自助恢复白名单（{@code /auth/me}、{@code /auth/session/active-roles}、{@code /auth/logout}、{@code /auth/api-permissions*}、{@code /auth/permissions/*}）放行冲突或空激活集会；</li>
 *   <li>业务 Service / 领域层不再重复校验当前 API 功能权限，仅校验部门子树范围、部门准入与当前会话授权委派上界！</li>
 * </ol>
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ServletSecurityConfig {

    private final JwtTokenPort jwtTokenPort;
    private final SharedRbacPersistenceSupport persistenceSupport;
    private final ObjectMapper objectMapper;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public ServletSecurityConfig(
            JwtTokenPort jwtTokenPort,
            @Lazy SharedRbacPersistenceSupport persistenceSupport,
            ObjectMapper objectMapper) {
        this.jwtTokenPort = jwtTokenPort;
        this.persistenceSupport = persistenceSupport;
        this.objectMapper = objectMapper;
    }

    /**
     * 责任：向业务/领域层提供不直接依赖 {@link SecurityContextHolder} 的操作者读取端口实现。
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

    private final class JwtAndApiRegistryGateFilter extends OncePerRequestFilter {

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
                if (persistenceSupport.tokenRevocationRepo().existsByJti(claims.jti())) {
                    writeErrorJson(request, response, 401, "TOKEN_REVOKED", "访问令牌已退出撤销");
                    return;
                }
                var userEntity = persistenceSupport.userRepo().findBySubject(claims.subject())
                        .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "令牌主体不存在"));
                persistenceSupport.verifyUserIntegrity(userEntity);
                if (userEntity.getTokenVersion() != claims.tokenVersion()) {
                    writeErrorJson(request, response, 401, "TOKEN_REVOKED", "账号状态或口令已变更，旧令牌已失效");
                    return;
                }

                // 管理端 /api/v1/* 必须使用 aud = rbac-center 的令牌
                if (normalizedPath.startsWith("/api/v1/") && !"rbac-center".equals(claims.audienceSystemCode())) {
                    writeErrorJson(request, response, 403, "CROSS_SYSTEM_AUDIENCE_MISMATCH",
                            "外部业务系统令牌不能访问权限中心管理接口");
                    return;
                }

                CachedSessionAuthzSnapshot snapshot = persistenceSupport.loadOrComputeSessionSnapshot(
                        claims.sessionId(), claims.audienceSystemCode());

                // 入口级路由登记与 UI -> API 映射准入检查（NFR-01 默认拒绝）
                enforceRegisteredRouteAccess(request.getMethod(), normalizedPath, claims.audienceSystemCode(), snapshot);

                DepartmentEntity dept = persistenceSupport.departmentRepo().findById(userEntity.getDepartmentId())
                        .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
                Map<String, RoleEntity> rolesByCode = persistenceSupport.roleRepo().findAllByOrderByIdAsc().stream()
                        .collect(Collectors.toMap(RoleEntity::getCode, r -> r));
                Set<Long> effectiveRoleIds = snapshot.effectiveRoleCodes().stream()
                        .map(rolesByCode::get)
                        .filter(java.util.Objects::nonNull)
                        .map(RoleEntity::getId)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                Map<String, Set<Long>> ceilings = "rbac-center".equals(claims.audienceSystemCode())
                        ? persistenceSupport.computeCeilingUiIdsAcrossSystems(effectiveRoleIds)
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

    private void enforceRegisteredRouteAccess(
            String httpMethod,
            String normalizedPath,
            String audienceSystemCode,
            CachedSessionAuthzSnapshot snapshot) {
        // AUTHENTICATED 自助与自检白名单：冲突会话或空激活集仍允许调用
        if (isSelfServiceAuthenticatedRoute(httpMethod, normalizedPath)) {
            return;
        }
        // 非自助受保护请求：若会话处于动态约束冲突，立即返回 403 SESSION_ROLE_CONFLICT 触发前端在线重选弹窗
        if (snapshot.conflict()) {
            throw new BusinessException(
                    BusinessErrorCode.SESSION_ROLE_CONFLICT,
                    "当前会话激活角色组合触发动态约束冲突，请重新选择激活角色: " + String.join("; ", snapshot.conflictReasons()));
        }
        // 外部组织目录与用户查询接口（/auth/departments*, /auth/users/{userId}）：映射目标系统 UL 权限码
        if (normalizedPath.startsWith("/auth/departments") || normalizedPath.startsWith("/auth/users/")) {
            if (!snapshot.effectiveApiOperationIds().contains("UL")
                    && !snapshot.effectiveUiCodes().contains("USER_VIEW")) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "缺少组织目录与用户查询（UL）权限");
            }
            return;
        }
        // 权限中心管理端 /api/v1/*：在 sys_api_operation 中按 (rbac-center, method, pathTemplate) 匹配唯一登记路由
        SystemEntity system = persistenceSupport.systemRepo().findByCode(audienceSystemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "系统未登记"));
        ApiOperationEntity matched = null;
        for (ApiOperationEntity op : persistenceSupport.apiOperationRepo().findBySystemIdOrderByIdAsc(system.getId())) {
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

    private boolean isSelfServiceAuthenticatedRoute(String method, String path) {
        if ("POST".equalsIgnoreCase(method) && "/auth/logout".equals(path)) return true;
        if ("PUT".equalsIgnoreCase(method) && "/auth/me/password".equals(path)) return true;
        if ("GET".equalsIgnoreCase(method) && "/auth/me".equals(path)) return true;
        if ("GET".equalsIgnoreCase(method) && "/auth/api-permissions".equals(path)) return true;
        if ("GET".equalsIgnoreCase(method) && pathMatcher.match("/auth/api-permissions/{operationId}", path)) return true;
        if ("GET".equalsIgnoreCase(method) && pathMatcher.match("/auth/permissions/{permission}", path)) return true;
        if (("GET".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method))
                && "/auth/session/active-roles".equals(path)) return true;
        return false;
    }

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
            // 外部 /auth/* 顶层错误格式：{code, message}，对齐 course-project-mgt SecurityErrorResponse
            objectMapper.writeValue(response.getWriter(), Map.of("code", code, "message", message));
        }
    }
}
