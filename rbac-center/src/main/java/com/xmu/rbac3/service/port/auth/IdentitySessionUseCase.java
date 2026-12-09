package com.xmu.rbac3.service.port.auth;

import java.util.List;

/**
 * 核心入站用例契约：统一认证（BCrypt + AES-GCM + 三表 HMAC）、最小化 JWT 签发、本人改密、会话角色切换在线自救
 * 及对齐下游业务系统的高频身份与权限查询（{@code ID-02}、{@code ID-03}、{@code SES-01}、{@code EXT-01}）。
 */
public interface IdentitySessionUseCase {

    /**
     * 面向单一目标业务系统的统一登录命令（兼容 {@code systemCode} 与上游单元素 {@code systems} 数组）。
     */
    record LoginCommand(
            String username,
            String password,
            List<String> systems,
            String systemCode,
            List<Long> activeRoleIds
    ) {
    }

    /**
     * 登录成功签发的访问令牌结果（对齐上游 {@code IdentityLoginResponse(accessToken, tokenType, expiresIn)}）。
     */
    record LoginTokenResult(String accessToken, String tokenType, long expiresIn) {
    }

    /**
     * 已认证用户本人修改密码命令。
     */
    record ChangePasswordCommand(String oldPassword, String newPassword) {
    }

    /**
     * 当前登录会话身份与受众系统有效权限并集结果（对齐上游 {@code IdentityCurrentUserResponse(subject, roles, permissions)}）。
     */
    record CurrentIdentityResult(String subject, List<String> roles, List<String> permissions) {
    }

    /**
     * 当前会话在受众系统获准调用的后端 API {@code operationId} 列表结果。
     */
    record ApiPermissionListResult(List<String> operationIds) {
    }

    /**
     * 单个后端 API {@code operationId} 权限校验结果（原样回显 {@code operationId}，对齐上游 {@code IdentityApiPermissionResponse}）。
     */
    record ApiPermissionCheckResult(String operationId, boolean allowed) {
    }

    /**
     * 单个受众系统 UI 菜单/按钮权限短码校验结果。
     */
    record UiPermissionCheckResult(String permission, boolean allowed) {
    }

    /**
     * 当前会话在受众业务系统可激活的单个直接指派角色简要信息。
     */
    record ActivatableRoleItem(long id, String code, String name) {
    }

    /**
     * 受众业务系统当前已启用的动态会话约束（DSD / DYNAMIC_CO / SESSION_ROLE_COUNT）前端提示信息。
     */
    record DynamicConstraintHint(
            String code,
            String name,
            String scope,
            Integer minCount,
            Integer maxCount,
            List<Long> roleIds
    ) {
    }

    /**
     * 当前会话的激活角色状态、动态冲突详情与有效权限快照视图。
     */
    record SessionActiveRolesResult(
            long sessionId,
            long version,
            boolean conflict,
            List<String> conflictReasons,
            List<ActivatableRoleItem> activatableRoles,
            List<Long> activeRoleIds,
            List<DynamicConstraintHint> dynamicConstraints,
            List<String> effectivePermissions
    ) {
    }

    /**
     * 携带会话乐观锁预期版本号的激活角色替换命令。
     */
    record ReplaceSessionActiveRolesCommand(List<Long> roleIds, long version) {
    }

    /**
     * 执行面向唯一目标业务系统的统一登录认证并签发最小化 RS256 访问令牌。
     *
     * <p>前置条件：用户名与密码非空且 UTF-8 {@code <= 72} 字节；目标业务系统存在且启用；用户行与角色关系行通过 HMAC-SHA256 验签；
     * 账号处于 {@code ACTIVE} 且未在 15 分钟失败锁定期内；所选或自动回退的直接激活角色覆盖目标系统 {@code LOGIN} 根且满足动态约束。
     * <p>副作用与失败语义：口令错误在独立事务递增失败计数（满 5 次锁定 15 分钟返回 423 {@code ACCOUNT_LOCKED}）；
     * 登录成功清零失败计数、新建会话及初始激活角色记录，并签发仅含身份与会话世代声明的 JWT。
     *
     * @param command 登录请求命令
     * @return 访问令牌、Bearer 类型与有效秒数
     */
    LoginTokenResult login(LoginCommand command);

    /**
     * 主动退出当前登录会话并将当前访问令牌 {@code jti} 持久化至撤销名单。
     *
     * <p>前置条件：请求已通过 Bearer JWT 认证。
     * <p>副作用：仅将当前单会话置为 {@code REVOKED} 并登记当前 {@code jti}，不影响同一用户的其他独立会话。
     *
     * @param rawBearerToken 请求头携带的原始 Bearer 令牌
     */
    void logoutCurrentSession(String rawBearerToken);

    /**
     * 修改当前已认证用户本人的登录密码，原子递增 {@code tokenVersion} 并撤销该用户全部活动会话。
     *
     * <p>前置条件：原密码验证通过；新密码长度在 8–64 字符之间且 UTF-8 字节数不超过 72 字节。
     * <p>副作用与失败语义：更新 BCrypt 哈希、推进 {@code tokenVersion}、重签用户行 HMAC、撤销存量会话并同事务写入审计；
     * 参数越界返回 400 {@code INVALID_ARGUMENT}，原密码错误返回 401 {@code UNAUTHENTICATED}。
     *
     * @param command 本人改密命令
     */
    void changeMyPassword(ChangePasswordCommand command);

    /**
     * 查询当前登录会话在受众业务系统的主体标识、有效角色编码列表及合并有效权限列表（{@code EffectiveUI U EffectiveAPI}）。
     *
     * <p>职责：即使当前会话处于动态角色冲突或空激活集，仍安全返回真实 {@code subject} 与空权限列表以支撑前端在线自救。
     *
     * @return 当前身份与有效权限并集结果
     */
    CurrentIdentityResult getCurrentIdentity();

    /**
     * 查询当前登录会话在受众业务系统获准调用的全部后端 API {@code operationId} 列表。
     *
     * @return 当前会话有效 API 操作列表结果
     */
    ApiPermissionListResult listCurrentApiPermissions();

    /**
     * 校验当前会话在受众业务系统是否获准调用指定的后端 API {@code operationId}，并原样回显该标识。
     *
     * @param operationId 待校验的后端 API 操作唯一标识（不可为空白）
     * @return 携带原样 {@code operationId} 与布尔允许结果的响应
     */
    ApiPermissionCheckResult checkCurrentApiPermission(String operationId);

    /**
     * 校验当前会话在受众业务系统是否拥有指定的有效 UI 菜单或按钮权限短码。
     *
     * @param permissionCode 待核验的 UI 权限短码（不可为空白）
     * @return 携带原样短码与布尔允许结果的响应
     */
    UiPermissionCheckResult checkCurrentUiPermission(String permissionCode);

    /**
     * 查询当前会话在受众业务系统的可激活直接角色列表、当前激活集、已启用动态会话约束提示及冲突状态。
     *
     * @return 当前会话激活角色与动态约束状态视图
     */
    SessionActiveRolesResult getSessionActiveRoles();

    /**
     * 原子替换当前会话激活的直接指派角色子集（允许从 {@code 403 SESSION_ROLE_CONFLICT} 在线自救恢复而无需重签 JWT）。
     *
     * <p>前置条件：会话活跃未过期且预期乐观锁 {@code version} 匹配；请求集合必须是当前用户直接指派的可激活角色子集（禁止跳过父角色激活继承子角色）；
     * 非空集合必须覆盖目标系统顶层 {@code LOGIN} 根菜单且满足全部动态会话约束。
     * <p>副作用与失败语义：推进会话乐观锁版本号使作用域缓存键平滑切换、持久化新激活集并写入同事务审计；
     * 失败时抛出 {@code VERSION_CONFLICT}（409）、{@code ROLE_NOT_ACTIVATABLE}（403）、{@code LOGIN_ROOT_PERMISSION_MISSING}（403）
     * 或 {@code SESSION_CONSTRAINT_VIOLATION}（409）。
     *
     * @param command 替换会话激活角色命令
     * @return 切换后的最新会话激活角色与有效权限状态
     */
    SessionActiveRolesResult replaceSessionActiveRoles(ReplaceSessionActiveRolesCommand command);
}
