package com.xmu.rbac3.service.ddd.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * DDD 专属用户账号与登录认证领域仓储接口（按聚合边界与会话/外部目录仓储隔离，消除宽接口问题）。
 */
public interface DddUserAccountRepository {

    /**
     * 加载目标业务系统的会话激活策略上下文。
     *
     * @param systemCode 目标业务系统编码
     * @return 系统会话激活策略上下文值对象
     */
    SystemSessionPolicyContext loadSystemSessionPolicy(String systemCode);

    /**
     * 按登录用户名查询并执行行级与角色关系 HMAC 验签后还原用户账号聚合根。
     *
     * @param username 登录用户名
     * @return 若存在则返回已验签的用户账号聚合根
     */
    Optional<UserAccountAggregate> findVerifiedUserByUsername(String username);

    /**
     * 加悲观行锁按用户主键加载并验签还原用户账号聚合根。
     *
     * @param userId 用户主键 ID
     * @return 已验签的用户账号聚合根
     */
    UserAccountAggregate loadVerifiedUserForUpdate(long userId);

    /**
     * 在独立新事务中递增连续失败登录计数并在满 5 次时锁定 15 分钟、重签用户行 HMAC。
     *
     * @param userId     用户主键 ID
     * @param systemCode 登录目标业务系统编码
     * @return 若本次失败触发账号新进入锁定期则返回 {@code true}
     */
    boolean recordFailedLoginAttemptInNewTx(long userId, String systemCode);

    /**
     * 记录未知用户名登录尝试安全日志。
     *
     * @param username   尝试登录的用户名
     * @param systemCode 目标业务系统编码
     */
    void recordUnknownUsernameAttempt(String username, String systemCode);

    /**
     * 记录锁定期内拒绝登录的安全告警日志。
     *
     * @param user       被拒绝的账号聚合根
     * @param systemCode 目标业务系统编码
     */
    void recordLockedLoginRejection(UserAccountAggregate user, String systemCode);

    /**
     * 登录成功后清零历史失败计数、重签用户行并记录登录成功安全日志。
     *
     * @param user       登录成功的账号聚合根
     * @param systemCode 目标业务系统编码
     */
    void clearFailedAttemptsAndLogSuccess(UserAccountAggregate user, String systemCode);

    /**
     * 持久化新建的活动登录会话及其初始直接激活角色集合。
     *
     * @param userId              用户主键 ID
     * @param systemId            目标业务系统主键 ID
     * @param activeDirectRoleIds 初始直接激活角色 ID 列表
     * @param expiresAt           会话过期时间
     * @return 新建会话主键 ID
     */
    long createActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt);

    /**
     * 持久化本人改密后的新口令哈希与递增后的 {@code tokenVersion}、重签用户行并撤销该用户全部活动会话。
     *
     * @param user 已完成改密状态演进的账号聚合根
     * @return 被撤销的存量活动会话数量
     */
    int saveUpdatedPasswordAndRevokeAllSessions(UserAccountAggregate user);
}
