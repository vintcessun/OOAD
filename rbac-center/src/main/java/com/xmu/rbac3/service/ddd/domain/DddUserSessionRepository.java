package com.xmu.rbac3.service.ddd.domain;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * DDD 专属用户活动会话与权限快照投影领域仓储接口（零 {@code *UseCase} 应用层 DTO 依赖）。
 */
public interface DddUserSessionRepository {

    /**
     * DDD 领域可激活直接角色条目。
     */
    record DomainActivatableRole(long id, String code, String name) {
    }

    /**
     * DDD 领域动态会话约束提示。
     */
    record DomainDynamicConstraintHint(
            String code,
            String name,
            String scope,
            Integer minCount,
            Integer maxCount,
            List<Long> relatedRoleIds
    ) {
    }

    /**
     * DDD 领域会话激活角色与动态约束状态快照。
     */
    record DomainSessionActiveRolesSnapshot(
            long sessionId,
            long version,
            boolean conflict,
            List<String> conflictReasons,
            List<DomainActivatableRole> activatableRoles,
            List<Long> activeRoleIds,
            List<DomainDynamicConstraintHint> dynamicConstraints,
            List<String> effectivePermissions
    ) {
    }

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
     * 加载当前会话的可激活角色、已激活角色与动态约束提示领域快照。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 会话激活角色领域快照
     */
    DomainSessionActiveRolesSnapshot loadSessionActiveRolesSnapshot(long sessionId, String expectedSystemCode);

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
     * 持久化会话切换后的直接激活角色集合、推进会话乐观锁版本并返回刷新后的激活角色领域快照。
     *
     * @param session 已完成激活角色切换校验的会话聚合根
     * @return 更新后的会话激活角色领域快照
     */
    DomainSessionActiveRolesSnapshot saveSessionActiveRoles(UserSessionAggregate session);
}
