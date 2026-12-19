package com.xmu.rbac3.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.ServletTokenStateReader;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 九条高频读路由与管理写路由共用入口守门，确保只消除无用委派计算，不绕过登记路由校验。 */
class ServletGateReadBudgetTest {
    /** 九条路由均不读取跨系统委派；后续管理写请求仍计算上界并执行默认拒绝路由守门。 */
    @Test
    void highFrequencyReadsSkipCeilingsAndManagementWritesRetainThem() throws Exception {
        var jwt = mock(JwtTokenPort.class);
        var reader = mock(ServletTokenStateReader.class);
        var resolver = mock(ScopedSessionAuthzResolver.class);
        var systems = mock(SystemJpaRepository.class);
        var operations = mock(ApiOperationJpaRepository.class);
        var user = new UserEntity();
        user.setId(1L);
        var department = new DepartmentEntity();
        department.setId(1L);
        department.setPath("/1/");
        var snapshot = new CachedSessionAuthzSnapshot(1L, "subject", "user", "姓名", 10L, "rbac-center", 1L,
                false, List.of(), List.of(1L), List.of(1L), List.of(1L), List.of("role"), List.of("LOGIN"), List.of("UL"));
        when(jwt.parseAndVerify("token")).thenReturn(new VerifiedJwtClaims("subject", 10L, "rbac-center", 0L,
                "jti", Instant.now(), Instant.now().plusSeconds(600)));
        when(reader.readVerifiedTokenState("jti", "subject", 0L)).thenReturn(new ServletTokenStateReader.VerifiedTokenState(user, department));
        when(resolver.loadForVerifiedUser(user, 10L, "rbac-center")).thenReturn(snapshot);
        var system = new SystemEntity();
        system.setId(1L);
        when(systems.findByCode("rbac-center")).thenReturn(Optional.of(system));
        var evaluation = new ApiOperationEntity();
        evaluation.setMethod("POST");
        evaluation.setPathTemplate("/api/v1/authorization/evaluations");
        evaluation.setEnabled(true);
        evaluation.setAccessPolicy("AUTHENTICATED");
        var mutation = new ApiOperationEntity();
        mutation.setMethod("PUT");
        mutation.setPathTemplate("/api/v1/roles/{id}/grants");
        mutation.setEnabled(true);
        mutation.setAccessPolicy("AUTHENTICATED");
        when(operations.findBySystemIdOrderByIdAsc(1L)).thenReturn(List.of(evaluation, mutation));
        when(resolver.computeCeilingUiIdsAcrossSystems(anyCollection())).thenReturn(Map.of());
        var filter = new ServletJwtApiGateFilter(jwt, reader, systems, operations, resolver, new ObjectMapper(), code -> 403, "");
        for (String path : List.of("/auth/me", "/auth/api-permissions", "/auth/api-permissions/UL", "/auth/permissions/LOGIN",
                "/auth/session/active-roles", "/auth/departments", "/auth/departments/1/users", "/auth/users/subject",
                "/api/v1/authorization/evaluations")) {
            var request = new MockHttpServletRequest(path.startsWith("/api/") ? "POST" : "GET", path);
            request.addHeader("Authorization", "Bearer token");
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertThat(response.getStatus()).as(path).isEqualTo(200);
            assertThat(chain.getRequest()).as(path).isNotNull();
        }
        verify(resolver, never()).computeCeilingUiIdsAcrossSystems(anyCollection());
        var request = new MockHttpServletRequest("PUT", "/api/v1/roles/1/grants");
        request.addHeader("Authorization", "Bearer token");
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        verify(resolver).computeCeilingUiIdsAcrossSystems(anyCollection());
        verify(operations, times(2)).findBySystemIdOrderByIdAsc(1L);
    }
}
