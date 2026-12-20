package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.TokenRevocationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.policy.PasswordComplexityPolicy;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式一（{@code structured} 事务脚本风格）：统一认证、最小化 JWT 签发、本人改密、会话角色切换自救与高频权限自检服务。
 */
public class StructuredIdentitySessionService implements IdentitySessionUseCase {

    private static final Duration SESSION_DURATION = Duration.ofHours(2);

    private final SystemJpaRepository systemRepo;
    private final UserJpaRepository userRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final SessionAuthzSnapshotPort sessionAuthzSnapshotPort;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;
    private final ConstraintRuleEngine constraintRuleEngine;
    private final PasswordCryptoPort passwordCryptoPort;
    private final JwtTokenPort jwtTokenPort;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配结构化认证与会话事务脚本所需的表仓储、行级验签与快照端口、密码学/JWT 端口及显式审计端口。
     *
     * @param systemRepo               业务系统表仓储
     * @param userRepo                 用户表仓储
     * @param sessionRepo              会话表仓储
     * @param sessionActiveRoleRepo    会话当前激活直接角色表仓储
     * @param tokenRevocationRepo      令牌撤销表仓储
     * @param hmacSupport              三表 HMAC 验签与重签组件
     * @param snapshotLoader           关系库原始快照加载器
     * @param sessionAuthzSnapshotPort 会话一致性授权快照解析端口
     * @param loginAttemptSupport      独立事务登录失败锁定记录器
     * @param constraintRuleEngine     动态会话约束评估引擎契约
     * @param passwordCryptoPort       BCrypt 口令哈希与比对端口
     * @param jwtTokenPort             RS256 JWT 签发与验签端口
     * @param operatorProvider         当前操作者提供方
     * @param auditRecorder            显式业务变更审计登记端口
     */
    public StructuredIdentitySessionService(
            SystemJpaRepository systemRepo,
            UserJpaRepository userRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            TokenRevocationJpaRepository tokenRevocationRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            LoginAttemptPersistenceSupport loginAttemptSupport,
            ConstraintRuleEngine constraintRuleEngine,
            PasswordCryptoPort passwordCryptoPort,
            JwtTokenPort jwtTokenPort,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.systemRepo = systemRepo;
        this.userRepo = userRepo;
        this.sessionRepo = sessionRepo;
        this.sessionActiveRoleRepo = sessionActiveRoleRepo;
        this.tokenRevocationRepo = tokenRevocationRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
        this.sessionAuthzSnapshotPort = sessionAuthzSnapshotPort;
        this.loginAttemptSupport = loginAttemptSupport;
        this.constraintRuleEngine = constraintRuleEngine;
        this.passwordCryptoPort = passwordCryptoPort;
        this.jwtTokenPort = jwtTokenPort;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 执行面向单个目标业务系统的统一登录，完成口令校验、三表 HMAC 验签、5 次失败锁定、直接角色激活选取与最小化 RS256 JWT 签发。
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

        SystemEntity system = systemRepo.findByCode(targetSystemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在: " + targetSystemCode));
        if (!"ENABLED".equals(system.getStatus())) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，暂停新登录");
        }

        UserEntity user = userRepo.findByUsername(command.username().trim()).orElse(null);
        if (user == null) {
            loginAttemptSupport.recordSecurityEvent(
                    "LOGIN_UNKNOWN_USERNAME", "WARN", targetSystemCode, command.username().trim(),
                    "sys_user", command.username().trim(), "未知用户名尝试登录");
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }
        hmacSupport.verifyUserIntegrity(user);
        if (!"ACTIVE".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "账号已停用或已注销");
        }
        Instant now = Instant.now();
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) {
            loginAttemptSupport.recordSecurityEvent(
                    "LOGIN_REJECTED_LOCKED", "WARN", targetSystemCode, user.getSubject(),
                    "sys_user", String.valueOf(user.getId()), "锁定期内拒绝登录，解锁时间=" + user.getLockedUntil());
            throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "账号因连续密码错误处于锁定期，请稍后再试");
        }

        if (!passwordCryptoPort.matchesLoginPassword(command.password(), user.getPasswordHash())) {
            boolean locked = loginAttemptSupport.recordFailedAttemptAndResign(user.getId(), targetSystemCode);
            if (locked) {
                throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "连续 5 次密码错误，账号已锁定 15 分钟");
            }
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }

        loginAttemptSupport.clearFailedAttemptsOnSuccess(user, targetSystemCode);

        List<Long> chosenDirectRoles = selectAndValidateLoginActiveRoles(user.getId(), system, command.activeRoleIds());

        SessionEntity session = new SessionEntity();
        session.setUserId(user.getId());
        session.setSystemId(system.getId());
        session.setStatus("ACTIVE");
        session.setCreatedAt(now);
        session.setExpiresAt(now.plus(SESSION_DURATION));
        session = sessionRepo.saveAndFlush(session);

        for (Long roleId : chosenDirectRoles) {
            sessionActiveRoleRepo.save(new SessionActiveRoleEntity(session.getId(), roleId));
        }
        sessionActiveRoleRepo.flush();

        IssuedAccessToken issued = jwtTokenPort.issueToken(
                user.getSubject(), session.getId(), system.getCode(), user.getTokenVersion());
        return new LoginTokenResult(issued.accessToken(), "Bearer", issued.expiresInSeconds());
    }

    /**
     * 撤销当前登录会话并将当前 JWT 的 {@code jti} 写入持久化撤销表 {@code sys_token_revocation}。
     *
     * @param rawBearerToken 请求头携带的原始 Bearer 令牌
     */
    @Override
    @Transactional
    public void logoutCurrentSession(String rawBearerToken) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        VerifiedJwtClaims claims = extractVerifiedClaims(rawBearerToken);
        sessionRepo.findByIdForUpdate(actor.sessionId()).ifPresent(session -> {
            session.setStatus("REVOKED");
            sessionRepo.saveAndFlush(session);
        });
        if (!tokenRevocationRepo.existsByJti(claims.jti())) {
            TokenRevocationEntity rev = new TokenRevocationEntity();
            rev.setJti(claims.jti());
            rev.setSubject(actor.subject());
            rev.setCreatedAt(Instant.now());
            rev.setExpiresAt(claims.expiresAt());
            tokenRevocationRepo.saveAndFlush(rev);
        }
        loginAttemptSupport.recordSecurityEvent(
                "LOGOUT_SESSION_REVOKED", "INFO", actor.audienceSystemCode(), actor.subject(),
                "sys_token_revocation", claims.jti(), "用户主动退出当前会话 sessionId=" + actor.sessionId());
    }

    /**
     * 修改当前已认证用户本人密码，递增 {@code tokenVersion}、重签行 HMAC 并撤销该用户全部活动会话。
     *
     * @param command 本人改密命令
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_SELF_PASSWORD_CHANGE", objectType = "USER")
    public void changeMyPassword(ChangePasswordCommand command) {
        if (command == null) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "原密码与新密码不能为空");
        }
        PasswordComplexityPolicy.assertSelfChangePasswordPolicy(command.oldPassword(), command.newPassword());
        validateNewPasswordPolicy(command.newPassword());
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserEntity user = userRepo.findByIdForUpdate(actor.userId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "当前用户不存在"));
        hmacSupport.verifyUserIntegrity(user);
        if (!passwordCryptoPort.matchesLoginPassword(command.oldPassword(), user.getPasswordHash())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "原密码校验不通过");
        }
        long oldTokenVersion = user.getTokenVersion();
        user.setPasswordHash(passwordCryptoPort.hashNewPassword(command.newPassword()));
        user.setTokenVersion(oldTokenVersion + 1);
        user.setMustChangePassword(false);
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        int revokedCount = sessionRepo.revokeAllActiveByUserId(user.getId());
        auditRecorder.recordMutation(
                String.valueOf(user.getId()),
                "用户修改本人密码: " + user.getSubject(),
                Map.of("tokenVersion", oldTokenVersion),
                Map.of("tokenVersion", user.getTokenVersion(), "revokedSessions", revokedCount));
    }

    /**
     * 读取当前会话在受众业务系统的一致性身份与权限短码并集。
     *
     * @return 当前身份与有效权限列表
     */
    @Override
    @Transactional(readOnly = true)
    public CurrentIdentityResult getCurrentIdentity() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        Set<String> mergedPermissions = new LinkedHashSet<>(snapshot.effectiveUiCodes());
        mergedPermissions.addAll(snapshot.effectiveApiOperationIds());
        return new CurrentIdentityResult(
                snapshot.subject(),
                snapshot.effectiveRoleCodes(),
                List.copyOf(mergedPermissions));
    }

    /**
     * 返回当前会话在受众业务系统获准调用的全部后端 API {@code operationId} 列表。
     *
     * @return 当前会话有效 API 操作标识列表
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionListResult listCurrentApiPermissions() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        return new ApiPermissionListResult(snapshot.effectiveApiOperationIds());
    }

    /**
     * 判定当前会话是否获准调用指定后端 API {@code operationId}，并原样回显该标识。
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
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        boolean allowed = !snapshot.conflict() && snapshot.effectiveApiOperationIds().contains(operationId);
        return new ApiPermissionCheckResult(operationId, allowed);
    }

    /**
     * 判定当前会话是否拥有受众业务系统指定的有效 UI 菜单或按钮权限短码。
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
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        boolean allowed = !snapshot.conflict() && snapshot.effectiveUiCodes().contains(permissionCode);
        return new UiPermissionCheckResult(permissionCode, allowed);
    }

    /**
     * 查询当前会话在受众业务系统的可激活直接角色列表、当前已激活直接角色、动态会话约束提示及冲突状态。
     *
     * @return 当前会话激活角色与动态约束状态结果
     */
    @Override
    @Transactional(readOnly = true)
    public SessionActiveRolesResult getSessionActiveRoles() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        return toActiveRolesView(snapshot);
    }

    /**
     * 原子替换当前会话激活的直接指派角色子集。
     *
     * @param command 替换会话激活角色命令
     * @return 切换成功后的最新会话激活角色与有效权限状态
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SESSION_ACTIVE_ROLES_REPLACE", objectType = "SESSION")
    public SessionActiveRolesResult replaceSessionActiveRoles(ReplaceSessionActiveRolesCommand command) {
        if (command == null || command.roleIds() == null || command.version() < 0) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "roleIds 与会话预期 version 不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        SessionEntity session = sessionRepo.findByIdForUpdate(actor.sessionId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        if (!"ACTIVE".equals(session.getStatus()) || !session.getExpiresAt().isAfter(Instant.now())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期");
        }
        if (session.getVersion() != command.version()) {
            throw new BusinessException(
                    BusinessErrorCode.VERSION_CONFLICT,
                    "当前会话已被并发更新，预期 version=" + command.version() + "，实际=" + session.getVersion());
        }
        SystemEntity system = systemRepo.findById(session.getSystemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        if (!"ENABLED".equals(system.getStatus())) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，禁止切换会话角色");
        }

        Set<Long> requestedDirectIds = new LinkedHashSet<>(command.roleIds());
        validateReplacementSessionRoles(session.getUserId(), system, requestedDirectIds);

        List<Long> beforeActive = sessionActiveRoleRepo.findByIdSessionId(session.getId()).stream()
                .map(a -> a.getId().getRoleId())
                .sorted()
                .toList();

        session.setExpiresAt(session.getExpiresAt().plusMillis(1));
        session = sessionRepo.saveAndFlush(session);
        long updatedSessionId = session.getId();

        sessionActiveRoleRepo.deleteBySessionId(updatedSessionId);
        for (Long rid : requestedDirectIds) {
            sessionActiveRoleRepo.save(new SessionActiveRoleEntity(updatedSessionId, rid));
        }
        sessionActiveRoleRepo.flush();

        CachedSessionAuthzSnapshot refreshed = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                updatedSessionId, system.getCode());
        auditRecorder.recordMutation(
                String.valueOf(session.getId()),
                "切换会话激活角色 session=" + session.getId() + " system=" + system.getCode(),
                Map.of("activeRoleIds", beforeActive),
                Map.of("activeRoleIds", refreshed.activeDirectRoleIds(), "newSessionVersion", refreshed.sessionVersion()));
        return toActiveRolesView(refreshed);
    }

    /** 解析并校验登录请求中的唯一目标受众系统编码。 */
    public static String resolveSingleTargetSystemCode(String systemCode, List<String> systems) {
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

    /** 校验新密码满足 8–64 字符长度且 UTF-8 编码不超过 BCrypt 72 字节静默截断上限。 */
    public static void validateNewPasswordPolicy(String newPassword) {
        if (newPassword.length() < 8 || newPassword.length() > 64) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "新密码长度须在 8–64 字符之间");
        }
        int utf8Bytes = newPassword.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > 72) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "新密码 UTF-8 字节长度（" + utf8Bytes + "）不得超过 BCrypt 72 字节上限");
        }
    }

    /** 在登录阶段为用户选定并验证目标系统的初始激活直接角色集合。 */
    private List<Long> selectAndValidateLoginActiveRoles(
            long userId,
            SystemEntity system,
            List<Long> explicitActiveRoleIds) {
        Set<Long> enabledRoleIds = snapshotLoader.loadEnabledRoleIds();
        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();
        Map<Long, UiNodeSpec> uiNodes = snapshotLoader.loadSystemUiNodes(system.getId());
        Map<Long, Set<Long>> directGrants = hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId());
        Long loginRootId = findEnabledLoginRootId(uiNodes, system.getCode());

        List<Long> directAssignedEnabled = hmacSupport.loadVerifiedUserRoles(userId).stream()
                .map(UserRoleEntity::getRoleId)
                .filter(enabledRoleIds::contains)
                .sorted()
                .toList();

        Set<Long> activatableSet = new LinkedHashSet<>();
        for (Long rid : directAssignedEnabled) {
            Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(List.of(rid), enabledRoleIds, adj);
            if (!computeEffectiveUiForClosure(closure, directGrants, uiNodes).isEmpty()) {
                activatableSet.add(rid);
            }
        }

        Set<String> enabledSwitches = snapshotLoader.loadEnabledSwitchCategories(system.getId());
        List<ConstraintRuleSpec> systemRules = snapshotLoader.loadSystemConstraintSpecs(system);

        if (explicitActiveRoleIds != null) {
            if (explicitActiveRoleIds.isEmpty()) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "登录激活角色集合不能为空");
            }
            Set<Long> chosen = new LinkedHashSet<>(explicitActiveRoleIds);
            for (Long reqRole : chosen) {
                if (!activatableSet.contains(reqRole)) {
                    throw new BusinessException(
                            BusinessErrorCode.ROLE_NOT_ACTIVATABLE,
                            "角色 ID=" + reqRole + " 非当前用户直接指派的可激活角色（严禁跳过父角色直接激活继承子角色）");
                }
            }
            Set<Long> effectiveRoles = RbacDerivationAlgorithms.computeEnabledClosure(chosen, enabledRoleIds, adj);
            Set<Long> effUi = computeEffectiveUiForClosure(effectiveRoles, directGrants, uiNodes);
            if (!effUi.contains(loginRootId)) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "所选激活角色在目标系统不含顶层 LOGIN 根权限");
            }
            assertDynamicSessionCompliant(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, chosen, effectiveRoles);
            return List.copyOf(chosen);
        }

        if (activatableSet.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "当前用户在目标系统无任何可激活角色或 LOGIN 根权限");
        }
        Set<Long> fullEffective = RbacDerivationAlgorithms.computeEnabledClosure(activatableSet, enabledRoleIds, adj);
        Set<Long> fullUi = computeEffectiveUiForClosure(fullEffective, directGrants, uiNodes);
        if (fullUi.contains(loginRootId)
                && evaluateDynamicViolations(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, activatableSet, fullEffective).isEmpty()) {
            return List.copyOf(activatableSet);
        }

        for (Long singleRole : activatableSet) {
            Set<Long> singleSet = Set.of(singleRole);
            Set<Long> singleEff = RbacDerivationAlgorithms.computeEnabledClosure(singleSet, enabledRoleIds, adj);
            Set<Long> singleUi = computeEffectiveUiForClosure(singleEff, directGrants, uiNodes);
            if (singleUi.contains(loginRootId)
                    && evaluateDynamicViolations(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, singleSet, singleEff).isEmpty()) {
                return List.of(singleRole);
            }
        }
        List<Long> ordered = List.copyOf(activatableSet);
        for (int i = 0; i < ordered.size(); i++) {
            for (int j = i + 1; j < ordered.size(); j++) {
                Set<Long> pair = new LinkedHashSet<>(List.of(ordered.get(i), ordered.get(j)));
                Set<Long> pairEff = RbacDerivationAlgorithms.computeEnabledClosure(pair, enabledRoleIds, adj);
                if (computeEffectiveUiForClosure(pairEff, directGrants, uiNodes).contains(loginRootId)
                        && evaluateDynamicViolations(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, pair, pairEff).isEmpty()) {
                    return List.copyOf(pair);
                }
            }
        }

        if (!fullUi.contains(loginRootId)) {
            throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "当前用户在目标系统缺少顶层 LOGIN 根权限");
        }
        assertDynamicSessionCompliant(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, activatableSet, fullEffective);
        return List.copyOf(activatableSet);
    }

    /** 校验会话运行期切换的目标直接角色子集。 */
    private void validateReplacementSessionRoles(
            long userId,
            SystemEntity system,
            Set<Long> requestedDirectIds) {
        Set<Long> enabledRoleIds = snapshotLoader.loadEnabledRoleIds();
        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();
        Map<Long, UiNodeSpec> uiNodes = snapshotLoader.loadSystemUiNodes(system.getId());
        Map<Long, Set<Long>> directGrants = hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId());
        Long loginRootId = findEnabledLoginRootId(uiNodes, system.getCode());

        Set<Long> directAssignedEnabled = hmacSupport.loadVerifiedUserRoles(userId).stream()
                .map(UserRoleEntity::getRoleId)
                .filter(enabledRoleIds::contains)
                .collect(Collectors.toSet());
        Set<Long> activatableSet = new LinkedHashSet<>();
        for (Long rid : directAssignedEnabled) {
            Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(List.of(rid), enabledRoleIds, adj);
            if (!computeEffectiveUiForClosure(closure, directGrants, uiNodes).isEmpty()) {
                activatableSet.add(rid);
            }
        }

        for (Long reqId : requestedDirectIds) {
            if (!activatableSet.contains(reqId)) {
                throw new BusinessException(
                        BusinessErrorCode.ROLE_NOT_ACTIVATABLE,
                        "角色 ID=" + reqId + " 非当前用户在系统 " + system.getCode() + " 可激活的直接指派角色");
            }
        }

        Set<Long> effectiveRoles = RbacDerivationAlgorithms.computeEnabledClosure(requestedDirectIds, enabledRoleIds, adj);
        if (!requestedDirectIds.isEmpty()) {
            Set<Long> effUi = computeEffectiveUiForClosure(effectiveRoles, directGrants, uiNodes);
            if (!effUi.contains(loginRootId)) {
                throw new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING,
                        "非空激活角色集合在目标系统必须包含顶层 LOGIN 根菜单权限");
            }
        }

        Set<String> enabledSwitches = snapshotLoader.loadEnabledSwitchCategories(system.getId());
        List<ConstraintRuleSpec> systemRules = snapshotLoader.loadSystemConstraintSpecs(system);
        assertDynamicSessionCompliant(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, requestedDirectIds, effectiveRoles);
    }

    /** 调用约束评估引擎契约计算指定会话激活组合触发的动态约束违规明细列表。 */
    private List<ConstraintViolationDetail> evaluateDynamicViolations(
            String systemCode,
            Set<Long> enabledRoleIds,
            Set<String> enabledSwitches,
            List<ConstraintRuleSpec> rules,
            Set<Long> activeDirectRoles,
            Set<Long> effectiveRoles) {
        ConstraintEvaluationContext ctx = new ConstraintEvaluationContext(
                systemCode, enabledRoleIds, Map.of(), Map.of(), Map.of(), activeDirectRoles, effectiveRoles);
        return constraintRuleEngine.evaluateRules(
                enabledSwitches, rules, EnforcementPhase.DYNAMIC_SESSION, ctx);
    }

    /** 断言候选会话激活角色集合满足全部已开启的动态会话约束。 */
    private void assertDynamicSessionCompliant(
            String systemCode,
            Set<Long> enabledRoleIds,
            Set<String> enabledSwitches,
            List<ConstraintRuleSpec> rules,
            Set<Long> activeDirectRoles,
            Set<Long> effectiveRoles) {
        List<ConstraintViolationDetail> violations = evaluateDynamicViolations(
                systemCode, enabledRoleIds, enabledSwitches, rules, activeDirectRoles, effectiveRoles);
        if (!violations.isEmpty()) {
            ConstraintViolationDetail first = violations.get(0);
            throw new BusinessException(
                    BusinessErrorCode.SESSION_CONSTRAINT_VIOLATION,
                    first.messageZh(),
                    Map.of("ruleCode", first.ruleCode(), "ruleName", first.ruleName(), "scope", first.key().scope()));
        }
    }

    /** 计算给定角色闭包在目标系统合并并经父节点启用链裁剪后的有效 UI 资源 ID 集合。 */
    private static Set<Long> computeEffectiveUiForClosure(
            Set<Long> roleClosure,
            Map<Long, Set<Long>> directGrants,
            Map<Long, UiNodeSpec> uiNodes) {
        Set<Long> raw = new LinkedHashSet<>();
        for (Long rid : roleClosure) {
            raw.addAll(directGrants.getOrDefault(rid, Set.of()));
        }
        return RbacDerivationAlgorithms.computeEffectiveUiIds(raw, uiNodes);
    }

    /** 查找目标业务系统中处于启用态的顶层 {@code LOGIN} 根菜单节点 ID。 */
    private static Long findEnabledLoginRootId(Map<Long, UiNodeSpec> uiNodes, String systemCode) {
        return uiNodes.values().stream()
                .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                .map(UiNodeSpec::id)
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "目标系统 " + systemCode + " 顶层 LOGIN 根菜单未启用"));
    }

    /** 将缓存会话授权快照组装为激活角色视图。 */
    private SessionActiveRolesResult toActiveRolesView(CachedSessionAuthzSnapshot snapshot) {
        return snapshotLoader.assembleSessionActiveRolesView(
                snapshot.sessionId(),
                snapshot.sessionVersion(),
                snapshot.systemCode(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                snapshot.activatableDirectRoleIds(),
                snapshot.activeDirectRoleIds(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds());
    }

    /** 从 {@code Authorization: Bearer ...} 原始头部提取并验签 RS256 JWT 声明。 */
    private VerifiedJwtClaims extractVerifiedClaims(String rawBearerToken) {
        if (rawBearerToken == null || rawBearerToken.isBlank()) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "缺少 Bearer 访问令牌");
        }
        String raw = rawBearerToken.startsWith("Bearer ")
                ? rawBearerToken.substring("Bearer ".length()).trim()
                : rawBearerToken.trim();
        return jwtTokenPort.parseAndVerify(raw);
    }
}
