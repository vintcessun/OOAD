package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import java.time.Instant;
import java.util.Set;

/**
 * DDD 专属用户活动会话与权限快照投影领域仓储接口（按聚合边界独立于账号与外部组织目录仓储）。
 */
public interface DddUserSessionRepository {

    /**
     * 加载目标业务系统的会话激活策略上下文。
     *
     * @param systemCode 业务系统编码
     * @return 系统会话激活策略上下文值对象
     */
    SystemSessionPolicyContext loadSystemSessionPolicy(String systemCode);

    /**
     * 原子撤销指定单会话并将当前访问令牌 {@code jti} 持久化至令牌撤销名单。
     *
     * @param sessionId          当前会话主键 ID
     * @param userId             当前用户主键 ID
     * @param audienceSystemCode 受众系统编码
     * @param subject            用户主体标识
     * @param jti                令牌唯一标识
     * @param expiresAt          令牌原始过期时间
     */
    void revokeSessionAndPersistJti(
            long sessionId,
            long userId,
            String audienceSystemCode,
            String subject,
            String jti,
            Instant expiresAt);

    /**
     * 加载当前会话在目标受众系统的一致性身份与有效权限投影值对象。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 会话身份与有效权限投影
     */
    SessionIdentityProjection loadSessionIdentityProjection(long sessionId, String expectedSystemCode);

    /**
     * 加载当前会话的可激活角色、已激活角色与动态约束提示视图。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 会话激活角色与动态约束状态结果
     */
    SessionActiveRolesResult loadSessionActiveRolesView(long sessionId, String expectedSystemCode);

    /**
     * 加悲观行锁按会话主键加载会话聚合根供激活角色切换使用。
     *
     * @param sessionId 会话主键 ID
     * @return 用户会话聚合根
     */
    UserSessionAggregate loadSessionForUpdate(long sessionId);

    /**
     * 加载并逐行校验 HMAC 签名后返回指定用户的直接指派角色 ID 集合。
     *
     * @param userId 用户主键 ID
     * @return 经验签的用户直接指派角色 ID 集合
     */
    Set<Long> loadVerifiedUserDirectRoleIds(long userId);

    /**
     * 持久化会话切换后的直接激活角色集合、推进会话乐观锁版本并返回刷新后的激活角色视图。
     *
     * @param session 已完成激活角色切换校验的会话聚合根
     * @return 更新后的会话激活角色与有效权限结果
     */
    SessionActiveRolesResult saveSessionActiveRoles(UserSessionAggregate session);
}
