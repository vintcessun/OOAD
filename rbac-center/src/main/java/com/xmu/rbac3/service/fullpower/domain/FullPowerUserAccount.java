package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.model.AccountStatus;
import java.io.Serial;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * 满血领域对象：用户账号（{@code FullPowerUserAccount}）。
 *
 * <p>设计收敛说明（落实审查项 P1 #2 与 P2 #7）：
 * <ul>
 *   <li>高内聚封装强类型 {@link AccountStatus} 准入校验、5 次连续失败锁定状态机与本人改密推进 {@code tokenVersion} 闭环；</li>
 *   <li>不再越界承担会话新建与 RS256 JWT 签发，彻底解除领域对象对 {@code IdentitySessionUseCase.LoginTokenResult} 与 {@code JwtTokenPort} 的耦合；</li>
 *   <li>保留 {@code transient} 窄协作者与反序列化后 {@link #reattachCollaborators} 恢复机制，满足满血模型教学与缓存恢复规范。</li>
 * </ul>
 */
public final class FullPowerUserAccount implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final long id;
    private final String subject;
    private final String username;
    private String passwordHash;
    private final AccountStatus status;
    private long tokenVersion;
    private final int failedLoginCount;
    private final Instant lockedUntil;
    private final Set<Long> directAssignedRoleIds;

    private transient FullPowerAccountCollaborators collaborators;

    /**
     * 构造满血用户账号对象，支持初始化或后续经 {@link #reattachCollaborators} 绑定 {@code transient} 协作端口。
     *
     * <p>GRASP：信息专家（Information Expert）。汇聚账号认证状态、令牌世代、锁定截止期与经 HMAC 验签的直接角色指派边界。
     *
     * @param id                    用户主键 ID
     * @param subject               永久不可变主体标识
     * @param username              登录用户名
     * @param passwordHash          BCrypt 口令哈希
     * @param status                强类型账号状态枚举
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
            AccountStatus status,
            long tokenVersion,
            int failedLoginCount,
            Instant lockedUntil,
            Set<Long> directAssignedRoleIds,
            FullPowerAccountCollaborators collaborators) {
        this.id = id;
        this.subject = subject;
        this.username = username;
        this.passwordHash = passwordHash;
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.tokenVersion = tokenVersion;
        this.failedLoginCount = failedLoginCount;
        this.lockedUntil = lockedUntil;
        this.directAssignedRoleIds = Set.copyOf(directAssignedRoleIds);
        this.collaborators = collaborators;
    }

    /**
     * 在从持久化或缓存序列化字节流恢复满血账号对象后，重新绑定执行业务行为所需的 {@code transient} 协作者。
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
     * 由满血账号对象自身完成登录活动态准入、锁定期核验、BCrypt 口令比对及失败计数/成功清零持久化闭环。
     *
     * <p>职责：聚焦账号自身的身份鉴别与防暴力破解锁定规则；认证通过后由外层会话协调者负责开启会话与签发访问令牌。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。
     *
     * @param rawPassword      登录明文密码
     * @param targetSystemCode 目标业务系统编码（用于记录安全审计归属系统）
     * @param now              当前时间戳
     */
    public void authenticateForSystem(String rawPassword, String targetSystemCode, Instant now) {
        FullPowerAccountCollaborators deps = requireCollaborators();
        if (!status.isActive()) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "账号已停用或已注销");
        }
        if (lockedUntil != null && lockedUntil.isAfter(now)) {
            deps.persistencePort().recordLockedRejectionSecurityLog(id, subject, lockedUntil, targetSystemCode);
            throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "账号因连续密码错误处于锁定期，请稍后再试");
        }
        if (!deps.passwordCryptoPort().matchesLoginPassword(rawPassword, passwordHash)) {
            boolean newlyLocked = deps.persistencePort().recordFailedAttemptInNewTx(id, targetSystemCode);
            if (newlyLocked) {
                throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "连续 5 次密码错误，账号已锁定 15 分钟");
            }
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }
        deps.persistencePort().clearFailedAttemptsOnLoginSuccess(id, targetSystemCode);
    }

    /**
     * 由满血账号对象自身校验旧口令与新口令 72 字节边界、更新 BCrypt 哈希、递增 {@code tokenVersion} 并通过自身端口持久化及撤销存量会话。
     *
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
     */
    private FullPowerAccountCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException(
                    "FullPowerUserAccount collaborators not attached; call reattachCollaborators() after deserialization/cache restore");
        }
        return collaborators;
    }

    /** 读取用户主键 ID（只读访问器）。 */
    public long id() {
        return id;
    }

    /** 读取永久不可变主体标识（只读访问器）。 */
    public String subject() {
        return subject;
    }

    /** 读取登录用户名（只读访问器）。 */
    public String username() {
        return username;
    }

    /** 读取当前 BCrypt 口令哈希（只读访问器）。 */
    public String passwordHash() {
        return passwordHash;
    }

    /** 读取强类型账号状态枚举（只读访问器）。 */
    public AccountStatus status() {
        return status;
    }

    /** 读取当前令牌世代版本号（只读访问器）。 */
    public long tokenVersion() {
        return tokenVersion;
    }

    /** 读取连续失败登录次数（只读访问器）。 */
    public int failedLoginCount() {
        return failedLoginCount;
    }

    /** 读取锁定截止时间（只读访问器）。 */
    public Instant lockedUntil() {
        return lockedUntil;
    }

    /** 读取经验签的直接指派角色 ID 不可变集合（只读访问器）。 */
    public Set<Long> directAssignedRoleIds() {
        return directAssignedRoleIds;
    }
}
