package com.xmu.rbac3.service.fullpower.reactive;

import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.security.OperatorContext;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的响应式（R2DBC + Reactive Redis）窄只读协作网关端口。
 */
public interface FullPowerReactiveReadPort {

    /**
     * 非阻塞校验已验签 JWT 的 {@code jti} 未被撤销、用户行 HMAC 合法且 {@code tokenVersion} 一致，并构造响应式操作者上下文。
     *
     * @param jti                令牌唯一标识
     * @param subject            永久主体标识
     * @param sessionId          会话主键 ID
     * @param audienceSystemCode 受众系统编码
     * @param tokenVersion       令牌世代号
     * @return 单元素响应式操作者上下文流
     */
    Mono<OperatorContext> verifyTokenAndBuildOperatorReactive(
            String jti,
            String subject,
            long sessionId,
            String audienceSystemCode,
            long tokenVersion);

    /**
     * 从响应式作用域版本化 Redis 缓存或权威 R2DBC 库恢复满血会话对象 {@link FullPowerUserSession}。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 单元素满血会话对象流
     */
    Mono<FullPowerUserSession> loadFullPowerSessionReactive(long sessionId, String expectedSystemCode);

    /**
     * 基于满血会话对象与 R2DBC 非阻塞补齐会话激活角色与动态约束提示视图。
     *
     * @param session 当前满血用户会话对象
     * @return 单元素会话激活角色视图流
     */
    Mono<SessionActiveRolesResult> buildSessionActiveRolesViewReactive(FullPowerUserSession session);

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
