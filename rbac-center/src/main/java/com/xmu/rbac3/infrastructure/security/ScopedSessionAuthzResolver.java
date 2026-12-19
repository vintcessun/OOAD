package com.xmu.rbac3.infrastructure.security;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader.SessionCacheKeyHeader;
import com.xmu.rbac3.service.port.security.AuthzSnapshotCachePort;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SessionAuthzInputSnapshot;
import com.xmu.rbac3.service.shared.policy.SessionAuthorizationPolicy;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Servlet 同步平面的作用域版本化会话授权快照解析与跨系统委派上界协调器。
 *
 * <p>职责边界：连接持久化原始数据加载器 {@link RbacSnapshotPersistenceLoader}、作用域缓存端口 {@link AuthzSnapshotCachePort}
 * 与纯领域会话推导策略 {@link SessionAuthorizationPolicy}，保证持久化层不掺杂动态约束判断与缓存管理；
 * 同时在幂等只读 HTTP {@code GET} 请求内直接复用外层认证守门过滤器已校验通过的快照，消除同请求二次加载。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ScopedSessionAuthzResolver implements SessionAuthzSnapshotPort {

    private static final String REQ_VERIFIED_SNAPSHOT_PREFIX = "rbac3.request.verifiedSnapshot.";

    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final AuthzSnapshotCachePort snapshotCachePort;
    private final SessionAuthorizationPolicy sessionAuthorizationPolicy;
    private final OperatorPrivilegeCeilingPolicy privilegeCeilingPolicy;

    /**
     * 装配持久化快照加载器、作用域缓存端口、会话授权推导策略与委派上界策略。
     *
     * <p>GRASP：间接（Indirection）与保护变化（Protected Variations）。统一封装缓存命中与回源策略推导流程。
     *
     * @param snapshotLoader             关系库原始快照加载器
     * @param snapshotCachePort          作用域版本化缓存端口
     * @param sessionAuthorizationPolicy 纯领域会话授权推导策略
     * @param privilegeCeilingPolicy     操作者授权委派上界策略
     */
    public ScopedSessionAuthzResolver(
            RbacSnapshotPersistenceLoader snapshotLoader,
            AuthzSnapshotCachePort snapshotCachePort,
            SessionAuthorizationPolicy sessionAuthorizationPolicy,
            OperatorPrivilegeCeilingPolicy privilegeCeilingPolicy) {
        this.snapshotLoader = snapshotLoader;
        this.snapshotCachePort = snapshotCachePort;
        this.sessionAuthorizationPolicy = sessionAuthorizationPolicy;
        this.privilegeCeilingPolicy = privilegeCeilingPolicy;
    }

    /**
     * 读取或权威推导指定会话在目标受众系统的一致性授权快照。
     *
     * <p>职责：先加载轻量版本头部拼装作用域缓存键，命中 Redis 则直接返回；未命中时加载完整验签输入，
     * 交由 {@link SessionAuthorizationPolicy} 纯内存推导并回填缓存。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 一致性会话授权快照
     */
    @Override
    public CachedSessionAuthzSnapshot loadOrComputeSessionSnapshot(long sessionId, String expectedSystemCode) {
        ServletRequestAttributes readOnlyReqAttrs = currentReadRequestAttributes();
        String reqAttrKey = REQ_VERIFIED_SNAPSHOT_PREFIX + sessionId + ":" + expectedSystemCode;
        if (readOnlyReqAttrs != null) {
            Object existing = readOnlyReqAttrs.getAttribute(reqAttrKey, RequestAttributes.SCOPE_REQUEST);
            if (existing instanceof CachedSessionAuthzSnapshot verifiedInSameRequest) {
                return verifiedInSameRequest;
            }
        }

        SessionCacheKeyHeader header = snapshotLoader.validateAndLoadSessionHeader(sessionId, expectedSystemCode);
        CachedSessionAuthzSnapshot resolved = resolveHeader(header);
        if (readOnlyReqAttrs != null) {
            readOnlyReqAttrs.setAttribute(reqAttrKey, resolved, RequestAttributes.SCOPE_REQUEST);
        }
        return resolved;
    }

    /** GRASP 间接：入口复用已验签用户，缓存键仍逐请求读取权威会话及作用域版本。 */
    public CachedSessionAuthzSnapshot loadForVerifiedUser(UserEntity user, long sessionId, String systemCode) {
        return resolveHeader(snapshotLoader.loadSessionHeaderForVerifiedUser(user, sessionId, systemCode));
    }

    /** GRASP 间接：集中执行同一作用域缓存的同步命中、领域推导与回填流程。 */
    private CachedSessionAuthzSnapshot resolveHeader(SessionCacheKeyHeader header) {
        String scopedKey = AuthzSnapshotCachePort.buildScopedKey(
                header.systemCode(),
                header.sessionId(),
                header.tokenVersion(),
                header.sessionVersion(),
                header.systemGrantVersion(),
                header.activeRoleClosureVersions());
        Optional<CachedSessionAuthzSnapshot> cached = snapshotCachePort.getSync(scopedKey);
        CachedSessionAuthzSnapshot resolved;
        if (cached.isPresent()) {
            resolved = cached.get();
        } else {
            SessionAuthzInputSnapshot inputs = snapshotLoader.loadAuthoritativeSessionAuthzInputs(header);
            resolved = sessionAuthorizationPolicy.deriveSessionSnapshot(inputs);
            snapshotCachePort.putSync(scopedKey, resolved);
        }
        return resolved;
    }

    /** GRASP 间接：过滤器显式绑定请求属性，跨越 DispatcherServlet 边界复用已认证快照。 */
    public void rememberVerifiedSnapshot(HttpServletRequest request, CachedSessionAuthzSnapshot snapshot) {
        if (isReadRequest(request)) {
            request.setAttribute(REQ_VERIFIED_SNAPSHOT_PREFIX + snapshot.sessionId() + ":" + snapshot.systemCode(), snapshot);
        }
    }

    /** GRASP 信息专家：仅允许 GET 与无写副作用的鉴权模拟复用请求快照，角色切换与撤销仍重新读取。 */
    private static boolean isReadRequest(HttpServletRequest request) {
        return "GET".equalsIgnoreCase(request.getMethod())
                || ("POST".equalsIgnoreCase(request.getMethod())
                && "/api/v1/authorization/evaluations".equals(ServletJwtApiGateFilter.normalizeRequestPath(request.getRequestURI())));
    }

    /**
     * 提取当前绑定的 GET 或鉴权模拟请求上下文；写请求不复用，以确保提交后重算最新会话状态。
     */
    private static ServletRequestAttributes currentReadRequestAttributes() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes sra
                && isReadRequest(sra.getRequest())) {
            return sra;
        }
        return null;
    }

    /**
     * 计算指定会话有效角色闭包在全部启用业务系统所覆盖的有效 UI 资源上界映射。
     *
     * @param sessionEffectiveRoleIds 当前会话有效角色闭包 ID 集合
     * @return 各系统的最大可委派 UI 资源 ID 上界映射
     */
    @Override
    public Map<String, Set<Long>> computeCeilingUiIdsAcrossSystems(Collection<Long> sessionEffectiveRoleIds) {
        if (sessionEffectiveRoleIds == null || sessionEffectiveRoleIds.isEmpty()) {
            return Map.of();
        }
        return privilegeCeilingPolicy.computeCeilingUiIdsAcrossSystems(
                sessionEffectiveRoleIds, snapshotLoader.loadEnabledSystemUiGrantSnapshots());
    }
}
