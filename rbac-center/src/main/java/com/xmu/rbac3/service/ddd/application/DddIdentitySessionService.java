package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.service.ddd.domain.DddUserAccountRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository;
import com.xmu.rbac3.service.ddd.domain.SessionIdentityProjection;
import com.xmu.rbac3.service.ddd.domain.SystemSessionPolicyContext;
import com.xmu.rbac3.service.ddd.domain.UserAccountAggregate;
import com.xmu.rbac3.service.ddd.domain.UserSessionAggregate;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：统一认证、本人改密、会话激活角色切换与权限自检应用服务。
 *
 * <p>职责特征：应用层仅负责事务边界、经按聚合拆分的 {@link DddUserAccountRepository} 与 {@link DddUserSessionRepository} 加载/保存领域对象，
 * 锁定校验、口令世代演进、直接角色激活与乐观锁核对全部委托给 {@code service.ddd.domain} 纯净领域对象执行。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
public class DddIdentitySessionService implements IdentitySessionUseCase {

    private static final Duration SESSION_DURATION = Duration.ofHours(2);

    private final DddUserAccountRepository accountRepository;
    private final DddUserSessionRepository sessionRepository;
    private final PasswordCryptoPort passwordCryptoPort;
    private final JwtTokenPort jwtTokenPort;
    private final ConstraintEvaluatorRegistry constraintEvaluatorRegistry;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配按聚合隔离的账号仓储与会话仓储、密码学/令牌端口、约束策略注册表、当前操作者提供方与显式审计端口。
     *
     * <p>职责：仅依赖身份认证和会话管理所需的窄端口，不耦合组织部门目录查询能力。
     * <p>GRASP：控制器（Controller）与低耦合（Low Coupling）。应用服务只依赖领域接口与公共端口，不触碰任何 JPA 实体。
     *
     * @param accountRepository           DDD 用户账号领域仓储
     * @param sessionRepository           DDD 用户会话领域仓储
     * @param passwordCryptoPort          口令哈希与比对端口
     * @param jwtTokenPort                RS256 JWT 签发与验签端口
     * @param constraintEvaluatorRegistry 多态约束评估器注册表
     * @param operatorProvider            当前操作者提供方
     * @param auditRecorder               显式业务变更审计登记端口
     */
    public DddIdentitySessionService(
            DddUserAccountRepository accountRepository,
            DddUserSessionRepository sessionRepository,
            PasswordCryptoPort passwordCryptoPort,
            JwtTokenPort jwtTokenPort,
            ConstraintEvaluatorRegistry constraintEvaluatorRegistry,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.accountRepository = accountRepository;
        this.sessionRepository = sessionRepository;
        this.passwordCryptoPort = passwordCryptoPort;
        this.jwtTokenPort = jwtTokenPort;
        this.constraintEvaluatorRegistry = constraintEvaluatorRegistry;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 编排统一身份登录用例：解析唯一目标系统、加载账号聚合与系统会话策略、执行领域准入与角色激活选取，并签发最小化 RS256 JWT。
     *
     * <p>职责：应用层仅编排聚合交互与跨事务失败计数通知，业务判断由 {@link UserAccountAggregate} 与 {@link SystemSessionPolicyContext} 完成。
     * <p>GRASP：控制器（Controller）。保持应用层薄编排，避免把领域准入和选角规则写成事务脚本。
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
                user.directAssignedRoleIds(), command.activeRoleIds(), constraintEvaluatorRegistry);

        long sessionId = accountRepository.createActiveSession(
                user.id(), policyCtx.systemId(), initialActiveRoles, now.plus(SESSION_DURATION));
        IssuedAccessToken issued = jwtTokenPort.issueToken(
                user.subject(), sessionId, policyCtx.systemCode(), user.tokenVersion());
        return new LoginTokenResult(issued.accessToken(), "Bearer", issued.expiresInSeconds());
    }

    /**
     * 编排当前会话退出与访问令牌 {@code jti} 撤销落库。
     *
     * <p>职责：解析 Bearer 令牌声明并委托会话仓储原子撤销当前会话及持久化撤销 {@code jti}。
     * <p>GRASP：控制器（Controller）。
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
     * <p>职责：改密策略与世代递增由领域聚合执行，应用层管理写事务并通过显式端口登记审计。
     * <p>GRASP：控制器（Controller）。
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
     * <p>职责：从会话仓储获取身份投影并委托 {@link SessionIdentityProjection#mergedPermissions()} 产出合并列表。
     * <p>GRASP：间接（Indirection）。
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
     * <p>职责：复用会话身份投影中的有效 API 列表。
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
     * <p>职责：在投影快照上做非冲突且集合包含判定。
     * <p>GRASP：信息专家（Information Expert）。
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
     * <p>职责：严格限制在受众系统有效 UI 短码集合内判定。
     * <p>GRASP：信息专家（Information Expert）。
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
     * 查询当前会话可激活直接角色、已激活角色与动态约束状态视图。
     *
     * <p>职责：委托 DDD 会话仓储组装展示视图。
     *
     * @return 当前会话激活角色与动态约束状态结果
     */
    @Override
    @Transactional(readOnly = true)
    public SessionActiveRolesResult getSessionActiveRoles() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        return sessionRepository.loadSessionActiveRolesView(actor.sessionId(), actor.audienceSystemCode());
    }

    /**
     * 加载会话聚合根与目标系统会话策略，调用 {@link UserSessionAggregate#replaceActiveRoles} 完成在线自救或角色切换并持久化。
     *
     * <p>职责：乐观锁核对、直接角色子集校验与动态会话约束校验均在领域对象内执行，应用层保存聚合状态并显式登记审计。
     * <p>GRASP：控制器（Controller）。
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
                constraintEvaluatorRegistry,
                Instant.now());

        SessionActiveRolesResult updated = sessionRepository.saveSessionActiveRoles(session);
        auditRecorder.recordMutation(
                String.valueOf(session.sessionId()),
                "切换会话激活角色 session=" + session.sessionId() + " system=" + session.systemCode(),
                Map.of("activeRoleIds", beforeActive),
                Map.of("activeRoleIds", updated.activeRoleIds(), "newSessionVersion", updated.version()));
        return updated;
    }

    /**
     * 解析并校验登录请求中的唯一目标受众系统编码。
     *
     * @param systemCode 显式单系统编码字段
     * @param systems    兼容上游客户端的单元素系统编码列表
     * @return 唯一目标系统编码
     */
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

    /**
     * 从 {@code Authorization} 头剥离 {@code Bearer } 前缀并验签解析 JWT 声明。
     *
     * @param rawBearerToken 原始 Bearer 令牌文本
     * @return 已验签的 JWT 声明
     */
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
