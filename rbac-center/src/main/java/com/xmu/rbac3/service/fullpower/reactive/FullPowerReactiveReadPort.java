package com.xmu.rbac3.service.fullpower.reactive;

import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort.FullPowerSessionActiveRolesSnapshot;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SessionAuthzInputSnapshot;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的响应式（R2DBC）纯数据快照只读端口。
 *
 * <p>设计边界：本端口及其底层 R2DBC 适配器仅负责非阻塞 SQL 读取、行级 HMAC 验签与 AES-256-GCM 解密，
 * 不耦合约束评估引擎与会话业务推导策略，确保持久化适配器纯粹单一职责。
 */
public interface FullPowerReactiveReadPort {

    /**
     * 已通过响应式 {@code jti} 撤销名单校验、用户行 HMAC 验签与 {@code tokenVersion} 核对的用户基础身份快照。
     *
     * @param userId         用户主键 ID
     * @param tokenVersion   已核对通过的用户令牌世代号
     * @param departmentId   所属部门主键 ID
     * @param departmentPath 所属部门物化路径
     */
    record ReactiveVerifiedTokenUser(long userId, long tokenVersion, long departmentId, String departmentPath) {
    }

    /**
     * 响应式轻量会话头部快照（用于计算作用域版本化 Redis 缓存键，避免缓存命中时重复读取全量赋权表）。
     *
     * @param userId                    用户主键 ID
     * @param tokenVersion              用户当前令牌世代号
     * @param sessionId                 会话主键 ID
     * @param sessionStatus             会话持久化状态字符串
     * @param expiresAt                 会话过期时间
     * @param sessionVersion            会话乐观锁版本号
     * @param systemId                  受众系统主键 ID
     * @param systemCode                受众系统编码
     * @param systemGrantVersion        受众系统授权版本号
     * @param recordedActiveDirectRoleIds 会话记录的直接激活角色 ID 列表
     * @param activeRoleClosureVersions 已激活直接角色的当前闭包版本映射
     */
    record ReactiveSessionHeader(
            long userId,
            long tokenVersion,
            long sessionId,
            String sessionStatus,
            Instant expiresAt,
            long sessionVersion,
            long systemId,
            String systemCode,
            long systemGrantVersion,
            List<Long> recordedActiveDirectRoleIds,
            Map<Long, Long> activeRoleClosureVersions
    ) {
    }

    /**
     * 非阻塞校验已验签 JWT 的 {@code jti} 未被撤销、用户行 HMAC 合法、处于活动态且 {@code tokenVersion} 一致。
     *
     * @param jti          令牌唯一标识
     * @param subject      永久主体标识
     * @param tokenVersion 令牌世代号
     * @return 单元素已验签用户基础身份流
     */
    Mono<ReactiveVerifiedTokenUser> verifyRevocationAndLoadUserReactive(
            String jti,
            String subject,
            long tokenVersion);

    /**
     * 非阻塞校验会话活跃有效且受众匹配，并读取用于计算作用域版本化缓存键的轻量会话头部。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 单元素响应式会话头部流
     */
    Mono<ReactiveSessionHeader> loadSessionHeaderReactive(long sessionId, String expectedSystemCode);

    /**
     * 在外层已校验通过令牌用户后直接复用该用户身份加载轻量会话头部（消除同一次认证内对 {@code sys_user} 的重复查询与重复验签）。
     *
     * @param verifiedUser       已验签通过的令牌用户身份
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 单元素响应式会话头部流
     */
    Mono<ReactiveSessionHeader> loadSessionHeaderForVerifiedUserReactive(
            ReactiveVerifiedTokenUser verifiedUser,
            long sessionId,
            String expectedSystemCode);

    /**
     * 在作用域版本化缓存未命中时，回源 R2DBC 读取并逐行校验三表 HMAC 后的权威会话授权原始输入快照。
     *
     * @param header 已校验通过的响应式会话头部
     * @return 单元素会话授权原始输入快照流
     */
    Mono<SessionAuthzInputSnapshot> loadAuthoritativeSessionInputsReactive(ReactiveSessionHeader header);

    /**
     * 通过 R2DBC 非阻塞读取经三表 {@code HMAC-SHA256} 验签且前后版本号一致的模拟鉴权快照（并发版本漂移时非阻塞重试最多 3 次）。
     *
     * @param systemCode 目标业务系统唯一编码
     * @param userId     被查目标用户主键 ID
     * @param sessionId  可选参考会话主键 ID
     * @return 单元素一致性模拟鉴权输入快照流
     */
    Mono<AuthorizationSimulationInputSnapshot> loadConsistentSimulationSnapshotReactive(
            String systemCode,
            long userId,
            Long sessionId);

    /**
     * 基于满血会话对象与 R2DBC 非阻塞补齐角色中文名称与已启用动态约束提示快照。
     *
     * @param session 当前满血用户会话对象
     * @return 单元素领域会话激活角色快照流
     */
    Mono<FullPowerSessionActiveRolesSnapshot> buildSessionActiveRolesSnapshotReactive(FullPowerUserSession session);

    /**
     * 非阻塞分页查询启用态组织部门目录。
     *
     * @param query 部门目录分页与过滤参数
     * @return 单元素启用部门分页流
     */
    Mono<DepartmentPageResult> queryEnabledDepartmentsReactive(DepartmentDirectoryQuery query);

    /**
     * 非阻塞分页查询指定启用部门下的活动用户（含行级 HMAC 验签与 AES-256-GCM 解密）。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 单元素部门活动用户分页流
     */
    Mono<DepartmentUserPageResult> queryEnabledDepartmentUsersReactive(DepartmentUserQuery query);

    /**
     * 非阻塞按永久不可变 {@code subject} 解析有效用户工号与姓名。
     *
     * @param subject 用户永久不可变主体标识
     * @return 单元素用户解析结果流
     */
    Mono<LookupUserResult> lookupActiveUserBySubjectReactive(String subject);
}
