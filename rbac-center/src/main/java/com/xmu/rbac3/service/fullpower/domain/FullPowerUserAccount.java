package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.LoginTokenResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import java.io.Serial;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 满血领域对象：用户账号（{@code FullPowerUserAccount}）。
 *
 * <p>内聚认证锁定状态机、初始会话激活角色选取、最小化 RS256 JWT 签发与本人改密闭环；
 * 仅依赖专属于账号职责的 {@link FullPowerAccountCollaborators}，不携带会话写或目录查询无关依赖。
 */
public final class FullPowerUserAccount implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    private static final Duration SESSION_TTL = Duration.ofHours(2);

    private final long id;
    private final String subject;
    private final String username;
    private String passwordHash;
    private final String status;
    private long tokenVersion;
    private final int failedLoginCount;
    private final Instant lockedUntil;
    private final Set<Long> directAssignedRoleIds;

    private transient FullPowerAccountCollaborators collaborators;

    /**
     * 构造满血用户账号对象，支持初始化或后续经 {@link #reattachCollaborators} 绑定 {@code transient} 协作端口。
     *
     * <p>职责：汇聚账号认证状态、令牌世代、锁定截止期与经 HMAC 验签的直接角色指派边界。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param id                    用户主键 ID
     * @param subject               永久不可变主体标识
     * @param username              登录用户名
     * @param passwordHash          BCrypt 口令哈希
     * @param status                账号状态
     * @param tokenVersion          当前令牌世代版本号
     * @param failedLoginCount      连续失败登录次数
     * @param lockedUntil           锁定截止时间
     * @param directAssignedRoleIds 经验签的直接指派角色 ID 集合
     * @param collaborators         可选的初始协作者集合（持久化还原时可传 {@code null} 后统一重附加）
     */
    public FullPowerUserAccount(
            long id,
            String subject,
            String username,
            String passwordHash,
            String status,
            long tokenVersion,
            int failedLoginCount,
            Instant lockedUntil,
            Set<Long> directAssignedRoleIds,
            FullPowerAccountCollaborators collaborators) {
        this.id = id;
        this.subject = subject;
        this.username = username;
        this.passwordHash = passwordHash;
        this.status = status;
        this.tokenVersion = tokenVersion;
        this.failedLoginCount = failedLoginCount;
        this.lockedUntil = lockedUntil;
        this.directAssignedRoleIds = Set.copyOf(directAssignedRoleIds);
        this.collaborators = collaborators;
    }

    /**
     * 在从持久化或缓存序列化字节流恢复满血账号对象后，重新绑定执行业务行为所需的 {@code transient} 协作者。
     *
     * <p>职责：恢复账号对象的认证落库、口令哈希与 JWT 签发能力。
     * <p>GRASP：信息专家（Information Expert）与低耦合（Low Coupling）。保证序列化对象零容器污染的同时恢复满血能力。
     *
     * @param collaborators 非空的满血账号协作者集合
     * @return 绑定协作者后的当前实例
     */
    public FullPowerUserAccount reattachCollaborators(FullPowerAccountCollaborators collaborators) {
        this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
        return this;
    }

    /**
     * 判断当前满血账号对象是否已挂载运行期协作者。
     *
     * @return 已附加协作者返回 {@code true}
     */
    public boolean hasCollaboratorsAttached() {
        return collaborators != null;
    }

    /**
     * 由满血账号对象自主完成登录准入、BCrypt 口令校验、5 次失败锁定、直接角色激活选取、新会话落库与最小化 RS256 JWT 签发。
     *
     * <p>职责：账号对象直接利用自身状态与专属协作端口闭环完成登录全流程。
     * <p>GRASP：信息专家（Information Expert）与多态（Polymorphism）。
     *
     * @param rawPassword           登录明文密码
     * @param sysCtx                目标业务系统鉴权上下文
     * @param explicitActiveRoleIds 客户端可选指定的初始激活角色列表
     * @param now                   当前时间戳
     * @return 签发的访问令牌结果
     */
    public LoginTokenResult authenticateAndOpenSession(
            String rawPassword,
            FullPowerSystemAuthContext sysCtx,
            List<Long> explicitActiveRoleIds,
            Instant now) {
        FullPowerAccountCollaborators deps = requireCollaborators();
        if (!sysCtx.systemEnabled()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，暂停新登录");
        }
        if (!"ACTIVE".equals(status)) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "账号已停用或已注销");
        }
        if (lockedUntil != null && lockedUntil.isAfter(now)) {
            deps.persistencePort().recordLockedRejectionSecurityLog(id, subject, lockedUntil, sysCtx.systemCode());
            throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "账号因连续密码错误处于锁定期，请稍后再试");
        }
        if (!deps.passwordCryptoPort().matchesLoginPassword(rawPassword, passwordHash)) {
            boolean newlyLocked = deps.persistencePort().recordFailedAttemptInNewTx(id, sysCtx.systemCode());
            if (newlyLocked) {
                throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "连续 5 次密码错误，账号已锁定 15 分钟");
            }
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }

        deps.persistencePort().clearFailedAttemptsOnLoginSuccess(id, sysCtx.systemCode());
        List<Long> chosenDirectRoles = sysCtx.selectInitialRolesForLogin(
                directAssignedRoleIds, explicitActiveRoleIds, deps.constraintEvaluatorRegistry());

        long sessionId = deps.persistencePort().persistNewActiveSession(
                id, sysCtx.systemId(), chosenDirectRoles, now.plus(SESSION_TTL));
        IssuedAccessToken issued = deps.jwtTokenPort().issueToken(
                subject, sessionId, sysCtx.systemCode(), tokenVersion);
        return new LoginTokenResult(issued.accessToken(), "Bearer", issued.expiresInSeconds());
    }

    /**
     * 由满血账号对象自身校验旧口令与新口令 72 字节边界、更新 BCrypt 哈希、递增 {@code tokenVersion} 并通过自身端口持久化及撤销存量会话。
     *
     * <p>职责：在修改自身敏感状态后通过自身持久化端口完成落库闭环。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。
     *
     * @param oldRawPassword 原口令明文
     * @param newRawPassword 新口令明文
     * @return 被撤销的活动会话数量
     */
    public int changeMyPasswordAndRevokeSessions(String oldRawPassword, String newRawPassword) {
        FullPowerAccountCollaborators deps = requireCollaborators();
        if (oldRawPassword == null || oldRawPassword.isEmpty()
                || newRawPassword == null || newRawPassword.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "原密码与新密码不能为空");
        }
        if (newRawPassword.length() < 8 || newRawPassword.length() > 64) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "新密码长度须在 8–64 字符之间");
        }
        int utf8Bytes = newRawPassword.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > 72) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "新密码 UTF-8 字节长度（" + utf8Bytes + "）不得超过 BCrypt 72 字节上限");
        }
        if (!deps.passwordCryptoPort().matchesLoginPassword(oldRawPassword, passwordHash)) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "原密码校验不通过");
        }
        this.passwordHash = deps.passwordCryptoPort().hashNewPassword(newRawPassword);
        this.tokenVersion = this.tokenVersion + 1;
        return deps.persistencePort().persistPasswordChangeAndRevokeAllSessions(this);
    }

    /**
     * 获取已附加的运行期协作者，未附加时立即快速失败。
     *
     * @return 非空协作者集合
     */
    private FullPowerAccountCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException(
                    "FullPowerUserAccount collaborators not attached; call reattachCollaborators() after deserialization/cache restore");
        }
        return collaborators;
    }

    /**
     * 读取用户主键 ID（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 用户主键 ID
     */
    public long id() {
        return id;
    }

    /**
     * 读取永久不可变主体标识（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 主体标识 {@code subject}
     */
    public String subject() {
        return subject;
    }

    /**
     * 读取登录用户名（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 登录用户名
     */
    public String username() {
        return username;
    }

    /**
     * 读取当前 BCrypt 口令哈希（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 口令哈希字符串
     */
    public String passwordHash() {
        return passwordHash;
    }

    /**
     * 读取当前令牌世代版本号（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 令牌世代号
     */
    public long tokenVersion() {
        return tokenVersion;
    }

    /**
     * 读取连续失败登录次数（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 连续失败次数
     */
    public int failedLoginCount() {
        return failedLoginCount;
    }

    /**
     * 读取锁定截止时间（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 锁定截止时间
     */
    public Instant lockedUntil() {
        return lockedUntil;
    }

    /**
     * 读取经验签的直接指派角色 ID 不可变集合（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 直接指派角色 ID 集合
     */
    public Set<Long> directAssignedRoleIds() {
        return directAssignedRoleIds;
    }
}
