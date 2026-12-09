package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter.CachedSessionAuthzSnapshot;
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
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式一（{@code structured} 事务脚本风格）：统一认证、最小化 JWT 签发、本人改密、会话角色切换自救与高频权限自检服务。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured")
public class StructuredIdentitySessionService implements IdentitySessionUseCase {

    private static final Duration SESSION_DURATION = Duration.ofHours(2);

    private final SystemJpaRepository systemRepo;
    private final UserJpaRepository userRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;
    private final ConstraintEvaluatorRegistry constraintEvaluatorRegistry;
    private final PasswordCryptoPort passwordCryptoPort;
    private final JwtTokenPort jwtTokenPort;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配结构化认证与会话事务脚本所需的 5 个表仓储、行级验签与快照加载组件、密码学/JWT 端口及显式审计端口。
     *
     * <p>职责：聚焦身份认证、会话激活角色管理与令牌生命周期所需的明确依赖，不再注入包含全部 20 个仓储的宽泛底座。
     * <p>GRASP：控制器（Controller）。在事务脚本范式下按清晰步骤编排认证锁定、动态约束核验与会话持久化。
     *
     * @param systemRepo                  业务系统表仓储
     * @param userRepo                    用户表仓储
     * @param sessionRepo                 会话表仓储
     * @param sessionActiveRoleRepo       会话当前激活直接角色表仓储
     * @param tokenRevocationRepo         令牌撤销表仓储
     * @param hmacSupport                 三表 HMAC 验签与重签组件
     * @param snapshotLoader              作用域会话快照加载组件
     * @param loginAttemptSupport         独立事务登录失败锁定记录器
     * @param constraintEvaluatorRegistry 动态会话约束评估器注册表
     * @param passwordCryptoPort          BCrypt 口令哈希与比对端口
     * @param jwtTokenPort                RS256 JWT 签发与验签端口
     * @param operatorProvider            当前操作者提供方
     * @param auditRecorder               显式业务变更审计登记端口
     */
    public StructuredIdentitySessionService(
            SystemJpaRepository systemRepo,
            UserJpaRepository userRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            TokenRevocationJpaRepository tokenRevocationRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            LoginAttemptPersistenceSupport loginAttemptSupport,
            ConstraintEvaluatorRegistry constraintEvaluatorRegistry,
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
        this.loginAttemptSupport = loginAttemptSupport;
        this.constraintEvaluatorRegistry = constraintEvaluatorRegistry;
        this.passwordCryptoPort = passwordCryptoPort;
        this.jwtTokenPort = jwtTokenPort;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 执行面向单个目标业务系统的统一登录，完成口令校验、三表 HMAC 验签、5 次失败锁定、直接角色激活选取与最小化 RS256 JWT 签发。
     *
     * <p>职责：在入口执行零 I/O 参数快检后，校验目标系统启用态、用户行完整性、锁定状态及 BCrypt 口令，选定满足顶层 {@code LOGIN}
     * 根菜单与动态会话约束的初始直接角色集，创建会话并签发不含具体权限码的 JWT。
     * <p>GRASP：控制器（Controller）与保护变化（Protected Variations）。将密码学细节与动态约束评估分别委托给专用端口与策略注册表。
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
     * <p>职责：仅撤销当前请求绑定的单个会话与令牌，不影响同一用户在其他浏览器或其他业务系统的独立会话。
     * <p>GRASP：信息专家（Information Expert）。依据当前会话 ID 与令牌唯一 {@code jti} 执行精准单会话登出。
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
     * 修改当前已认证用户本人密码（强制校验 8–64 字符且 UTF-8 {@code <= 72} 字节），递增 {@code tokenVersion}、重签行 HMAC 并撤销该用户全部活动会话。
     *
     * <p>职责：验证旧口令、防止 BCrypt 72 字节截断碰撞、推进令牌世代使存量令牌与作用域缓存自然失效，并通过显式端口登记改密审计。
     * <p>GRASP：控制器（Controller）与信息专家（Information Expert）。同步维护口令哈希、令牌世代、行签名与存量会话状态的一致性。
     *
     * @param command 本人改密命令
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_SELF_PASSWORD_CHANGE", objectType = "USER")
    public void changeMyPassword(ChangePasswordCommand command) {
        if (command == null || command.oldPassword() == null || command.oldPassword().isEmpty()
                || command.newPassword() == null || command.newPassword().isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "原密码与新密码不能为空");
        }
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
     * 读取当前会话在受众业务系统的一致性身份与权限短码并集（{@code EffectiveUI U EffectiveAPI}），对齐 {@code GET /auth/me}。
     *
     * <p>职责：从作用域版本化快照返回当前主体、有效角色编码及合并后的有效权限集合。
     * <p>GRASP：信息专家（Information Expert）。当会话处于动态约束冲突或空激活集时安全返回真实 {@code subject} 与空权限列表。
     *
     * @return 当前身份与有效权限列表
     */
    @Override
    @Transactional(readOnly = true)
    public CurrentIdentityResult getCurrentIdentity() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = snapshotLoader.loadOrComputeSessionSnapshot(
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
     * <p>职责：基于当前会话快照输出经 {@code UI <-> API} 映射推导出的有效 API 操作标识列表。
     * <p>GRASP：信息专家（Information Expert）。直接读取一致性会话快照中的推导 API 集合。
     *
     * @return 当前会话有效 API 操作标识列表
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionListResult listCurrentApiPermissions() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = snapshotLoader.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        return new ApiPermissionListResult(snapshot.effectiveApiOperationIds());
    }

    /**
     * 判定当前会话是否获准调用指定后端 API {@code operationId}，并原样回显该标识。
     *
     * <p>职责：对空白参数快速返回 400，冲突会话一律返回 {@code allowed = false}，保持默认拒绝（Fail-closed）。
     * <p>GRASP：信息专家（Information Expert）。在当前会话受众快照内执行常数时间包含判定。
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
        CachedSessionAuthzSnapshot snapshot = snapshotLoader.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        boolean allowed = !snapshot.conflict() && snapshot.effectiveApiOperationIds().contains(operationId);
        return new ApiPermissionCheckResult(operationId, allowed);
    }

    /**
     * 判定当前会话是否拥有受众业务系统指定的有效 UI 菜单或按钮权限短码。
     *
     * <p>职责：严格限制在当前令牌绑定的受众系统有效 UI 短码集合中判定，杜绝跨系统越权命中。
     * <p>GRASP：信息专家（Information Expert）。依据当前会话有效 UI 列表完成判定。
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
        CachedSessionAuthzSnapshot snapshot = snapshotLoader.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        boolean allowed = !snapshot.conflict() && snapshot.effectiveUiCodes().contains(permissionCode);
        return new UiPermissionCheckResult(permissionCode, allowed);
    }

    /**
     * 查询当前会话在受众业务系统的可激活直接角色列表、当前已激活直接角色、动态会话约束提示及冲突状态（{@code SES-01}）。
     *
     * <p>职责：为前端会话角色切换面板与 {@code 403 SESSION_ROLE_CONFLICT} 在线自救弹窗提供完整决策数据。
     * <p>GRASP：间接（Indirection）。复用快照加载器组装会话激活角色与动态规则提示视图。
     *
     * @return 当前会话激活角色与动态约束状态结果
     */
    @Override
    @Transactional(readOnly = true)
    public SessionActiveRolesResult getSessionActiveRoles() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = snapshotLoader.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        return toActiveRolesView(snapshot);
    }

    /**
     * 原子替换当前会话激活的直接指派角色子集（支持从 {@code SESSION_ROLE_CONFLICT} 在线恢复，无需重新签发 JWT）。
     *
     * <p>职责：加悲观锁读取会话并核对乐观锁 {@code version}，拒绝跳过父角色直接激活继承子角色，
     * 校验非空激活集的 {@code LOGIN} 根权限与动态会话约束，推进会话版本后落库新激活集并显式登记审计。
     * <p>GRASP：控制器（Controller）与多态（Polymorphism）。通过 {@link ConstraintEvaluatorRegistry} 多态校验动态会话约束。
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

        CachedSessionAuthzSnapshot refreshed = snapshotLoader.loadOrComputeSessionSnapshot(updatedSessionId, system.getCode());
        auditRecorder.recordMutation(
                String.valueOf(session.getId()),
                "切换会话激活角色 session=" + session.getId() + " system=" + system.getCode(),
                Map.of("activeRoleIds", beforeActive),
                Map.of("activeRoleIds", refreshed.activeDirectRoleIds(), "newSessionVersion", refreshed.sessionVersion()));
        return toActiveRolesView(refreshed);
    }

    /**
     * 解析并校验登录请求中的唯一目标受众系统编码（兼容 {@code systemCode} 与上游单元素 {@code systems} 数组）。
     *
     * <p>职责：强制单次会话令牌只绑定单一受众系统，拒绝空系统或多系统混登请求。
     *
     * @param systemCode 显式单系统编码字段
     * @param systems    兼容上游客户端的单元素系统编码列表
     * @return 去空白后的唯一目标系统编码
     */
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

    /**
     * 校验新密码满足 8–64 字符长度且 UTF-8 编码不超过 BCrypt 72 字节静默截断上限。
     *
     * <p>职责：在进入 BCrypt 哈希前执行零 I/O 口令边界快检。
     *
     * @param newPassword 待设置的新口令明文
     */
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

    /**
     * 在登录阶段为用户选定并验证目标系统的初始激活直接角色集合（支持显式指定或遇到 DSD 时自动回退至首个合法无冲突子集）。
     *
     * <p>职责：确保所选角色均为该用户直接指派的可激活角色、覆盖顶层 {@code LOGIN} 根菜单且通过全部动态会话约束。
     *
     * @param userId                登录用户主键 ID
     * @param system                目标业务系统实体
     * @param explicitActiveRoleIds 客户端可选指定的初始激活角色列表
     * @return 经校验合法的初始直接激活角色 ID 列表
     */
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

    /**
     * 校验会话运行期切换的目标直接角色子集（允许空集安全降权，非空集合必须属于可激活直接角色、含 {@code LOGIN} 根且满足动态约束）。
     *
     * <p>职责：守护会话角色切换的核心业务不变量。
     *
     * @param userId             当前会话所属用户 ID
     * @param system             当前会话绑定的业务系统实体
     * @param requestedDirectIds 请求切换的目标直接角色集合
     */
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

    /**
     * 调用多态约束注册表计算指定会话激活组合触发的动态约束违规明细列表。
     *
     * <p>职责：组装动态评估上下文并执行 {@link EnforcementPhase#DYNAMIC_SESSION} 评估。
     *
     * @param systemCode        业务系统编码
     * @param enabledRoleIds    全局启用角色集合
     * @param enabledSwitches   系统已开启约束开关集合
     * @param rules             系统约束规则规约列表
     * @param activeDirectRoles 候选直接激活角色集合
     * @param effectiveRoles    候选有效角色闭包
     * @return 违规明细列表（合规时为空列表）
     */
    private List<ConstraintViolationDetail> evaluateDynamicViolations(
            String systemCode,
            Set<Long> enabledRoleIds,
            Set<String> enabledSwitches,
            List<ConstraintRuleSpec> rules,
            Set<Long> activeDirectRoles,
            Set<Long> effectiveRoles) {
        ConstraintEvaluationContext ctx = new ConstraintEvaluationContext(
                systemCode, enabledRoleIds, Map.of(), Map.of(), Map.of(), activeDirectRoles, effectiveRoles);
        return constraintEvaluatorRegistry.evaluateRules(
                enabledSwitches, rules, EnforcementPhase.DYNAMIC_SESSION, ctx);
    }

    /**
     * 断言候选会话激活角色集合满足全部已开启的动态会话约束，否则抛出 {@code 409 SESSION_CONSTRAINT_VIOLATION}。
     *
     * <p>职责：将首条动态约束违规转换为携带规则编码、中文名称与作用域的业务异常。
     *
     * @param systemCode        业务系统编码
     * @param enabledRoleIds    全局启用角色集合
     * @param enabledSwitches   系统已开启约束开关集合
     * @param rules             系统约束规则规约列表
     * @param activeDirectRoles 候选直接激活角色集合
     * @param effectiveRoles    候选有效角色闭包
     */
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

    /**
     * 计算给定角色闭包在目标系统合并并经父节点启用链裁剪后的有效 UI 资源 ID 集合。
     *
     * <p>职责：汇总闭包内各角色直接授权并执行树祖先链可达性过滤。
     *
     * @param roleClosure  有效角色闭包
     * @param directGrants 系统角色直接 UI 授权映射
     * @param uiNodes      系统 UI 节点树
     * @return 有效 UI 资源 ID 集合
     */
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

    /**
     * 查找目标业务系统中处于启用态的顶层 {@code LOGIN} 根菜单节点 ID，缺失时抛出 {@code LOGIN_ROOT_PERMISSION_MISSING}。
     *
     * <p>职责：校验系统顶层登录准入根节点可用。
     *
     * @param uiNodes    系统 UI 节点映射
     * @param systemCode 系统编码
     * @return 顶层 {@code LOGIN} 根菜单主键 ID
     */
    private static Long findEnabledLoginRootId(Map<Long, UiNodeSpec> uiNodes, String systemCode) {
        return uiNodes.values().stream()
                .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                .map(UiNodeSpec::id)
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "目标系统 " + systemCode + " 顶层 LOGIN 根菜单未启用"));
    }

    /**
     * 将缓存会话授权快照委托给快照加载器组装为 {@link SessionActiveRolesResult}。
     *
     * <p>职责：桥接会话快照字段与统一的激活角色视图构建方法。
     *
     * @param snapshot 会话一致性授权快照
     * @return 会话激活角色与动态约束状态结果
     */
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

    /**
     * 从 {@code Authorization: Bearer ...} 原始头部提取并验签 RS256 JWT 声明。
     *
     * <p>职责：剥离 {@code Bearer } 前缀并委托 {@link JwtTokenPort} 完成签名与过期核验。
     *
     * @param rawBearerToken 请求头携带的原始令牌文本
     * @return 已验签的 JWT 声明对象
     */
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
