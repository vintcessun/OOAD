package com.xmu.rbac3.service.fullpower.domain;

import java.time.Instant;
import java.util.List;

/**
 * FullPower 专属满血用户会话（{@link FullPowerUserSession}）的窄持久化协作端口（零 {@code *UseCase} 应用层 DTO 依赖）。
 */
public interface FullPowerSessionPersistencePort {

    /** FullPower 领域可激活直接角色条目。 */
    record FullPowerActivatableRole(long id, String code, String name) {
    }

    /** FullPower 领域动态会话约束提示。 */
    record FullPowerDynamicConstraintHint(
            String code,
            String name,
            String scope,
            Integer minCount,
            Integer maxCount,
            List<Long> relatedRoleIds
    ) {
    }

    /** FullPower 领域会话激活角色与动态约束状态快照。 */
    record FullPowerSessionActiveRolesSnapshot(
            long sessionId,
            long version,
            boolean conflict,
            List<String> conflictReasons,
            List<FullPowerActivatableRole> activatableRoles,
            List<Long> activeRoleIds,
            List<FullPowerDynamicConstraintHint> dynamicConstraints,
            List<String> effectivePermissions
    ) {
    }

    /**
     * 加载目标业务系统的会话认证与动态约束上下文（供会话切换激活角色核验）。
     *
     * @param systemCode 业务系统唯一编码
     * @return 系统鉴权与约束上下文值对象
     */
    FullPowerSystemAuthContext loadSystemAuthContext(String systemCode);

    /**
     * 普通只读加载指定会话的满血对象（不加数据库排他行锁）。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 尚未附加协作者的满血用户会话对象
     */
    FullPowerUserSession loadUserSession(long sessionId, String expectedSystemCode);

    /**
     * 加悲观排他行锁（{@code FOR UPDATE}）加载指定会话的满血对象，供登出或切换激活角色写事务使用。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 尚未附加协作者的已锁定满血用户会话对象
     */
    FullPowerUserSession loadUserSessionForUpdate(long sessionId, String expectedSystemCode);

    /**
     * 原子撤销当前会话并将退出令牌 {@code jti} 写入持久化撤销表。
     *
     * @param sessionId  会话主键 ID
     * @param userId     用户主键 ID
     * @param systemCode 受众业务系统编码
     * @param subject    用户主体标识
     * @param jti        令牌唯一标识
     * @param expiresAt  令牌原始过期时间
     */
    void persistSessionRevocationAndJti(
            long sessionId,
            long userId,
            String systemCode,
            String subject,
            String jti,
            Instant expiresAt);

    /**
     * 基于当前满血会话状态补齐角色名称与目标系统已启用动态约束提示，构建领域激活角色快照。
     *
     * @param session 当前满血用户会话对象
     * @return 会话激活角色与动态约束提示领域快照
     */
    FullPowerSessionActiveRolesSnapshot buildSessionActiveRolesSnapshot(FullPowerUserSession session);

    /**
     * 持久化会话切换后的新直接激活角色集合、推进会话乐观锁版本号并返回刷新后的满血会话对象。
     *
     * @param sessionId            会话主键 ID
     * @param systemCode           受众业务系统编码
     * @param newActiveDirectRoles 切换后的直接激活角色 ID 列表
     * @return 刷新状态后的满血用户会话对象
     */
    FullPowerUserSession persistReplacedSessionActiveRoles(
            long sessionId,
            String systemCode,
            List<Long> newActiveDirectRoles);
}
