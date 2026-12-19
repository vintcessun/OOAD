package com.xmu.rbac3.infrastructure.security;

import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.Stage;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveReadPort;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveReadPort.ReactiveSessionHeader;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveReadPort.ReactiveVerifiedTokenUser;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveSessionPort;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.AuthzSnapshotCachePort;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.model.SessionStatus;
import com.xmu.rbac3.service.shared.policy.SessionAuthorizationPolicy;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} WebFlux 响应式平面的作用域会话快照缓存与领域策略推导协调器。
 *
 * <p>职责边界：将 R2DBC 纯数据读取端口 {@link FullPowerReactiveReadPort}、响应式 Redis 缓存端口 {@link AuthzSnapshotCachePort}
 * 与纯领域会话策略 {@link SessionAuthorizationPolicy} 串联，确保 R2DBC 持久化适配器零业务策略与零约束引擎耦合。
 */
public class ReactiveSessionAuthzResolver implements FullPowerReactiveSessionPort {

    /**
     * 已通过响应式验签并装载完毕的操作者上下文与满血会话元组。
     *
     * @param operator 响应式操作者上下文
     * @param session  满血用户会话领域对象
     */
    public record AuthenticatedReactiveContext(OperatorContext operator, FullPowerUserSession session) {
    }

    private final FullPowerReactiveReadPort reactiveReadPort;
    private final AuthzSnapshotCachePort snapshotCachePort;
    private final SessionAuthorizationPolicy sessionAuthorizationPolicy;
    private final ReactiveReadMetrics metrics;

    /**
     * 装配响应式 R2DBC 只读端口、作用域缓存端口与纯领域会话授权推导策略。
     *
     * <p>GRASP：间接（Indirection）与保护变化（Protected Variations）。
     *
     * @param reactiveReadPort           响应式 R2DBC 只读数据端口
     * @param snapshotCachePort          响应式作用域快照缓存端口
     * @param sessionAuthorizationPolicy 纯领域会话授权推导策略
     */
    public ReactiveSessionAuthzResolver(
            FullPowerReactiveReadPort reactiveReadPort,
            AuthzSnapshotCachePort snapshotCachePort,
            SessionAuthorizationPolicy sessionAuthorizationPolicy,
            ReactiveReadMetrics metrics) {
        this.reactiveReadPort = reactiveReadPort;
        this.snapshotCachePort = snapshotCachePort;
        this.sessionAuthorizationPolicy = sessionAuthorizationPolicy;
        this.metrics = metrics;
    }

    /**
     * 非阻塞校验令牌撤销名单与用户行 HMAC，并加载或推导会话授权快照以构建操作者上下文与满血会话对象。
     *
     * @param jti                令牌唯一标识
     * @param subject            用户永久主体标识
     * @param sessionId          会话主键 ID
     * @param audienceSystemCode 受众系统唯一编码
     * @param tokenVersion       令牌世代号
     * @return 单元素已认证上下文元组流
     */
    public Mono<AuthenticatedReactiveContext> authenticateReactive(
            String jti,
            String subject,
            long sessionId,
            String audienceSystemCode,
            long tokenVersion) {
        return metrics.observe(Stage.TOKEN_STATE,
                        reactiveReadPort.verifyRevocationAndLoadUserReactive(jti, subject, tokenVersion))
                .flatMap(verifiedUser -> resolveHeaderToSnapshotPairReactive(
                                reactiveReadPort.loadSessionHeaderForVerifiedUserReactive(
                                        verifiedUser, sessionId, audienceSystemCode))
                        .map(pair -> buildAuthenticatedContext(
                                verifiedUser, pair.header(), pair.snapshot(), audienceSystemCode, tokenVersion)));
    }

    /**
     * 从当前响应式安全上下文直接提取认证过滤器已装载的 {@link FullPowerUserSession}（零重复 I/O）；
     * 若脱离过滤器单测仅注入了 {@link OperatorContext}，则平稳回退至 {@link #loadFullPowerSessionReactive}。
     *
     * <p>GRASP：间接（Indirection）与保护变化（Protected Variations）。将 Spring Security 响应式上下文访问隔离在安全基础设施层。
     *
     * @return 当前请求满血用户会话对象流
     */
    @Override
    public Mono<FullPowerUserSession> currentAuthenticatedSessionReactive() {
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(auth -> auth != null && auth.getPrincipal() instanceof OperatorContext)
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "未登录或访问令牌缺失")))
                .flatMap(auth -> {
                    OperatorContext actor = (OperatorContext) auth.getPrincipal();
                    if (auth.getDetails() instanceof FullPowerUserSession verifiedSession
                            && verifiedSession.sessionId() == actor.sessionId()
                            && Objects.equals(verifiedSession.systemCode(), actor.audienceSystemCode())) {
                        return Mono.just(verifiedSession);
                    }
                    return loadFullPowerSessionReactive(actor.sessionId(), actor.audienceSystemCode());
                });
    }

    /**
     * 从当前响应式安全上下文提取已认证操作者 {@link OperatorContext}，未登录时发出 {@code UNAUTHENTICATED}。
     *
     * <p>GRASP：保护变化（Protected Variations）。避免业务服务层直接依赖 {@link ReactiveSecurityContextHolder}。
     *
     * @return 当前已认证操作者上下文单元素流
     */
    @Override
    public Mono<OperatorContext> requireCurrentOperatorReactive() {
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(auth -> auth != null && auth.getPrincipal() instanceof OperatorContext)
                .map(Authentication::getPrincipal)
                .cast(OperatorContext.class)
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "未登录或访问令牌缺失")));
    }

    /**
     * 非阻塞加载或推导当前满血用户会话领域对象（优先命中 Reactive Redis 作用域版本化缓存）。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 受众业务系统编码
     * @return 单元素满血用户会话对象流
     */
    @Override
    public Mono<FullPowerUserSession> loadFullPowerSessionReactive(long sessionId, String expectedSystemCode) {
        return resolveHeaderToSnapshotPairReactive(
                        reactiveReadPort.loadSessionHeaderReactive(sessionId, expectedSystemCode))
                .map(pair -> toFullPowerSession(pair.header(), pair.snapshot()));
    }

    /**
     * 承载响应式会话头部与授权快照的内部配对记录。
     */
    private record HeaderAndSnapshot(ReactiveSessionHeader header, CachedSessionAuthzSnapshot snapshot) {
    }

    /**
     * 基于给定的轻量会话头部流计算作用域缓存键，命中 Reactive Redis 直接返回，否则回源 R2DBC 原始输入经纯策略推导并回填。
     *
     * @param headerMono 轻量会话头部流
     * @return 会话头部与授权快照配对流
     */
    private Mono<HeaderAndSnapshot> resolveHeaderToSnapshotPairReactive(Mono<ReactiveSessionHeader> headerMono) {
        return metrics.observe(Stage.SESSION_HEADER, headerMono)
                .flatMap(header -> {
                    String scopedKey = AuthzSnapshotCachePort.buildScopedKey(
                            header.systemCode(),
                            header.sessionId(),
                            header.tokenVersion(),
                            header.sessionVersion(),
                            header.systemGrantVersion(),
                            header.activeRoleClosureVersions());
                    return snapshotCachePort.getReactive(scopedKey)
                            .switchIfEmpty(Mono.defer(() ->
                                    metrics.observe(Stage.SNAPSHOT_INPUTS, reactiveReadPort.loadAuthoritativeSessionInputsReactive(header))
                                            .map(inputs -> metrics.measure(Stage.SNAPSHOT_DERIVATION,
                                                    () -> sessionAuthorizationPolicy.deriveSessionSnapshot(inputs)))
                                            .flatMap(derived -> snapshotCachePort.putReactive(scopedKey, derived)
                                                    .thenReturn(derived))))
                            .map(snapshot -> new HeaderAndSnapshot(header, snapshot));
                });
    }

    /**
     * 组合已验签用户信息、会话头部与授权快照，构造响应式 {@link OperatorContext} 与 {@link FullPowerUserSession}。
     */
    private static AuthenticatedReactiveContext buildAuthenticatedContext(
            ReactiveVerifiedTokenUser verifiedUser,
            ReactiveSessionHeader header,
            CachedSessionAuthzSnapshot snapshot,
            String audienceSystemCode,
            long tokenVersion) {
        OperatorContext operator = new OperatorContext(
                snapshot.userId(),
                snapshot.subject(),
                snapshot.username(),
                snapshot.decryptedName(),
                verifiedUser.departmentId(),
                verifiedUser.departmentPath(),
                snapshot.sessionId(),
                audienceSystemCode,
                tokenVersion,
                snapshot.sessionVersion(),
                snapshot.conflict(),
                new LinkedHashSet<>(snapshot.activeDirectRoleIds()),
                new LinkedHashSet<>(snapshot.effectiveRoleIds()),
                snapshot.effectiveRoleCodes(),
                Map.of());
        return new AuthenticatedReactiveContext(operator, toFullPowerSession(header, snapshot));
    }

    /**
     * 将响应式会话头部与授权快照还原为纯领域 {@link FullPowerUserSession} 对象。
     */
    private static FullPowerUserSession toFullPowerSession(
            ReactiveSessionHeader header,
            CachedSessionAuthzSnapshot snapshot) {
        return new FullPowerUserSession(
                snapshot.sessionId(),
                snapshot.userId(),
                snapshot.subject(),
                snapshot.systemCode(),
                SessionStatus.fromPersistence(header.sessionStatus()),
                header.expiresAt(),
                snapshot.sessionVersion(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                snapshot.activatableDirectRoleIds(),
                snapshot.activeDirectRoleIds(),
                snapshot.effectiveRoleCodes(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds(),
                null);
    }
}
