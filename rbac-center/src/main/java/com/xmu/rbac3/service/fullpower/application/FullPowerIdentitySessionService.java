package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式三（{@code fullpower} 满血模型，Servlet MVC 平面）：超薄认证与会话用例边界转发服务。
 *
 * <p>仅保留事务与声明式审计边界，将认证、改密、会话退出、会话激活角色切换及权限判定全部转发至
 * {@link FullPowerIdentityCatalogService} 装配窄协作者后的满血对象 {@link FullPowerUserAccount} / {@link FullPowerUserSession} 执行。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerIdentitySessionService implements IdentitySessionUseCase {

    private final FullPowerIdentityCatalogService catalogService;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配 FullPower 身份目录服务、操作者上下文提供方与显式业务审计登记端口。
     *
     * <p>职责：维持超薄用例入口，不在 Service 层编写事务脚本。
     * <p>GRASP：间接（Indirection）。
     *
     * @param catalogService   满血账号与会话目录服务
     * @param operatorProvider 当前请求操作者提供方
     * @param auditRecorder    显式业务变更审计登记端口
     */
    public FullPowerIdentitySessionService(
            FullPowerIdentityCatalogService catalogService,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.catalogService = catalogService;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 开启登录写事务并直接委托满血账号 {@link FullPowerUserAccount#authenticateAndOpenSession} 执行认证与令牌签发。
     *
     * @param command 登录请求命令
     * @return 签发的访问令牌结果
     */
    @Override
    @Transactional
    public LoginTokenResult login(LoginCommand command) {
        if (command == null
                || command.username() == null || command.username().isBlank()
                || command.password() == null || command.password().isEmpty()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "用户名与密码不能为空");
        }
        String systemCode = resolveSingleTargetSystemCode(command.systemCode(), command.systems());
        FullPowerSystemAuthContext sysCtx = catalogService.loadSystemContext(systemCode);
        if (!sysCtx.systemEnabled()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，暂停新登录");
        }
        return catalogService
                .loadAccountForLogin(command.username().trim(), systemCode)
                .authenticateAndOpenSession(command.password(), sysCtx, command.activeRoleIds(), Instant.now());
    }

    /**
     * 开启写事务，加锁加载当前满血会话对象并转发至 {@link FullPowerUserSession#logout}。
     *
     * @param rawBearerToken 请求头携带的原始 Bearer 令牌
     */
    @Override
    @Transactional
    public void logoutCurrentSession(String rawBearerToken) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        catalogService.loadCurrentSessionForUpdate(actor).logout(rawBearerToken);
    }

    /**
     * 开启写事务与审计边界，转发至满血账号对象 {@link FullPowerUserAccount#changeMyPasswordAndRevokeSessions}。
     *
     * @param command 本人改密命令
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_SELF_PASSWORD_CHANGE", objectType = "USER")
    public void changeMyPassword(ChangePasswordCommand command) {
        if (command == null) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "改密请求不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        FullPowerUserAccount account = catalogService.loadAccountForUpdate(actor.userId());
        long oldTokenVer = account.tokenVersion();
        int revoked = account.changeMyPasswordAndRevokeSessions(command.oldPassword(), command.newPassword());
        auditRecorder.recordMutation(
                String.valueOf(account.id()),
                "用户修改本人密码: " + account.subject(),
                Map.of("tokenVersion", oldTokenVer),
                Map.of("tokenVersion", account.tokenVersion(), "revokedSessions", revoked));
    }

    /**
     * 只读加载当前满血会话对象并转发至 {@link FullPowerUserSession#toCurrentIdentity()}。
     *
     * @return 当前身份与有效权限并集
     */
    @Override
    @Transactional(readOnly = true)
    public CurrentIdentityResult getCurrentIdentity() {
        return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator()).toCurrentIdentity();
    }

    /**
     * 只读加载当前满血会话对象并转发至 {@link FullPowerUserSession#toApiPermissionList()}。
     *
     * @return 当前会话有效 API 操作标识列表
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionListResult listCurrentApiPermissions() {
        return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator()).toApiPermissionList();
    }

    /**
     * 只读加载当前满血会话对象并转发至 {@link FullPowerUserSession#evaluateApiPermission}。
     *
     * @param operationId 待校验的后端 API 操作唯一标识
     * @return 携带原样 {@code operationId} 与布尔允许结果的响应
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionCheckResult checkCurrentApiPermission(String operationId) {
        return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator())
                .evaluateApiPermission(operationId);
    }

    /**
     * 只读加载当前满血会话对象并转发至 {@link FullPowerUserSession#evaluateUiPermission}。
     *
     * @param permissionCode 待核验的 UI 权限短码
     * @return 携带原样短码与布尔允许结果的响应
     */
    @Override
    @Transactional(readOnly = true)
    public UiPermissionCheckResult checkCurrentUiPermission(String permissionCode) {
        return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator())
                .evaluateUiPermission(permissionCode);
    }

    /**
     * 只读加载当前满血会话对象并转发至 {@link FullPowerUserSession#toActiveRolesView()}。
     *
     * @return 当前会话激活角色与动态约束状态结果
     */
    @Override
    @Transactional(readOnly = true)
    public SessionActiveRolesResult getSessionActiveRoles() {
        return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator()).toActiveRolesView();
    }

    /**
     * 开启写事务与审计边界，加锁加载满血会话与账号后转发至 {@link FullPowerUserSession#switchActiveRoles} 完成在线冲突自救。
     *
     * @param command 替换会话激活角色命令
     * @return 更新后的会话激活角色与有效权限状态
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SESSION_ACTIVE_ROLES_REPLACE", objectType = "SESSION")
    public SessionActiveRolesResult replaceSessionActiveRoles(ReplaceSessionActiveRolesCommand command) {
        if (command == null || command.roleIds() == null || command.version() < 0) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "roleIds 与会话预期 version 不能为空");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        FullPowerUserSession session = catalogService.loadCurrentSessionForUpdate(actor);
        List<Long> beforeActive = session.activeDirectRoleIds();
        FullPowerUserAccount account = catalogService.loadAccountForUpdate(session.userId());
        SessionActiveRolesResult updated = session.switchActiveRoles(
                command.version(), command.roleIds(), account.directAssignedRoleIds(), Instant.now());
        auditRecorder.recordMutation(
                String.valueOf(session.sessionId()),
                "切换会话激活角色 session=" + session.sessionId() + " system=" + session.systemCode(),
                Map.of("activeRoleIds", beforeActive),
                Map.of("activeRoleIds", updated.activeRoleIds(), "newSessionVersion", updated.version()));
        return updated;
    }

    /**
     * 解析并校验登录请求中的唯一目标受众系统编码。
     *
     * @param systemCode 显式单系统编码字段
     * @param systems    兼容上游客户端的单元素系统编码列表
     * @return 唯一目标系统编码
     */
    private static String resolveSingleTargetSystemCode(String systemCode, List<String> systems) {
        if (systemCode != null && !systemCode.isBlank()) {
            if (systems != null && systems.size() > 1) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "单次会话登录只能指定唯一目标系统");
            }
            if (systems != null && systems.size() == 1 && !systemCode.trim().equals(systems.get(0).trim())) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "systemCode 与 systems[0] 不一致");
            }
            return systemCode.trim();
        }
        if (systems == null || systems.isEmpty() || systems.get(0) == null || systems.get(0).isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "必须指定登录目标业务系统 systemCode 或单元素 systems");
        }
        if (systems.size() > 1) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "最小化会话令牌仅绑定单一受众系统，systems 数组须为单元素");
        }
        return systems.get(0).trim();
    }
}
