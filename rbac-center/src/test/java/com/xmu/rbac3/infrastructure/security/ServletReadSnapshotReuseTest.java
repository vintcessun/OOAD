package com.xmu.rbac3.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.service.port.security.AuthzSnapshotCachePort;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.SessionAuthorizationPolicy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 验证真实 Servlet 生命周期边界：安全过滤器先执行，DispatcherServlet 随后才绑定请求上下文。 */
class ServletReadSnapshotReuseTest {
    /** GRASP 保护变化：测试结束清理线程绑定，避免影响其他安全测试。 */
    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    /** 过滤器未绑定上下文时保存的快照，在 GET 与鉴权模拟业务层均零 I/O 复用。 */
    @Test
    void verifiedSnapshotSurvivesDispatcherBoundary() {
        var loader = mock(RbacSnapshotPersistenceLoader.class);
        var cache = mock(AuthzSnapshotCachePort.class);
        var resolver = new ScopedSessionAuthzResolver(loader, cache,
                mock(SessionAuthorizationPolicy.class), new OperatorPrivilegeCeilingPolicy());
        var snapshot = snapshot();
        for (String method : List.of("GET", "POST")) {
            RequestContextHolder.resetRequestAttributes();
            var request = new MockHttpServletRequest(method,
                    method.equals("GET") ? "/auth/me" : "/api/v1/authorization/evaluations");
            resolver.rememberVerifiedSnapshot(request, snapshot);
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            assertThat(resolver.loadOrComputeSessionSnapshot(10L, "rbac-center")).isSameAs(snapshot);
        }
        verifyNoInteractions(loader, cache);
    }

    /** 角色切换写请求不复用认证阶段快照，仍读取新版本并命中对应 Redis 键。 */
    @Test
    void roleMutationReloadsAuthoritativeHeader() {
        var loader = mock(RbacSnapshotPersistenceLoader.class);
        var cache = mock(AuthzSnapshotCachePort.class);
        var resolver = new ScopedSessionAuthzResolver(loader, cache,
                mock(SessionAuthorizationPolicy.class), new OperatorPrivilegeCeilingPolicy());
        var header = new RbacSnapshotPersistenceLoader.SessionCacheKeyHeader(1L, 0L, 10L, 2L, 1L,
                "rbac-center", 3L, List.of(1L), Map.of(1L, 4L));
        when(loader.validateAndLoadSessionHeader(10L, "rbac-center")).thenReturn(header);
        when(cache.getSync(anyString())).thenReturn(Optional.of(snapshot()));
        var request = new MockHttpServletRequest("PUT", "/auth/session/active-roles");
        resolver.rememberVerifiedSnapshot(request, snapshot());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        resolver.loadOrComputeSessionSnapshot(10L, "rbac-center");
        verify(loader).validateAndLoadSessionHeader(10L, "rbac-center");
        verify(cache).getSync(AuthzSnapshotCachePort.buildScopedKey("rbac-center", 10L, 0L, 2L, 3L, Map.of(1L, 4L)));
        verify(loader, never()).loadAuthoritativeSessionAuthzInputs(any(RbacSnapshotPersistenceLoader.SessionCacheKeyHeader.class));
    }

    /** GRASP 创建者：构造不含框架引用的已认证会话快照。 */
    private static CachedSessionAuthzSnapshot snapshot() {
        return new CachedSessionAuthzSnapshot(1L, "subject", "username", "姓名", 10L, "rbac-center", 1L,
                false, List.of(), List.of(1L), List.of(1L), List.of(1L), List.of("role"), List.of("LOGIN"), List.of("UL"));
    }
}
