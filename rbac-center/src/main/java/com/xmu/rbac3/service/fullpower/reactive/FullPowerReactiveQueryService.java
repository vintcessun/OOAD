package com.xmu.rbac3.service.fullpower.reactive;

import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerIdentityCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerIdentityPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionListResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.UiPermissionCheckResult;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.reactive.ReactiveHighFrequencyQueryUseCase;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 专属响应式高频查询服务（全程非阻塞 {@link Mono} 流水线，恢复满血 {@link FullPowerUserSession} 并执行 {@code reattachCollaborators}）。
 *
 * <p>遵循 {@code reactor-webflux} 规范：零 {@code block()}、零手工 {@code subscribe()}、空结果通过 {@code switchIfEmpty} 显式转为业务异常。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerReactiveQueryService implements ReactiveHighFrequencyQueryUseCase {

    private final FullPowerReactiveReadPort reactiveReadPort;
    private final FullPowerIdentityCollaborators readOnlyCollaborators;

    /**
     * 责任：装配响应式 R2DBC 只读网关并构造只读满血协作者句柄，供缓存反序列化恢复的会话对象 {@code reattachCollaborators}。
     *
     * <p>GRASP：创建者与低耦合（Creator &amp; Low Coupling）。在响应式平面保持与 MVC 平面一致的满血会话领域行为调用。
     */
    public FullPowerReactiveQueryService(
            FullPowerReactiveReadPort reactiveReadPort,
            PasswordCryptoPort passwordCryptoPort,
            JwtTokenPort jwtTokenPort,
            ConstraintEvaluatorRegistry constraintEvaluatorRegistry) {
        this.reactiveReadPort = reactiveReadPort;
        this.readOnlyCollaborators = new FullPowerIdentityCollaborators(
                new ReadOnlyReactivePersistenceGuard(),
                passwordCryptoPort,
                jwtTokenPort,
                constraintEvaluatorRegistry);
    }

    /**
     * 责任：响应式读取当前满血会话对象、执行 {@code reattachCollaborators} 并产出 {@code GET /auth/me} 合并权限视图。
     *
     * <p>数据流：单元素 {@link Mono}，由 WebFlux 终端订阅，缺失认证上下文时经 {@code switchIfEmpty} 发出 401。
     */
    @Override
    public Mono<CurrentIdentityResult> getCurrentIdentityReactive() {
        return loadAttachedCurrentSession()
                .map(FullPowerUserSession::toCurrentIdentity);
    }

    /**
     * 责任：响应式返回当前满血会话获准调用的全部后端 API {@code operationId}。
     */
    @Override
    public Mono<ApiPermissionListResult> listCurrentApiPermissionsReactive() {
        return loadAttachedCurrentSession()
                .map(FullPowerUserSession::toApiPermissionList);
    }

    /**
     * 责任：响应式判定当前满血会话能否调用指定 {@code operationId}，并原样回显 {@code operationId}。
     */
    @Override
    public Mono<ApiPermissionCheckResult> checkCurrentApiPermissionReactive(String operationId) {
        if (operationId == null || operationId.isBlank()) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "operationId 不能为空"));
        }
        return loadAttachedCurrentSession()
                .map(session -> session.evaluateApiPermission(operationId));
    }

    /**
     * 责任：响应式判定当前满血会话是否拥有指定 UI 权限短码。
     */
    @Override
    public Mono<UiPermissionCheckResult> checkCurrentUiPermissionReactive(String permissionCode) {
        if (permissionCode == null || permissionCode.isBlank()) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "permission 不能为空"));
        }
        return loadAttachedCurrentSession()
                .map(session -> session.evaluateUiPermission(permissionCode));
    }

    /**
     * 责任：响应式读取当前满血会话的可激活直接角色、已激活角色与动态约束状态（{@code SES-01}）。
     */
    @Override
    public Mono<SessionActiveRolesResult> getSessionActiveRolesReactive() {
        return loadAttachedCurrentSession()
                .flatMap(reactiveReadPort::buildSessionActiveRolesViewReactive);
    }

    /**
     * 责任：响应式分页查询启用组织部门目录（R2DBC + Reactive Redis 读缓存）。
     */
    @Override
    public Mono<DepartmentPageResult> listEnabledDepartmentsReactive(DepartmentDirectoryQuery query) {
        if (query.page() < 1 || query.pageSize() < 1 || query.pageSize() > 100) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界"));
        }
        return reactiveReadPort.queryEnabledDepartmentsReactive(query);
    }

    /**
     * 责任：响应式分页检索指定启用部门下的活动用户（R2DBC + 行 HMAC 验签 + AES-256-GCM 解密 + Reactive Redis 缓存）。
     */
    @Override
    public Mono<DepartmentUserPageResult> listEnabledDepartmentUsersReactive(DepartmentUserQuery query) {
        if (query.page() < 1 || query.pageSize() < 1 || query.pageSize() > 100) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界"));
        }
        return reactiveReadPort.queryEnabledDepartmentUsersReactive(query);
    }

    /**
     * 责任：响应式按 {@code subject} 解析有效用户基础档案（R2DBC + 行 HMAC 验签 + AES-256-GCM 解密 + Reactive Redis 缓存）。
     */
    @Override
    public Mono<LookupUserResult> lookupUserBySubjectReactive(String subject) {
        if (subject == null || subject.isBlank()) {
            return Mono.error(new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "userId(subject) 不能为空"));
        }
        return reactiveReadPort.lookupActiveUserBySubjectReactive(subject.trim());
    }

    private Mono<FullPowerUserSession> loadAttachedCurrentSession() {
        return requireCurrentReactiveOperator()
                .flatMap(actor -> reactiveReadPort.loadFullPowerSessionReactive(
                        actor.sessionId(), actor.audienceSystemCode()))
                .map(session -> session.reattachCollaborators(readOnlyCollaborators));
    }

    private static Mono<OperatorContext> requireCurrentReactiveOperator() {
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(auth -> auth != null && auth.getPrincipal() instanceof OperatorContext)
                .map(Authentication::getPrincipal)
                .cast(OperatorContext.class)
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "未登录或访问令牌缺失")));
    }

    /** WebFlux 高频只读平面专用的阻塞写操作防误调守卫。 */
    private static final class ReadOnlyReactivePersistenceGuard implements FullPowerIdentityPersistencePort {
        private static UnsupportedOperationException rejectBlockingCall() {
            return new UnsupportedOperationException("Blocking JPA write persistence port is forbidden on the WebFlux + R2DBC reactive read plane");
        }
        @Override public FullPowerSystemAuthContext loadSystemAuthContext(String systemCode) { throw rejectBlockingCall(); }
        @Override public Optional<FullPowerUserAccount> findUserAccountByUsername(String username) { throw rejectBlockingCall(); }
        @Override public FullPowerUserAccount loadUserAccountForUpdate(long userId) { throw rejectBlockingCall(); }
        @Override public boolean recordFailedAttemptInNewTx(long userId, String systemCode) { throw rejectBlockingCall(); }
        @Override public void recordUnknownUsernameSecurityLog(String username, String systemCode) { throw rejectBlockingCall(); }
        @Override public void recordLockedRejectionSecurityLog(long userId, String subject, Instant lockedUntil, String systemCode) { throw rejectBlockingCall(); }
        @Override public void clearFailedAttemptsOnLoginSuccess(long userId, String systemCode) { throw rejectBlockingCall(); }
        @Override public long persistNewActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt) { throw rejectBlockingCall(); }
        @Override public int persistPasswordChangeAndRevokeAllSessions(FullPowerUserAccount account) { throw rejectBlockingCall(); }
        @Override public FullPowerUserSession loadUserSession(long sessionId, String expectedSystemCode, boolean forUpdate) { throw rejectBlockingCall(); }
        @Override public void persistSessionRevocationAndJti(long sessionId, long userId, String systemCode, String subject, String jti, Instant expiresAt) { throw rejectBlockingCall(); }
        @Override public SessionActiveRolesResult buildSessionActiveRolesView(FullPowerUserSession session) { throw rejectBlockingCall(); }
        @Override public FullPowerUserSession persistReplacedSessionActiveRoles(long sessionId, String systemCode, List<Long> newActiveDirectRoles) { throw rejectBlockingCall(); }
        @Override public DepartmentPageResult queryEnabledDepartments(DepartmentDirectoryQuery query) { throw rejectBlockingCall(); }
        @Override public DepartmentUserPageResult queryEnabledDepartmentUsers(DepartmentUserQuery query) { throw rejectBlockingCall(); }
        @Override public LookupUserResult lookupActiveUserBySubject(String subject) { throw rejectBlockingCall(); }
    }
}
