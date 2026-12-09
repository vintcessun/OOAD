package com.xmu.rbac3.service.fullpower.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * FullPower 专属满血用户账号（{@link FullPowerUserAccount}）的窄持久化协作端口。
 *
 * <p>设计整改说明（落实审查项 #2 与 H02）：严格按领域消费者拆分为独立端口，
 * 不再混入会话加载/切换或外部部门目录查询方法，使账号、会话与目录消费者各依所需。
 */
public interface FullPowerAccountPersistencePort {

    /**
     * 加载目标业务系统的会话认证与动态约束上下文。
     *
     * @param systemCode 业务系统唯一编码
     * @return 系统鉴权与约束上下文值对象
     */
    FullPowerSystemAuthContext loadSystemAuthContext(String systemCode);

    /**
     * 按登录用户名查询并验签还原尚未绑定协作者的满血账号对象。
     *
     * @param username 登录用户名
     * @return 若存在则返回已验签的满血账号对象
     */
    Optional<FullPowerUserAccount> findUserAccountByUsername(String username);

    /**
     * 加悲观行锁按用户主键加载并验签还原尚未绑定协作者的满血账号对象。
     *
     * @param userId 用户主键 ID
     * @return 已验签的满血账号对象
     */
    FullPowerUserAccount loadUserAccountForUpdate(long userId);

    /**
     * 在独立新事务中记录失败登录尝试、重签用户行并在满 5 次时自动锁定 15 分钟。
     *
     * @param userId     用户主键 ID
     * @param systemCode 登录目标业务系统编码
     * @return 若新触发账号锁定则返回 {@code true}
     */
    boolean recordFailedAttemptInNewTx(long userId, String systemCode);

    /**
     * 记录未知用户名尝试登录安全日志。
     *
     * @param username   尝试登录的用户名
     * @param systemCode 目标业务系统编码
     */
    void recordUnknownUsernameSecurityLog(String username, String systemCode);

    /**
     * 记录锁定期内拒绝登录安全日志。
     *
     * @param userId      用户主键 ID
     * @param subject     用户永久主体标识
     * @param lockedUntil 锁定截止时间
     * @param systemCode  目标业务系统编码
     */
    void recordLockedRejectionSecurityLog(long userId, String subject, Instant lockedUntil, String systemCode);

    /**
     * 登录成功后清零历史失败计数、重签用户行并记录安全日志。
     *
     * @param userId     用户主键 ID
     * @param systemCode 目标业务系统编码
     */
    void clearFailedAttemptsOnLoginSuccess(long userId, String systemCode);

    /**
     * 持久化新建的活动登录会话及其初始直接激活角色集合。
     *
     * @param userId              用户主键 ID
     * @param systemId            业务系统主键 ID
     * @param activeDirectRoleIds 初始直接激活角色 ID 列表
     * @param expiresAt           会话过期时间
     * @return 新建会话主键 ID
     */
    long persistNewActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt);

    /**
     * 持久化满血账号改密后的新哈希与递增后的 {@code tokenVersion}、重签用户行并撤销全部活动会话。
     *
     * @param account 已更新口令状态的满血账号对象
     * @return 被撤销的活动会话数量
     */
    int persistPasswordChangeAndRevokeAllSessions(FullPowerUserAccount account);
}
