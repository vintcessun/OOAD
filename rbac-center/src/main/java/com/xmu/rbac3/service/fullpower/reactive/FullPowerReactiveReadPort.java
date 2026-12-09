package com.xmu.rbac3.service.fullpower.reactive;

import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.security.OperatorContext;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的响应式（R2DBC + Reactive Redis）只读协作网关端口。
 */
public interface FullPowerReactiveReadPort {

    /**
     * 责任：校验已验签 JWT 的 {@code jti} 未被撤销、用户行 HMAC 合法且 {@code tokenVersion} 一致，并构造响应式操作者上下文。
     */
    Mono<OperatorContext> verifyTokenAndBuildOperatorReactive(
            String jti,
            String subject,
            long sessionId,
            String audienceSystemCode,
            long tokenVersion);

    /**
     * 责任：从响应式作用域版本化 Redis 缓存或权威 R2DBC 库恢复未挂载协作者的满血会话对象 {@link FullPowerUserSession}。
     */
    Mono<FullPowerUserSession> loadFullPowerSessionReactive(long sessionId, String expectedSystemCode);

    /**
     * 责任：基于满血会话对象与 R2DBC 非阻塞补齐会话激活角色与动态约束提示视图。
     */
    Mono<SessionActiveRolesResult> buildSessionActiveRolesViewReactive(FullPowerUserSession session);

    Mono<DepartmentPageResult> queryEnabledDepartmentsReactive(DepartmentDirectoryQuery query);

    Mono<DepartmentUserPageResult> queryEnabledDepartmentUsersReactive(DepartmentUserQuery query);

    Mono<LookupUserResult> lookupActiveUserBySubjectReactive(String subject);
}
