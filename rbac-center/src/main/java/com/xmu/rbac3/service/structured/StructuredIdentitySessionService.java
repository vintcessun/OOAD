package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext.MutationAuditPayload;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.TokenRevocationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式一（{@code structured} 事务脚本风格）：链路二统一认证、最小化 JWT 签发、本人改密、会话角色切换自救与高频权限自检实现。
 *
 * <p>职责特征：在结构化事务脚本方法内按 Fail-fast 顺序完成目标系统校验、用户行与关系行 HMAC 验签、BCrypt 72 字节边界守卫与 5 次失败锁定、
 * 直接角色激活子集选取、动态会话约束（DSD / DYNAMIC_CO / SESSION_ROLE_COUNT）多态校验以及会话状态读写。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured")
public class StructuredIdentitySessionService implements IdentitySessionUseCase {

    private static final Duration SESSION_DURATION = Duration.ofHours(2);

    private final SharedRbacPersistenceSupport support;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;
    private final PasswordCryptoPort passwordCryptoPort;
    private final JwtTokenPort jwtTokenPort;
    private final CurrentOperatorProvider operatorProvider;

    /**
     * 责任：注入结构化事务脚本所需的持久化底座、独立事务失败计数器、密码学端口、JWT 端口与当前操作者端口。
     *
     * <p>GRASP：控制器/事务协调者（Controller）。在 structured 范式下集中协调认证与会话生命周期步骤。
     */
    public StructuredIdentitySessionService(
            SharedRbacPersistenceSupport support,
            LoginAttemptPersistenceSupport loginAttemptSupport,
            PasswordCryptoPort passwordCryptoPort,
            JwtTokenPort jwtTokenPort,
            CurrentOperatorProvider operatorProvider) {
        this.support = support;
        this.loginAttemptSupport = loginAttemptSupport;
        this.passwordCryptoPort = passwordCryptoPort;
        this.jwtTokenPort = jwtTokenPort;
        this.operatorProvider = operatorProvider;
    }

    /**
     * 责任：执行按目标系统统一登录，校验 BCrypt 口令、三表 HMAC、5 次失败锁定、直接角色激活与动态会话约束，签发不含权限码的 RS256 JWT。
     *
     * <p>GRASP：纯虚构与保护变化（Pure Fabrication &amp; Protected Variations）。先做零 I/O 入参快检，再委托独立密码学与策略注册表执行校验。
     */
    @Override
    @Transactional
    public LoginTokenResult login(LoginCommand command) {
        if (command == null
                || command.username() == null || command.username().isBlank()
                || command.password() == null || command.password().isEmpty()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "用户名与密码不能为空");
        }
        String targetSystemCode = resolveSingleTargetSystemCode(command.systemCode(), command.systems());

        SystemEntity system = support.systemRepo().findByCode(targetSystemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在: " + targetSystemCode));
        if (!"ENABLED".equals(system.getStatus())) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，暂停新登录");
        }

        UserEntity user = support.userRepo().findByUsername(command.username().trim()).orElse(null);
        if (user == null) {
            loginAttemptSupport.recordSecurityEvent(
                    "LOGIN_UNKNOWN_USERNAME", "WARN", targetSystemCode, command.username().trim(),
                    "sys_user", command.username().trim(), "未知用户名尝试登录");
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }
        support.verifyUserIntegrity(user);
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
        session = support.sessionRepo().saveAndFlush(session);

        for (Long roleId : chosenDirectRoles) {
            support.sessionActiveRoleRepo().save(new SessionActiveRoleEntity(session.getId(), roleId));
        }
        support.sessionActiveRoleRepo().flush();

        IssuedAccessToken issued = jwtTokenPort.issueToken(
                user.getSubject(), session.getId(), system.getCode(), user.getTokenVersion());
        return new LoginTokenResult(issued.accessToken(), "Bearer", issued.expiresInSeconds());
    }

    /**
     * 责任：撤销当前登录会话并将当前 JWT 的 {@code jti} 写入持久化撤销表 {@code sys_token_revocation}。
     *
     * <p>GRASP：信息专家（Information Expert）。精确按当前会话与令牌 {@code jti} 撤销，绝不误伤用户在其他浏览器或其他系统的独立会话。
     */
    @Override
    @Transactional
    public void logoutCurrentSession(String rawBearerToken) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        VerifiedJwtClaims claims = extractVerifiedClaims(rawBearerToken);
        support.sessionRepo().findByIdForUpdate(actor.sessionId()).ifPresent(session -> {
            session.setStatus("REVOKED");
            support.sessionRepo().saveAndFlush(session);
        });
        if (!support.tokenRevocationRepo().existsByJti(claims.jti())) {
            TokenRevocationEntity rev = new TokenRevocationEntity();
            rev.setJti(claims.jti());
            rev.setSubject(actor.subject());
            rev.setCreatedAt(Instant.now());
            rev.setExpiresAt(claims.expiresAt());
            support.tokenRevocationRepo().saveAndFlush(rev);
        }
        loginAttemptSupport.recordSecurityEvent(
                "LOGOUT_SESSION_REVOKED", "INFO", actor.audienceSystemCode(), actor.subject(),
                "sys_token_revocation", claims.jti(), "用户主动退出当前会话 sessionId=" + actor.sessionId());
    }

    /**
     * 责任：修改当前已认证用户本人密码（强制校验 8–64 字符且 UTF-8 {@code <= 72} 字节），递增 {@code tokenVersion}、重签行 HMAC 并撤销全部活动会话。
     *
     * <p>GRASP：信息专家（Information Expert）。口令变更同步推进 {@code tokenVersion}，令跨系统存量令牌与作用域 Redis 快照立即自然失效。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_SELF_PASSWORD_CHANGE", objectType = "USER", checkLastAdmin = false)
    public void changeMyPassword(ChangePasswordCommand command) {
        if (command == null || command.oldPassword() == null || command.oldPassword().isEmpty()
                || command.newPassword() == null || command.newPassword().isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "原密码与新密码不能为空");
        }
        validateNewPasswordPolicy(command.newPassword());
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserEntity user = support.userRepo().findByIdForUpdate(actor.userId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "当前用户不存在"));
        support.verifyUserIntegrity(user);
        if (!passwordCryptoPort.matchesLoginPassword(command.oldPassword(), user.getPasswordHash())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "原密码校验不通过");
        }
        long oldTokenVersion = user.getTokenVersion();
        user.setPasswordHash(passwordCryptoPort.hashNewPassword(command.newPassword()));
        user.setTokenVersion(oldTokenVersion + 1);
        user.setMustChangePassword(false);
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        support.resignUserRow(user);
        support.userRepo().saveAndFlush(user);
        int revokedCount = support.sessionRepo().revokeAllActiveByUserId(user.getId());
        GrantMutationContext.record(
                String.valueOf(user.getId()),
                "用户修改本人密码: " + user.getSubject(),
                Map.of("tokenVersion", oldTokenVersion),
                Map.of("tokenVersion", user.getTokenVersion(), "revokedSessions", revokedCount));
    }

    /**
     * 责任：读取当前会话在受众系统的一致性身份与权限短码并集（{@code EffectiveUI U EffectiveAPI}），对齐 {@code course-project-mgt} {@code GET /auth/me}。
     *
     * <p>GRASP：信息专家（Information Expert）。直接复用作用域版本化 Redis 快照，处于动态冲突或空激活集时安全返回真实 {@code subject} 与空权限列表。
     */
    @Override
    @Transactional(readOnly = true)
    public CurrentIdentityResult getCurrentIdentity() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = support.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        Set<String> mergedPermissions = new LinkedHashSet<>(snapshot.effectiveUiCodes());
        mergedPermissions.addAll(snapshot.effectiveApiOperationIds());
        return new CurrentIdentityResult(
                snapshot.subject(),
                snapshot.effectiveRoleCodes(),
                List.copyOf(mergedPermissions));
    }

    /**
     * 责任：返回当前会话在受众系统获准调用的全部后端 API {@code operationId} 列表。
     *
     * <p>GRASP：信息专家（Information Expert）。基于同一作用域快照输出推导后的 API 操作标识集合。
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionListResult listCurrentApiPermissions() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = support.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        return new ApiPermissionListResult(snapshot.effectiveApiOperationIds());
    }

    /**
     * 责任：判定当前会话是否拥有指定后端 API {@code operationId}，并原样回显 {@code operationId} 字段。
     *
     * <p>GRASP：信息专家（Information Expert）。字节级对齐上游 {@code IdentityApiPermissionResponse(operationId, allowed)}。
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionCheckResult checkCurrentApiPermission(String operationId) {
        if (operationId == null || operationId.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "operationId 不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = support.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        boolean allowed = !snapshot.conflict() && snapshot.effectiveApiOperationIds().contains(operationId);
        return new ApiPermissionCheckResult(operationId, allowed);
    }

    /**
     * 责任：判定当前会话是否拥有目标系统指定的有效 UI 菜单/按钮权限短码。
     *
     * <p>GRASP：信息专家（Information Expert）。仅在目标系统自身有效 UI 集合中判定，跨系统严格隔离。
     */
    @Override
    @Transactional(readOnly = true)
    public UiPermissionCheckResult checkCurrentUiPermission(String permissionCode) {
        if (permissionCode == null || permissionCode.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "permission 不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = support.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        boolean allowed = !snapshot.conflict() && snapshot.effectiveUiCodes().contains(permissionCode);
        return new UiPermissionCheckResult(permissionCode, allowed);
    }

    /**
     * 责任：查询当前会话可激活直接角色列表、当前已激活直接角色、动态会话约束提示及冲突状态（{@code SES-01}）。
     *
     * <p>GRASP：信息专家（Information Expert）。为前端会话角色切换抽屉与 {@code 403 SESSION_ROLE_CONFLICT} 在线自救弹窗提供完整决策数据。
     */
    @Override
    @Transactional(readOnly = true)
    public SessionActiveRolesResult getSessionActiveRoles() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = support.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        return buildSessionActiveRolesView(snapshot);
    }

    /**
     * 责任：原子替换当前会话激活的直接指派角色子集（允许从 {@code SESSION_ROLE_CONFLICT} 在线恢复，无需重新签发 JWT）。
     *
     * <p>GRASP：控制器与多态（Controller &amp; Polymorphism）。锁定会话行并校验乐观锁 {@code version}，拒绝激活未直接指派的继承子角色，
     * 通过 {@code ConstraintEvaluatorRegistry} 执行动态会话约束多态校验，并推进 {@code session.version} 使作用域缓存键平滑切换。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SESSION_ACTIVE_ROLES_REPLACE", objectType = "SESSION", checkLastAdmin = false)
    public SessionActiveRolesResult replaceSessionActiveRoles(ReplaceSessionActiveRolesCommand command) {
        if (command == null || command.roleIds() == null || command.version() < 0) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "roleIds 与会话预期 version 不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        SessionEntity session = support.sessionRepo().findByIdForUpdate(actor.sessionId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        if (!"ACTIVE".equals(session.getStatus()) || !session.getExpiresAt().isAfter(Instant.now())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期");
        }
        if (session.getVersion() != command.version()) {
            throw new BusinessException(
                    BusinessErrorCode.VERSION_CONFLICT,
                    "当前会话已被并发更新，预期 version=" + command.version() + "，实际=" + session.getVersion());
        }
        SystemEntity system = support.systemRepo().findById(session.getSystemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        if (!"ENABLED".equals(system.getStatus())) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，禁止切换会话角色");
        }

        Set<Long> requestedDirectIds = new LinkedHashSet<>(command.roleIds());
        validateReplacementSessionRoles(session.getUserId(), system, requestedDirectIds);

        List<Long> beforeActive = support.sessionActiveRoleRepo().findByIdSessionId(session.getId()).stream()
                .map(a -> a.getId().getRoleId())
                .sorted()
                .toList();

        // 先推进 session 行 @Version，再执行带 clearAutomatically=true 的批量清理与新激活角色插入
        session.setExpiresAt(session.getExpiresAt().plusMillis(1));
        session = support.sessionRepo().saveAndFlush(session);
        long updatedSessionId = session.getId();

        support.sessionActiveRoleRepo().deleteBySessionId(updatedSessionId);
        for (Long rid : requestedDirectIds) {
            support.sessionActiveRoleRepo().save(new SessionActiveRoleEntity(updatedSessionId, rid));
        }
        support.sessionActiveRoleRepo().flush();

        CachedSessionAuthzSnapshot refreshed = support.loadOrComputeSessionSnapshot(updatedSessionId, system.getCode());
        GrantMutationContext.record(
                String.valueOf(session.getId()),
                "切换会话激活角色 session=" + session.getId() + " system=" + system.getCode(),
                Map.of("activeRoleIds", beforeActive),
                Map.of("activeRoleIds", refreshed.activeDirectRoleIds(), "newSessionVersion", refreshed.sessionVersion()));
        return buildSessionActiveRolesView(refreshed);
    }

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

    private List<Long> selectAndValidateLoginActiveRoles(
            long userId,
            SystemEntity system,
            List<Long> explicitActiveRoleIds) {
        Set<Long> enabledRoleIds = support.roleRepo().findAllByOrderByIdAsc().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = support.loadGlobalAdjacency();
        Map<Long, UiNodeSpec> uiNodes = support.loadSystemUiNodes(system.getId());
        Map<Long, Set<Long>> directGrants = support.loadVerifiedDirectGrantsBySystem(system.getId());
        Long loginRootId = findEnabledLoginRootId(uiNodes, system.getCode());

        List<Long> directAssignedEnabled = support.loadVerifiedUserRoles(userId).stream()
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

        Set<String> enabledSwitches = support.loadEnabledSwitchCategories(system.getId());
        List<ConstraintRuleSpec> systemRules = support.loadSystemConstraintSpecs(system);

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
        // 默认优先尝试激活全部 R_activatable(u, S)
        Set<Long> fullEffective = RbacDerivationAlgorithms.computeEnabledClosure(activatableSet, enabledRoleIds, adj);
        Set<Long> fullUi = computeEffectiveUiForClosure(fullEffective, directGrants, uiNodes);
        if (fullUi.contains(loginRootId)
                && evaluateDynamicViolations(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, activatableSet, fullEffective).isEmpty()) {
            return List.copyOf(activatableSet);
        }

        // 若全集存在 DSD / SESSION_ROLE_COUNT 等动态冲突，按确定性升序寻找满足 LOGIN 根与全部动态约束的默认合法子集
        for (Long singleRole : activatableSet) {
            Set<Long> singleSet = Set.of(singleRole);
            Set<Long> singleEff = RbacDerivationAlgorithms.computeEnabledClosure(singleSet, enabledRoleIds, adj);
            Set<Long> singleUi = computeEffectiveUiForClosure(singleEff, directGrants, uiNodes);
            if (singleUi.contains(loginRootId)
                    && evaluateDynamicViolations(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, singleSet, singleEff).isEmpty()) {
                return List.of(singleRole);
            }
        }
        // 若存在 DYNAMIC_CO 共现要求多个角色同时激活，尝试两两组合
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

    private void validateReplacementSessionRoles(
            long userId,
            SystemEntity system,
            Set<Long> requestedDirectIds) {
        Set<Long> enabledRoleIds = support.roleRepo().findAllByOrderByIdAsc().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = support.loadGlobalAdjacency();
        Map<Long, UiNodeSpec> uiNodes = support.loadSystemUiNodes(system.getId());
        Map<Long, Set<Long>> directGrants = support.loadVerifiedDirectGrantsBySystem(system.getId());
        Long loginRootId = findEnabledLoginRootId(uiNodes, system.getCode());

        Set<Long> directAssignedEnabled = support.loadVerifiedUserRoles(userId).stream()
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

        Set<String> enabledSwitches = support.loadEnabledSwitchCategories(system.getId());
        List<ConstraintRuleSpec> systemRules = support.loadSystemConstraintSpecs(system);
        assertDynamicSessionCompliant(system.getCode(), enabledRoleIds, enabledSwitches, systemRules, requestedDirectIds, effectiveRoles);
    }

    private List<ConstraintViolationDetail> evaluateDynamicViolations(
            String systemCode,
            Set<Long> enabledRoleIds,
            Set<String> enabledSwitches,
            List<ConstraintRuleSpec> rules,
            Set<Long> activeDirectRoles,
            Set<Long> effectiveRoles) {
        ConstraintEvaluationContext ctx = new ConstraintEvaluationContext(
                systemCode, enabledRoleIds, Map.of(), Map.of(), Map.of(), activeDirectRoles, effectiveRoles);
        return support.constraintEvaluatorRegistry().evaluateRules(
                enabledSwitches, rules, EnforcementPhase.DYNAMIC_SESSION, ctx);
    }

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

    private static Long findEnabledLoginRootId(Map<Long, UiNodeSpec> uiNodes, String systemCode) {
        return uiNodes.values().stream()
                .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                .map(UiNodeSpec::id)
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "目标系统 " + systemCode + " 顶层 LOGIN 根菜单未启用"));
    }

    private SessionActiveRolesResult buildSessionActiveRolesView(CachedSessionAuthzSnapshot snapshot) {
        Map<Long, RoleEntity> rolesById = support.roleRepo().findAllByOrderByIdAsc().stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> r, (a, b) -> a, LinkedHashMap::new));
        List<ActivatableRoleItem> activatableItems = snapshot.activatableDirectRoleIds().stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(r -> new ActivatableRoleItem(r.getId(), r.getCode(), r.getName()))
                .toList();

        SystemEntity system = support.systemRepo().findByCode(snapshot.systemCode())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "系统不存在"));
        Set<String> enabledSwitches = support.loadEnabledSwitchCategories(system.getId());
        List<DynamicConstraintHint> dynamicHints = new ArrayList<>();
        for (ConstraintRuleSpec spec : support.loadSystemConstraintSpecs(system)) {
            if (!spec.enabled() || !enabledSwitches.contains(spec.key().switchCategory())) {
                continue;
            }
            if ("DSD".equals(spec.scope()) || "DYNAMIC_CO".equals(spec.scope()) || "SESSION_ROLE_COUNT".equals(spec.scope())) {
                List<Long> relatedRoles = new ArrayList<>();
                if (spec.antecedentRoleId() != null) relatedRoles.add(spec.antecedentRoleId());
                relatedRoles.addAll(spec.memberRoleIds());
                relatedRoles.addAll(spec.consequentRoleIds());
                dynamicHints.add(new DynamicConstraintHint(
                        spec.code(), spec.name(), spec.scope(), spec.minCount(), spec.maxCount(), List.copyOf(relatedRoles)));
            }
        }
        Set<String> mergedPerms = new LinkedHashSet<>(snapshot.effectiveUiCodes());
        mergedPerms.addAll(snapshot.effectiveApiOperationIds());
        return new SessionActiveRolesResult(
                snapshot.sessionId(),
                snapshot.sessionVersion(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                activatableItems,
                snapshot.activeDirectRoleIds(),
                List.copyOf(dynamicHints),
                List.copyOf(mergedPerms));
    }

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
