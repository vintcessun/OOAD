package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext.MutationAuditPayload;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerIdentityCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerIdentityPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式三（{@code fullpower} 满血模型，Servlet MVC 平面）：{@code CatalogService} 与超薄用例边界转发服务。
 *
 * <p>对齐 {@code shared-controller-backends/references/fullpower-pattern.md}：
 * {@code FullPowerIdentitySessionService} 仅保留事务与切面边界，将认证、改密、会话角色切换全部转发至
 * {@link FullPowerIdentityCatalogService} 装配协作者后的满血对象 {@link FullPowerUserAccount} / {@link FullPowerUserSession} 执行。
 */
public final class FullPowerChain2ApplicationServices {

    private FullPowerChain2ApplicationServices() {
    }

    /**
     * FullPower 账号与会话目录服务：负责加载或恢复满血对象并挂载 {@link FullPowerIdentityCollaborators}。
     */
    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
    public static class FullPowerIdentityCatalogService {

        private final FullPowerIdentityPersistencePort persistencePort;
        private final FullPowerIdentityCollaborators collaborators;

        /**
         * 责任：聚合并构建供满血账号与会话对象挂载的统一协作者集合。
         *
         * <p>GRASP：创建者与纯虚构（Creator &amp; Pure Fabrication）。确保经加载或缓存恢复的每个满血对象均完整附加 {@code transient} 协作者。
         */
        public FullPowerIdentityCatalogService(
                FullPowerIdentityPersistencePort persistencePort,
                PasswordCryptoPort passwordCryptoPort,
                JwtTokenPort jwtTokenPort,
                ConstraintEvaluatorRegistry constraintEvaluatorRegistry) {
            this.persistencePort = persistencePort;
            this.collaborators = new FullPowerIdentityCollaborators(
                    persistencePort, passwordCryptoPort, jwtTokenPort, constraintEvaluatorRegistry);
        }

        public FullPowerIdentityCollaborators collaborators() {
            return collaborators;
        }

        /**
         * 责任：按用户名加载满血账号并附加协作者；未知账号记录安全日志并快速返回 401。
         *
         * <p>GRASP：创建者（Creator）。负责满血对象状态恢复与 {@code reattachCollaborators} 闭环。
         */
        public FullPowerUserAccount loadAccountForLogin(String username, String targetSystemCode) {
            FullPowerUserAccount account = persistencePort.findUserAccountByUsername(username).orElse(null);
            if (account == null) {
                persistencePort.recordUnknownUsernameSecurityLog(username, targetSystemCode);
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
            }
            return account.reattachCollaborators(collaborators);
        }

        /**
         * 责任：加悲观锁加载满血账号并挂载协作者供写操作使用。
         */
        public FullPowerUserAccount loadAccountForUpdate(long userId) {
            return persistencePort.loadUserAccountForUpdate(userId).reattachCollaborators(collaborators);
        }

        /**
         * 责任：加载目标系统的会话认证与动态约束上下文。
         */
        public FullPowerSystemAuthContext loadSystemContext(String systemCode) {
            return persistencePort.loadSystemAuthContext(systemCode);
        }

        /**
         * 责任：从作用域缓存或权威库恢复满血会话对象并执行 {@code reattachCollaborators}。
         *
         * <p>GRASP：信息专家与创建者（Information Expert &amp; Creator）。覆盖缓存命中与数据库回源两条路径的协作者恢复。
         */
        public FullPowerUserSession loadCurrentSession(OperatorContext actor, boolean forUpdate) {
            return persistencePort
                    .loadUserSession(actor.sessionId(), actor.audienceSystemCode(), forUpdate)
                    .reattachCollaborators(collaborators);
        }
    }

    /**
     * FullPower 超薄认证与会话用例服务：仅管理事务与审计边界，核心行为全部下沉满血对象。
     */
    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
    public static class FullPowerIdentitySessionService implements IdentitySessionUseCase {

        private final FullPowerIdentityCatalogService catalogService;
        private final CurrentOperatorProvider operatorProvider;

        /**
         * 责任：注入 FullPower 目录服务与操作者上下文提供者。
         *
         * <p>GRASP：间接（Indirection）。保持超薄用例入口，不在 Service 层编写事务脚本。
         */
        public FullPowerIdentitySessionService(
                FullPowerIdentityCatalogService catalogService,
                CurrentOperatorProvider operatorProvider) {
            this.catalogService = catalogService;
            this.operatorProvider = operatorProvider;
        }

        /**
         * 责任：开启登录写事务并直接委托 {@link FullPowerUserAccount#authenticateAndOpenSession} 执行认证与令牌签发。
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
         * 责任：开启写事务并转发至满血会话对象 {@link FullPowerUserSession#logout}。
         */
        @Override
        @Transactional
        public void logoutCurrentSession(String rawBearerToken) {
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            catalogService.loadCurrentSession(actor, true).logout(rawBearerToken);
        }

        /**
         * 责任：开启写事务与审计边界，转发至 {@link FullPowerUserAccount#changeMyPasswordAndRevokeSessions}。
         */
        @Override
        @Transactional
        @GrantMutation(eventType = "USER_SELF_PASSWORD_CHANGE", objectType = "USER", checkLastAdmin = false)
        public void changeMyPassword(ChangePasswordCommand command) {
            if (command == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "改密请求不能为空");
            }
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            FullPowerUserAccount account = catalogService.loadAccountForUpdate(actor.userId());
            long oldTokenVer = account.tokenVersion();
            int revoked = account.changeMyPasswordAndRevokeSessions(command.oldPassword(), command.newPassword());
            GrantMutationContext.record(
                    String.valueOf(account.id()),
                    "用户修改本人密码: " + account.subject(),
                    Map.of("tokenVersion", oldTokenVer),
                    Map.of("tokenVersion", account.tokenVersion(), "revokedSessions", revoked));
        }

        /**
         * 责任：转发至满血会话对象 {@link FullPowerUserSession#toCurrentIdentity}。
         */
        @Override
        @Transactional(readOnly = true)
        public CurrentIdentityResult getCurrentIdentity() {
            return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator(), false).toCurrentIdentity();
        }

        /**
         * 责任：转发至满血会话对象 {@link FullPowerUserSession#toApiPermissionList}。
         */
        @Override
        @Transactional(readOnly = true)
        public ApiPermissionListResult listCurrentApiPermissions() {
            return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator(), false).toApiPermissionList();
        }

        /**
         * 责任：转发至满血会话对象 {@link FullPowerUserSession#evaluateApiPermission}（回显 {@code operationId}）。
         */
        @Override
        @Transactional(readOnly = true)
        public ApiPermissionCheckResult checkCurrentApiPermission(String operationId) {
            return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator(), false)
                    .evaluateApiPermission(operationId);
        }

        /**
         * 责任：转发至满血会话对象 {@link FullPowerUserSession#evaluateUiPermission}。
         */
        @Override
        @Transactional(readOnly = true)
        public UiPermissionCheckResult checkCurrentUiPermission(String permissionCode) {
            return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator(), false)
                    .evaluateUiPermission(permissionCode);
        }

        /**
         * 责任：转发至满血会话对象 {@link FullPowerUserSession#toActiveRolesView}。
         */
        @Override
        @Transactional(readOnly = true)
        public SessionActiveRolesResult getSessionActiveRoles() {
            return catalogService.loadCurrentSession(operatorProvider.requireCurrentOperator(), false).toActiveRolesView();
        }

        /**
         * 责任：开启写事务与审计边界，转发至满血会话对象 {@link FullPowerUserSession#switchActiveRoles} 完成在线冲突自救。
         */
        @Override
        @Transactional
        @GrantMutation(eventType = "SESSION_ACTIVE_ROLES_REPLACE", objectType = "SESSION", checkLastAdmin = false)
        public SessionActiveRolesResult replaceSessionActiveRoles(ReplaceSessionActiveRolesCommand command) {
            if (command == null || command.roleIds() == null || command.version() < 0) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "roleIds 与会话预期 version 不能为空");
            }
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            FullPowerUserSession session = catalogService.loadCurrentSession(actor, true);
            List<Long> beforeActive = session.activeDirectRoleIds();
            FullPowerUserAccount account = catalogService.loadAccountForUpdate(session.userId());
            SessionActiveRolesResult updated = session.switchActiveRoles(
                    command.version(), command.roleIds(), account.directAssignedRoleIds(), Instant.now());
            GrantMutationContext.record(
                    String.valueOf(session.sessionId()),
                    "切换会话激活角色 session=" + session.sessionId() + " system=" + session.systemCode(),
                    Map.of("activeRoleIds", beforeActive),
                    Map.of("activeRoleIds", updated.activeRoleIds(), "newSessionVersion", updated.version()));
            return updated;
        }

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

    /**
     * FullPower 外部组织目录读服务（挂载 {@code Spring Cache} {@code RedisCacheManager}）。
     */
    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
    public static class FullPowerExternalDirectoryService implements ExternalDirectoryUseCase {

        private final FullPowerIdentityPersistencePort persistencePort;

        /**
         * 责任：装配 FullPower 专属持久化读网关。
         */
        public FullPowerExternalDirectoryService(FullPowerIdentityPersistencePort persistencePort) {
            this.persistencePort = persistencePort;
        }

        @Override
        @Transactional(readOnly = true)
        @Cacheable(
                cacheNames = ServletJpaAndSpringCacheConfig.CACHE_DEPT_PAGE,
                key = "(#query.parentId() == null ? 'root' : #query.parentId()) + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
        public DepartmentPageResult listEnabledDepartments(DepartmentDirectoryQuery query) {
            validatePaging(query.page(), query.pageSize());
            return persistencePort.queryEnabledDepartments(query);
        }

        @Override
        @Transactional(readOnly = true)
        @Cacheable(
                cacheNames = ServletJpaAndSpringCacheConfig.CACHE_DEPT_USERS,
                key = "#query.departmentId() + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
        public DepartmentUserPageResult listEnabledDepartmentUsers(DepartmentUserQuery query) {
            validatePaging(query.page(), query.pageSize());
            return persistencePort.queryEnabledDepartmentUsers(query);
        }

        @Override
        @Transactional(readOnly = true)
        @Cacheable(cacheNames = ServletJpaAndSpringCacheConfig.CACHE_USER_LOOKUP, key = "#subject")
        public LookupUserResult lookupUserBySubject(String subject) {
            if (subject == null || subject.isBlank()) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "userId(subject) 不能为空");
            }
            return persistencePort.lookupActiveUserBySubject(subject.trim());
        }

        private static void validatePaging(int page, int pageSize) {
            if (page < 1 || pageSize < 1 || pageSize > 100) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界：须满足 page >= 1 且 1 <= pageSize <= 100");
            }
        }
    }
}
