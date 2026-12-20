package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort.FullPowerSessionActiveRolesSnapshot;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.PasswordComplexityPolicy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式三（{@code fullpower} 满血模型，Servlet MVC 平面）：超薄认证与会话用例边界转发服务（零基础设施依赖，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 *
 * <p>职责边界：
 * <ul>
 *   <li>账号认证与改密下沉 {@link FullPowerUserAccount}；会话判定、退出与切换角色下沉 {@link FullPowerUserSession}；系统初始角色遴选下沉 {@link FullPowerSystemAuthContext}；</li>
 *   <li>应用层仅负责事务边界、跨聚合协调（认证通过后开启新会话并签发令牌）及将纯领域对象投影为入站用例契约 {@code *Result}。</li>
 * </ul>
 */
public class FullPowerIdentitySessionService implements IdentitySessionUseCase {

    private static final Duration SESSION_DURATION = Duration.ofHours(2);

    private final FullPowerIdentityCatalogService catalogService;
    private final ConstraintRuleEngine constraintRuleEngine;
    private final JwtTokenPort jwtTokenPort;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配 FullPower 身份目录服务、约束引擎契约、JWT 签发端口、操作者上下文提供方与显式审计登记端口。
     *
     * <p>职责：维持超薄用例入口与领域结果映射边界，不在 Service 层编写业务规则脚本。
     * <p>GRASP：间接（Indirection）与控制器/应用协调（Controller）。
     *
     * @param catalogService       满血账号与会话目录服务
     * @param constraintRuleEngine 多态约束评估引擎契约
     * @param jwtTokenPort         RS256 JWT 签发与验签端口
     * @param operatorProvider     当前请求操作者提供方
     * @param auditRecorder        显式业务变更审计登记端口
     */
    public FullPowerIdentitySessionService(
            FullPowerIdentityCatalogService catalogService,
            ConstraintRuleEngine constraintRuleEngine,
            JwtTokenPort jwtTokenPort,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.catalogService = catalogService;
        this.constraintRuleEngine = constraintRuleEngine;
        this.jwtTokenPort = jwtTokenPort;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 开启登录写事务，协调系统上下文准入、满血账号身份鉴别、初始激活角色遴选、新会话开启与 RS256 令牌签发。
     *
     * <p>职责：保持 {@link FullPowerUserAccount} 高内聚于账号鉴别，跨对象会话创建与 JWT 签发在应用边界胶合。
     * <p>GRASP：低耦合（Low Coupling）与高内聚（High Cohesion）。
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
        PasswordComplexityPolicy.assertLoginPasswordWithinBcryptByteLimit(command.password());
        String systemCode = resolveSingleTargetSystemCode(command.systemCode(), command.systems());
        FullPowerSystemAuthContext sysCtx = catalogService.loadSystemContext(systemCode);
        sysCtx.assertSystemEnabled();

        Instant now = Instant.now();
        FullPowerUserAccount account = catalogService.loadAccountForLogin(command.username().trim(), systemCode);
        account.authenticateForSystem(command.password(), systemCode, now);

        List<Long> initialActiveRoles = sysCtx.selectInitialRolesForLogin(
                account.directAssignedRoleIds(), command.activeRoleIds(), constraintRuleEngine);
        long sessionId = catalogService.openAuthenticatedSession(
                account.id(), sysCtx.systemId(), initialActiveRoles, now.plus(SESSION_DURATION));
        IssuedAccessToken issued = jwtTokenPort.issueToken(
                account.subject(), sessionId, sysCtx.systemCode(), account.tokenVersion());
        return new LoginTokenResult(issued.accessToken(), "Bearer", issued.expiresInSeconds());
    }

    /**
     * 开启写事务，加锁加载当前满血会话对象并转发至 {@link FullPowerUserSession#logout}。
     *
     * <p>职责：维持排他事务边界，将会话撤销行为交由满血会话对象闭环完成。
     * <p>GRASP：间接（Indirection）。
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
     * <p>职责：维护事务与审计登记，口令规则校验与 {@code tokenVersion} 递增由满血账号自主完成。
     * <p>GRASP：信息专家（Information Expert）与间接（Indirection）。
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
     * 只读加载当前满血会话对象并利用 {@link FullPowerUserSession#mergedEffectivePermissions()} 投影当前身份视图。
     *
     * <p>职责：将纯领域满血会话状态转换为入站用例结果 {@link CurrentIdentityResult}。
     * <p>GRASP：间接（Indirection）与信息专家（Information Expert）。
     *
     * @return 当前身份与有效权限并集
     */
    @Override
    @Transactional(readOnly = true)
    public CurrentIdentityResult getCurrentIdentity() {
        FullPowerUserSession session = catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator());
        return new CurrentIdentityResult(
                session.subject(),
                session.effectiveRoleCodes(),
                session.mergedEffectivePermissions());
    }

    /**
     * 只读加载当前满血会话对象并返回当前受众系统有效 API 操作列表。
     *
     * <p>职责：将满血会话有效 API 列表包装为 {@link ApiPermissionListResult}。
     * <p>GRASP：间接（Indirection）。
     *
     * @return 当前会话有效 API 操作标识列表
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionListResult listCurrentApiPermissions() {
        FullPowerUserSession session = catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator());
        return new ApiPermissionListResult(session.effectiveApiOperationIds());
    }

    /**
     * 只读加载当前满血会话对象并调用 {@link FullPowerUserSession#isApiOperationAllowed} 判定 API 权限。
     *
     * <p>职责：委托满血会话完成零 I/O Fail-closed 判定并组装回显响应。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param operationId 待校验的后端 API 操作唯一标识
     * @return 携带原样 {@code operationId} 与布尔允许结果的响应
     */
    @Override
    @Transactional(readOnly = true)
    public ApiPermissionCheckResult checkCurrentApiPermission(String operationId) {
        FullPowerUserSession session = catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator());
        return new ApiPermissionCheckResult(operationId, session.isApiOperationAllowed(operationId));
    }

    /**
     * 只读加载当前满血会话对象并调用 {@link FullPowerUserSession#isUiPermissionAllowed} 判定 UI 权限。
     *
     * <p>职责：委托满血会话完成零 I/O UI 权限判定并组装回显响应。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param permissionCode 待核验的 UI 权限短码
     * @return 携带原样短码与布尔允许结果的响应
     */
    @Override
    @Transactional(readOnly = true)
    public UiPermissionCheckResult checkCurrentUiPermission(String permissionCode) {
        FullPowerUserSession session = catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator());
        return new UiPermissionCheckResult(permissionCode, session.isUiPermissionAllowed(permissionCode));
    }

    /**
     * 只读加载当前满血会话对象，调用 {@link FullPowerUserSession#describeActiveRoles()} 并在应用层转换为公共契约结果。
     *
     * <p>职责：隔离满血领域快照与公共入站用例 DTO。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @return 当前会话激活角色与动态约束状态结果
     */
    @Override
    @Transactional(readOnly = true)
    public SessionActiveRolesResult getSessionActiveRoles() {
        FullPowerSessionActiveRolesSnapshot snap = catalogService
                .loadCurrentSession(operatorProvider.requireCurrentOperator())
                .describeActiveRoles();
        return toActiveRolesResult(snap);
    }

    /**
     * 开启写事务与审计边界，加锁加载满血会话与账号后转发至 {@link FullPowerUserSession#switchActiveRoles} 完成在线冲突自救。
     *
     * <p>职责：维护事务与审计边界，将乐观锁核对、动态约束校验与状态持久化交由满血会话对象执行。
     * <p>GRASP：间接（Indirection）与信息专家（Information Expert）。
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
        FullPowerSessionActiveRolesSnapshot updated = session.switchActiveRoles(
                command.version(), command.roleIds(), account.directAssignedRoleIds(), Instant.now());
        auditRecorder.recordMutation(
                String.valueOf(session.sessionId()),
                "切换会话激活角色 session=" + session.sessionId() + " system=" + session.systemCode(),
                Map.of("activeRoleIds", beforeActive),
                Map.of("activeRoleIds", updated.activeRoleIds(), "newSessionVersion", updated.version()));
        return toActiveRolesResult(updated);
    }

    /**
     * 将 FullPower 领域会话激活角色快照映射为公共入站用例结果 DTO。
     *
     * <p>职责：在应用边界完成领域快照到公共用例结果的单向转换。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param snap FullPower 领域会话激活角色快照
     * @return 公共会话激活角色结果
     */
    public static SessionActiveRolesResult toActiveRolesResult(FullPowerSessionActiveRolesSnapshot snap) {
        List<ActivatableRoleItem> roles = snap.activatableRoles().stream()
                .map(r -> new ActivatableRoleItem(r.id(), r.code(), r.name()))
                .toList();
        List<DynamicConstraintHint> hints = snap.dynamicConstraints().stream()
                .map(h -> new DynamicConstraintHint(
                        h.code(), h.name(), h.scope(), h.minCount(), h.maxCount(), h.relatedRoleIds()))
                .toList();
        return new SessionActiveRolesResult(
                snap.sessionId(),
                snap.version(),
                snap.conflict(),
                snap.conflictReasons(),
                roles,
                snap.activeRoleIds(),
                hints,
                snap.effectivePermissions());
    }

    /**
     * 解析并校验登录请求中的唯一目标受众系统编码。
     *
     * <p>职责：兼容显式 {@code systemCode} 与单元素 {@code systems} 两种入参写法，拒绝多系统宽泛令牌请求。
     * <p>GRASP：保护变化（Protected Variations）。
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
