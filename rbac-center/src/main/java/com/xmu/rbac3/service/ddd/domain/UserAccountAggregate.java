package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;

/**
 * DDD 领域聚合根：用户账号聚合（{@code UserAccountAggregate}）。
 *
 * <p>封装登录状态准入、锁定截止期校验、BCrypt 口令核验及本人改密同步推进 {@code tokenVersion} 的业务不变量，零框架依赖。
 */
public final class UserAccountAggregate {

    private final long id;
    private final String subject;
    private final String username;
    private String passwordHash;
    private final String status;
    private long tokenVersion;
    private final int failedLoginCount;
    private final Instant lockedUntil;
    private final Set<Long> directAssignedRoleIds;

    /**
     * 重建用户账号聚合根及其经 HMAC 验签后的直接指派角色集合。
     *
     * <p>职责：汇聚口令哈希、令牌世代、连续失败锁定状态与直接角色边界。
     * <p>GRASP：信息专家（Information Expert）。账号状态与令牌世代集中保存在聚合根内，由聚合方法统一维护。
     *
     * @param id                    用户主键 ID
     * @param subject               永久不可变主体标识
     * @param username              登录用户名
     * @param passwordHash          BCrypt 口令哈希
     * @param status                账号状态（{@code ACTIVE} / {@code SUSPENDED} / {@code DELETED}）
     * @param tokenVersion          当前令牌世代版本号
     * @param failedLoginCount      当前连续登录失败次数
     * @param lockedUntil           锁定截止时间（未锁定为 {@code null}）
     * @param directAssignedRoleIds 经关系 HMAC 验签的直接角色 ID 集合
     */
    public UserAccountAggregate(
            long id,
            String subject,
            String username,
            String passwordHash,
            String status,
            long tokenVersion,
            int failedLoginCount,
            Instant lockedUntil,
            Set<Long> directAssignedRoleIds) {
        this.id = id;
        this.subject = subject;
        this.username = username;
        this.passwordHash = passwordHash;
        this.status = status;
        this.tokenVersion = tokenVersion;
        this.failedLoginCount = failedLoginCount;
        this.lockedUntil = lockedUntil;
        this.directAssignedRoleIds = Set.copyOf(directAssignedRoleIds);
    }

    /**
     * 校验账号处于 {@code ACTIVE} 活动态且未处于连续密码错误锁定期。
     *
     * <p>职责：在执行高开销 BCrypt 比对前快速拦截停用账号（401）与锁定期账号（423）。
     * <p>GRASP：信息专家（Information Expert）。账号自身拥有 {@code status} 与 {@code lockedUntil}，是最适合判定准入资格的对象。
     *
     * @param now 当前参考时间戳
     */
    public void assertEligibleForLogin(Instant now) {
        if (!"ACTIVE".equals(status)) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "账号已停用或已注销");
        }
        if (lockedUntil != null && lockedUntil.isAfter(now)) {
            throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "账号因连续密码错误处于锁定期，请稍后再试");
        }
    }

    /**
     * 校验登录提交的明文口令是否与当前账号 BCrypt 哈希匹配。
     *
     * <p>职责：委托密码学端口完成常数时间哈希验证与 72 字节上界防护。
     * <p>GRASP：保护变化（Protected Variations）。通过 {@link PasswordCryptoPort} 隔离底层密码学算法细节。
     *
     * @param rawPassword 登录提交的明文密码
     * @param cryptoPort  口令哈希与比对端口
     * @return 口令匹配返回 {@code true}
     */
    public boolean matchesPassword(String rawPassword, PasswordCryptoPort cryptoPort) {
        return cryptoPort.matchesLoginPassword(rawPassword, passwordHash);
    }

    /**
     * 执行本人改密领域规则：校验新密码 8–64 字符且 UTF-8 {@code <= 72} 字节、验证旧密码、更新哈希并原子递增 {@code tokenVersion}。
     *
     * <p>职责：把改密规则与令牌世代演进绑定在同一领域方法内，从根源上防止改密后遗漏推进 {@code tokenVersion}。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。由持有密码哈希与令牌世代的账号聚合统一完成状态跃迁。
     *
     * @param oldRawPassword 原口令明文
     * @param newRawPassword 新口令明文
     * @param cryptoPort     口令哈希与比对端口
     */
    public void changePassword(String oldRawPassword, String newRawPassword, PasswordCryptoPort cryptoPort) {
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
        if (!cryptoPort.matchesLoginPassword(oldRawPassword, passwordHash)) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "原密码校验不通过");
        }
        this.passwordHash = cryptoPort.hashNewPassword(newRawPassword);
        this.tokenVersion = this.tokenVersion + 1;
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
     * 读取用户永久不可变主体标识（只读访问器，未单独引入 GRASP 原则）。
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
     * 读取当前连续失败登录次数（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 连续失败次数
     */
    public int failedLoginCount() {
        return failedLoginCount;
    }

    /**
     * 读取当前锁定截止时间（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 锁定截止时间戳；未锁定为 {@code null}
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
