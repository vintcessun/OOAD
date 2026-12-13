package com.xmu.rbac3.service.port.reactive;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionListResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.UiPermissionCheckResult;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase.AuthorizationEvaluationResult;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase.AuthorizationSimulationCommand;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的响应式（{@code Spring WebFlux} + {@code Spring Data R2DBC}）高频只读入站用例契约。
 *
 * <p>完整覆盖 {@code NFR-04} 冻结的全部 9 项高频只读业务操作，对外响应体、状态码及三表 HMAC 验签语义与 Servlet MVC 只读端点保持字节级等价，全程非阻塞返回单元素 {@link Mono}。
 */
public interface ReactiveHighFrequencyQueryUseCase {

    /**
     * 非阻塞查询当前登录会话的主体标识、有效角色与合并有效权限列表。
     *
     * @return 当前身份与有效权限并集单元素流
     */
    Mono<CurrentIdentityResult> getCurrentIdentityReactive();

    /**
     * 非阻塞查询当前登录会话在受众系统获准调用的全部后端 API {@code operationId} 列表。
     *
     * @return 当前有效 API 操作列表单元素流
     */
    Mono<ApiPermissionListResult> listCurrentApiPermissionsReactive();

    /**
     * 非阻塞校验当前会话是否获准调用指定后端 API {@code operationId}，并原样回显该标识。
     *
     * @param operationId 待校验的后端 API 操作唯一标识
     * @return API 权限判定结果单元素流
     */
    Mono<ApiPermissionCheckResult> checkCurrentApiPermissionReactive(String operationId);

    /**
     * 非阻塞校验当前会话在受众系统是否拥有指定的有效 UI 菜单或按钮权限短码。
     *
     * @param permissionCode 待核验的 UI 权限短码
     * @return UI 权限判定结果单元素流
     */
    Mono<UiPermissionCheckResult> checkCurrentUiPermissionReactive(String permissionCode);

    /**
     * 非阻塞查询当前会话在受众系统的可激活直接角色、已激活角色与动态会话约束状态。
     *
     * @return 会话激活角色与动态约束状态单元素流
     */
    Mono<SessionActiveRolesResult> getSessionActiveRolesReactive();

    /**
     * 非阻塞分页查询启用态组织部门目录。
     *
     * @param query 部门目录分页与过滤参数
     * @return 启用部门分页结果单元素流
     */
    Mono<DepartmentPageResult> listEnabledDepartmentsReactive(DepartmentDirectoryQuery query);

    /**
     * 非阻塞分页查询指定启用部门下的活动用户（含行级 HMAC 验签与 AES-256-GCM 解密）。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 部门活动用户分页结果单元素流
     */
    Mono<DepartmentUserPageResult> listEnabledDepartmentUsersReactive(DepartmentUserQuery query);

    /**
     * 非阻塞按永久不可变 {@code subject} 解析活动用户的学工号与真实姓名。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名解析结果单元素流
     */
    Mono<LookupUserResult> lookupUserBySubjectReactive(String subject);

    /**
     * 非阻塞执行无副作用的鉴权模拟检查（{@code POST /api/v1/authorization/evaluations}，{@code AUTHZ-01} &amp; {@code NFR-04} 第 9 项响应式高频接口）。
     *
     * @param command 模拟鉴权输入命令
     * @return 模拟鉴权检查结论单元素流
     */
    Mono<AuthorizationEvaluationResult> evaluateAuthorizationReactive(AuthorizationSimulationCommand command);
}
