package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.service.ddd.domain.DddUserAccountRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository.DomainSessionActiveRolesSnapshot;
import com.xmu.rbac3.service.ddd.domain.SessionIdentityProjection;
import com.xmu.rbac3.service.ddd.domain.SystemSessionPolicyContext;
import com.xmu.rbac3.service.ddd.domain.UserAccountAggregate;
import com.xmu.rbac3.service.ddd.domain.UserSessionAggregate;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.PasswordComplexityPolicy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：统一认证、本人改密、会话激活角色切换与权限自检应用服务（零基础设施依赖，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class DddIdentitySessionService implements IdentitySessionUseCase {

    private static final Duration SESSION_DURATION = Duration.ofHours(2);

    private final DddUserAccountRepository accountRepository;
    private final DddUserSessionRepository sessionRepository;
    private final PasswordCryptoPort passwordCryptoPort;
    private final JwtTokenPort jwtTokenPort;
    private final ConstraintRuleEngine constraintRuleEngine;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配按聚合隔离的账号仓储与会话仓储、密码学/令牌端口、约束评估引擎契约、当前操作者提供方与显式审计端口。
     *
     * @param accountRepository    DDD 用户账号领域仓储
     * @param sessionRepository    DDD 用户会话领域仓储
     * @param passwordCryptoPort   口令哈希与比对端口
     * @param jwtTokenPort         RS256 JWT 签发与验签端口
     * @param constraintRuleEngine 多态约束评估引擎契约
     * @param operatorProvider     当前操作者提供方
     * @param auditRecorder        显式业务变更审计登记端口
     */
    public DddIdentitySessionService(
            DddUserAccountRepository accountRepository,
            DddUserSessionRepository sessionRepository,
            PasswordCryptoPort passwordCryptoPort,
            JwtTokenPort jwtTokenPort,
            ConstraintRuleEngine constraintRuleEngine,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.accountRepository = accountRepository;
        this.sessionRepository = sessionRepository;
        this.passwordCryptoPort = passwordCryptoPort;
        this.jwtTokenPort = jwtTokenPort;
        this.constraintRuleEngine = constraintRuleEngine;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 编排统一身份登录用例。
     *
     * @param command 登录请求命令
     * @return 访问令牌、令牌类型与有效秒数
     */
    @Override
    @Transactional
    public LoginTokenResult login(LoginCommand command) {
        if (command == null
                || command.username() == null || command.username().isBlank()
                || command.password() == null || command.password().isEmpty()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "用户名与密码不能为空");
        }
        PasswordComplexityPolicy.assertLoginPasswordWithinBcryptByteLimit(command.password());
        String targetSystemCode = resolveSingleTargetSystemCode(command.systemCode(), command.systems());
        SystemSessionPolicyContext policyCtx = accountRepository.loadSystemSessionPolicy(targetSystemCode);
        policyCtx.assertSystemEnabled();

        UserAccountAggregate user = accountRepository.findVerifiedUserByUsername(command.username().trim()).orElse(null);
        if (user == null) {
            accountRepository.recordUnknownUsernameAttempt(command.username().trim(), targetSystemCode);
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }
        Instant now = Instant.now();
        try {
            user.assertEligibleForLogin(now);
        } catch (BusinessException ex) {
            if (ex.errorCode() == BusinessErrorCode.ACCOUNT_LOCKED) {
                accountRepository.recordLockedLoginRejection(user, targetSystemCode);
            }
            throw ex;
        }

        if (!user.matchesPassword(command.password(), passwordCryptoPort)) {
            boolean newlyLocked = accountRepository.recordFailedLoginAttemptInNewTx(user.id(), targetSystemCode);
            if (newlyLocked) {
                throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "连续 5 次密码错误，账号已锁定 15 分钟");
            }
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }

        accountRepository.clearFailedAttemptsAndLogSuccess(user, targetSystemCode);
        List<Long> initialActiveRoles = policyCtx.selectInitialLoginRoles(
                user.directAssignedRoleIds(), command.activeRoleIds(), constraintRuleEngine);

        long sessionId = accountRepository.createActiveSession(
                user.id(), policyCtx.systemId(), initialActiveRoles, now.plus(SESSION_DURATION));
        IssuedAccessToken issued = jwtTokenPort.issueToken(
                user.subject(), sessionId, policyCtx.systemCode(), user.tokenVersion());
        return new LoginTokenResult(issued.accessToken(), "Bearer", issued.expiresInSeconds());
    }

    /**
     * 编排当前会话退出与访问令牌 {@code jti} 撤销落库。
     *
     * @param rawBearerToken 请求头携带的原始 Bearer 令牌
     */
    @Override
    @Transactional
    public void logoutCurrentSession(String rawBearerToken) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        VerifiedJwtClaims claims = parseBearerToken(rawBearerToken);
        sessionRepository.revokeSessionAndPersistJti(
                actor.sessionId(), actor.userId(), actor.audienceSystemCode(),
                actor.subject(), claims.jti(), claims.expiresAt());
    }

    /**
     * 加载当前用户账号聚合根，调用 {@link UserAccountAggregate#changePassword} 完成口令与 {@code tokenVersion} 演进并持久化。
     *
     * @param command 本人改密命令
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_SELF_PASSWORD_CHANGE", objectType = "USER")
    public void changeMyPassword(ChangePasswordCommand command) {
        if (command == null) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "改密请求不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserAccountAggregate user = accountRepository.loadVerifiedUserForUpdate(actor.userId());
        long oldTokenVersion = user.tokenVersion();
        user.changePassword(command.oldPassword(), command.newPassword(), passwordCryptoPort);
        int revokedSessions = accountRepository.saveUpdatedPasswordAndRevokeAllSessions(user);
        auditRecorder.recordMutation(
                String.valueOf(user.id()),
                "用户修改本人密码: " + user.subject(),
                Map.of("tokenVersion", oldTokenVersion),
                Map.of("tokenVersion", user.tokenVersion(), "revokedSessions", revokedSessions));
    }

    /**
     * 返回当前会话主体与目标业务系统有效角色、有效权限并集。
     *
     * @return 当前身份与有效权限列表
     */
    @Override
    @Transactional(readOnly = true)
    public CurrentIdentityResult getCurrentIdentity() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        SessionIdentityProjection proj = sessionRepository.loadSessionIdentityProjection(
                actor.sessionId(), actor.audienceSystemCode());
        return new CurrentIdentityResult(proj.subject(), proj.effectiveRoles(), proj.mergedPermissions());
    }

    /**
     * 查询当前会话在受众业务系统获准调用的全部后端 API {@code operationId} 列表。
     *
     * @return 当前会话有效 API 操作标识列表
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionListResult listCurrentApiPermissions() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        SessionIdentityProjection proj = sessionRepository.loadSessionIdentityProjection(
                actor.sessionId(), actor.audienceSystemCode());
        return new ApiPermissionListResult(proj.effectiveApiOperations());
    }

    /**
     * 校验当前会话是否获准调用指定后端 API {@code operationId} 并原样回显该标识。
     *
     * @param operationId 待校验的后端 API 操作唯一标识
     * @return 携带原样 {@code operationId} 与布尔允许结果的响应
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionCheckResult checkCurrentApiPermission(String operationId) {
        if (operationId == null || operationId.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "operationId 不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        SessionIdentityProjection proj = sessionRepository.loadSessionIdentityProjection(
                actor.sessionId(), actor.audienceSystemCode());
        boolean allowed = !proj.conflict() && proj.effectiveApiOperations().contains(operationId);
        return new ApiPermissionCheckResult(operationId, allowed);
    }

    /**
     * 校验当前会话是否拥有目标业务系统指定的有效 UI 权限短码。
     *
     * @param permissionCode 待核验的 UI 权限短码
     * @return 携带原样短码与布尔允许结果的响应
     */
    @Override
    @Transactional(readOnly = true)
    public UiPermissionCheckResult checkCurrentUiPermission(String permissionCode) {
        if (permissionCode == null || permissionCode.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "permission 不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        SessionIdentityProjection proj = sessionRepository.loadSessionIdentityProjection(
                actor.sessionId(), actor.audienceSystemCode());
        boolean allowed = !proj.conflict() && proj.effectiveUiPermissions().contains(permissionCode);
        return new UiPermissionCheckResult(permissionCode, allowed);
    }

    /**
     * 查询当前会话可激活直接角色、已激活角色与动态约束状态视图，并在应用层转换为公共契约结果。
     *
     * @return 当前会话激活角色与动态约束状态结果
     */
    @Override
    @Transactional(readOnly = true)
    public SessionActiveRolesResult getSessionActiveRoles() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        return toActiveRolesResult(
                sessionRepository.loadSessionActiveRolesSnapshot(actor.sessionId(), actor.audienceSystemCode()));
    }

    /**
     * 加载会话聚合根与目标系统会话策略，调用 {@link UserSessionAggregate#replaceActiveRoles} 完成在线自救或角色切换并持久化。
     *
     * @param command 替换会话激活角色命令
     * @return 更新后的会话激活角色与有效权限状态
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SESSION_ACTIVE_ROLES_REPLACE", objectType = "SESSION")
    public SessionActiveRolesResult replaceSessionActiveRoles(ReplaceSessionActiveRolesCommand command) {
        if (command == null || command.roleIds() == null || command.version() < 0) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "roleIds 与会话预期 version 不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserSessionAggregate session = sessionRepository.loadSessionForUpdate(actor.sessionId());
        SystemSessionPolicyContext policyCtx = sessionRepository.loadSystemSessionPolicy(session.systemCode());
        Set<Long> directRoles = sessionRepository.loadVerifiedUserDirectRoleIds(session.userId());

        List<Long> beforeActive = session.replaceActiveRoles(
                command.version(),
                command.roleIds(),
                directRoles,
                policyCtx,
                constraintRuleEngine,
                Instant.now());

        DomainSessionActiveRolesSnapshot updated = sessionRepository.saveSessionActiveRoles(session);
        auditRecorder.recordMutation(
                String.valueOf(session.sessionId()),
                "切换会话激活角色 session=" + session.sessionId() + " system=" + session.systemCode(),
                Map.of("activeRoleIds", beforeActive),
                Map.of("activeRoleIds", updated.activeRoleIds(), "newSessionVersion", updated.version()));
        return toActiveRolesResult(updated);
    }

    /** 将 DDD 领域会话激活角色快照映射为公共入站用例结果 DTO。 */
    private static SessionActiveRolesResult toActiveRolesResult(DomainSessionActiveRolesSnapshot snap) {
        List<ActivatableRoleItem> roles = snap.activatableRoles().stream()
                .map(r -> new ActivatableRoleItem(r.id(), r.code(), r.name()))
                .toList();
        List<DynamicConstraintHint> hints = snap.dynamicConstraints().stream()
                .map(h -> new DynamicConstraintHint(
                        h.code(), h.name(), h.scope(), h.minCount(), h.maxCount(), h.relatedRoleIds()))
                .toList();
        return new SessionActiveRolesResult(
                snap.sessionId(),
                snap.version(),
                snap.conflict(),
                snap.conflictReasons(),
                roles,
                snap.activeRoleIds(),
                hints,
                snap.effectivePermissions());
    }

    /** 解析并校验登录请求中的唯一目标受众系统编码。 */
    private static String resolveSingleTargetSystemCode(String systemCode, List<String> systems) {
        if (systemCode != null && !systemCode.isBlank()) {
            if (systems != null && systems.size() > 1) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "单次会话登录只能指定唯一目标系统");
            }
            if (systems != null && systems.size() == 1 && !systemCode.trim().equals(systems.get(0).trim())) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "systemCode 与 systems[0] 不一致");
            }
            return systemCode.trim();
        }
        if (systems == null || systems.isEmpty() || systems.get(0) == null || systems.get(0).isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "必须指定登录目标业务系统 systemCode 或单元素 systems");
        }
        if (systems.size() > 1) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "最小化会话令牌仅绑定单一受众系统，systems 数组须为单元素");
        }
        return systems.get(0).trim();
    }

    /** 从 {@code Authorization} 头剥离 {@code Bearer } 前缀并验签解析 JWT 声明。 */
    private VerifiedJwtClaims parseBearerToken(String rawBearerToken) {
        if (rawBearerToken == null || rawBearerToken.isBlank()) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "缺少 Bearer 访问令牌");
        }
        String raw = rawBearerToken.startsWith("Bearer ")
                ? rawBearerToken.substring("Bearer ".length()).trim()
                : rawBearerToken.trim();
        return jwtTokenPort.parseAndVerify(raw);
    }
}
