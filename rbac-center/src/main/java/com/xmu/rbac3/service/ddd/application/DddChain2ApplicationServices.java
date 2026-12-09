package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext.MutationAuditPayload;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.DddIdentityDirectoryRepository;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.SessionIdentityProjection;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.SystemSessionPolicyContext;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.UserAccountAggregate;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.UserSessionAggregate;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：链路二应用服务集合。
 *
 * <p>职责特征：应用层仅负责事务边界、Spring Cache 声明、经 {@link DddIdentityDirectoryRepository} 加载/保存领域聚合根，
 * 所有业务不变量（锁定校验、口令世代演进、直接角色激活与动态会话约束）均委托给 {@code service.ddd.domain} 纯净领域对象执行。
 */
public final class DddChain2ApplicationServices {

    private DddChain2ApplicationServices() {
    }

    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
    public static class DddIdentitySessionApplicationService implements IdentitySessionUseCase {

        private static final Duration SESSION_DURATION = Duration.ofHours(2);

        private final DddIdentityDirectoryRepository repository;
        private final PasswordCryptoPort passwordCryptoPort;
        private final JwtTokenPort jwtTokenPort;
        private final ConstraintEvaluatorRegistry constraintEvaluatorRegistry;
        private final CurrentOperatorProvider operatorProvider;

        /**
         * 责任：装配 DDD 专属仓储、密码学/令牌端口、约束策略注册表与当前操作者提供者。
         *
         * <p>GRASP：控制器与低耦合（Controller &amp; Low Coupling）。应用服务只依赖领域接口与公共端口，不触碰任何 JPA 实体。
         */
        public DddIdentitySessionApplicationService(
                DddIdentityDirectoryRepository repository,
                PasswordCryptoPort passwordCryptoPort,
                JwtTokenPort jwtTokenPort,
                ConstraintEvaluatorRegistry constraintEvaluatorRegistry,
                CurrentOperatorProvider operatorProvider) {
            this.repository = repository;
            this.passwordCryptoPort = passwordCryptoPort;
            this.jwtTokenPort = jwtTokenPort;
            this.constraintEvaluatorRegistry = constraintEvaluatorRegistry;
            this.operatorProvider = operatorProvider;
        }

        /**
         * 责任：编排统一身份登录用例：解析目标系统、加载账号聚合与系统会话策略、执行领域准入与角色激活策略，并签发最小化 RS256 JWT。
         *
         * <p>GRASP：控制器（Controller）。应用层仅编排聚合交互与跨事务失败计数通知，业务判断由 {@link UserAccountAggregate} 与 {@link SystemSessionPolicyContext} 完成。
         */
        @Override
        @Transactional
        public LoginTokenResult login(LoginCommand command) {
            if (command == null
                    || command.username() == null || command.username().isBlank()
                    || command.password() == null || command.password().isEmpty()) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "用户名与密码不能为空");
            }
            String targetSystemCode = resolveSingleTargetSystemCode(command.systemCode(), command.systems());
            SystemSessionPolicyContext policyCtx = repository.loadSystemSessionPolicy(targetSystemCode);
            policyCtx.assertSystemEnabled();

            UserAccountAggregate user = repository.findVerifiedUserByUsername(command.username().trim()).orElse(null);
            if (user == null) {
                repository.recordUnknownUsernameAttempt(command.username().trim(), targetSystemCode);
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
            }
            Instant now = Instant.now();
            try {
                user.assertEligibleForLogin(now);
            } catch (BusinessException ex) {
                if (ex.errorCode() == BusinessErrorCode.ACCOUNT_LOCKED) {
                    repository.recordLockedLoginRejection(user, targetSystemCode);
                }
                throw ex;
            }

            if (!user.matchesPassword(command.password(), passwordCryptoPort)) {
                boolean newlyLocked = repository.recordFailedLoginAttemptInNewTx(user.id(), targetSystemCode);
                if (newlyLocked) {
                    throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "连续 5 次密码错误，账号已锁定 15 分钟");
                }
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
            }

            repository.clearFailedAttemptsAndLogSuccess(user, targetSystemCode);
            List<Long> initialActiveRoles = policyCtx.selectInitialLoginRoles(
                    user.directAssignedRoleIds(), command.activeRoleIds(), constraintEvaluatorRegistry);

            long sessionId = repository.createActiveSession(
                    user.id(), policyCtx.systemId(), initialActiveRoles, now.plus(SESSION_DURATION));
            IssuedAccessToken issued = jwtTokenPort.issueToken(
                    user.subject(), sessionId, policyCtx.systemCode(), user.tokenVersion());
            return new LoginTokenResult(issued.accessToken(), "Bearer", issued.expiresInSeconds());
        }

        /**
         * 责任：编排当前会话退出与令牌 {@code jti} 撤销落库。
         *
         * <p>GRASP：控制器（Controller）。委托仓储原子撤销当前会话并登记撤销令牌。
         */
        @Override
        @Transactional
        public void logoutCurrentSession(String rawBearerToken) {
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            VerifiedJwtClaims claims = parseBearerToken(rawBearerToken);
            repository.revokeSessionAndPersistJti(
                    actor.sessionId(), actor.userId(), actor.audienceSystemCode(),
                    actor.subject(), claims.jti(), claims.expiresAt());
        }

        /**
         * 责任：加载当前用户账号聚合根，调用 {@link UserAccountAggregate#changePassword} 完成口令与 {@code tokenVersion} 演进并持久化。
         *
         * <p>GRASP：控制器（Controller）。改密策略与世代递增由领域聚合执行，应用层管理事务与审计上下文。
         */
        @Override
        @Transactional
        @GrantMutation(eventType = "USER_SELF_PASSWORD_CHANGE", objectType = "USER", checkLastAdmin = false)
        public void changeMyPassword(ChangePasswordCommand command) {
            if (command == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "改密请求不能为空");
            }
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            UserAccountAggregate user = repository.loadVerifiedUserForUpdate(actor.userId());
            long oldTokenVersion = user.tokenVersion();
            user.changePassword(command.oldPassword(), command.newPassword(), passwordCryptoPort);
            int revokedSessions = repository.saveUpdatedPasswordAndRevokeAllSessions(user);
            GrantMutationContext.record(
                    String.valueOf(user.id()),
                    "用户修改本人密码: " + user.subject(),
                    Map.of("tokenVersion", oldTokenVersion),
                    Map.of("tokenVersion", user.tokenVersion(), "revokedSessions", revokedSessions));
        }

        /**
         * 责任：返回当前会话主体与目标系统有效角色、有效权限并集。
         *
         * <p>GRASP：间接（Indirection）。从仓储获取已缓存或权威计算的会话身份投影并交给领域值对象合并输出。
         */
        @Override
        @Transactional(readOnly = true)
        public CurrentIdentityResult getCurrentIdentity() {
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            SessionIdentityProjection proj = repository.loadSessionIdentityProjection(
                    actor.sessionId(), actor.audienceSystemCode());
            return new CurrentIdentityResult(proj.subject(), proj.effectiveRoles(), proj.mergedPermissions());
        }

        /**
         * 责任：查询当前会话在受众系统获准调用的全部后端 API {@code operationId}。
         *
         * <p>GRASP：间接（Indirection）。复用会话身份投影中的有效 API 列表。
         */
        @Override
        @Transactional(readOnly = true)
        public ApiPermissionListResult listCurrentApiPermissions() {
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            SessionIdentityProjection proj = repository.loadSessionIdentityProjection(
                    actor.sessionId(), actor.audienceSystemCode());
            return new ApiPermissionListResult(proj.effectiveApiOperations());
        }

        /**
         * 责任：校验当前会话是否获准调用指定 {@code operationId} 并原样回显该标识。
         *
         * <p>GRASP：信息专家（Information Expert）。基于投影快照做零阻塞集合包含判定。
         */
        @Override
        @Transactional(readOnly = true)
        public ApiPermissionCheckResult checkCurrentApiPermission(String operationId) {
            if (operationId == null || operationId.isBlank()) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "operationId 不能为空");
            }
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            SessionIdentityProjection proj = repository.loadSessionIdentityProjection(
                    actor.sessionId(), actor.audienceSystemCode());
            boolean allowed = !proj.conflict() && proj.effectiveApiOperations().contains(operationId);
            return new ApiPermissionCheckResult(operationId, allowed);
        }

        /**
         * 责任：校验当前会话是否拥有目标系统指定的 UI 权限短码。
         *
         * <p>GRASP：信息专家（Information Expert）。严格限制在受众系统有效 UI 短码集合内判定。
         */
        @Override
        @Transactional(readOnly = true)
        public UiPermissionCheckResult checkCurrentUiPermission(String permissionCode) {
            if (permissionCode == null || permissionCode.isBlank()) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "permission 不能为空");
            }
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            SessionIdentityProjection proj = repository.loadSessionIdentityProjection(
                    actor.sessionId(), actor.audienceSystemCode());
            boolean allowed = !proj.conflict() && proj.effectiveUiPermissions().contains(permissionCode);
            return new UiPermissionCheckResult(permissionCode, allowed);
        }

        /**
         * 责任：查询当前会话激活角色与动态约束状态视图。
         *
         * <p>GRASP：间接（Indirection）。委托 DDD 仓储组装可激活角色与动态约束提示。
         */
        @Override
        @Transactional(readOnly = true)
        public SessionActiveRolesResult getSessionActiveRoles() {
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            return repository.loadSessionActiveRolesView(actor.sessionId(), actor.audienceSystemCode());
        }

        /**
         * 责任：加载会话聚合根与目标系统会话策略，调用 {@link UserSessionAggregate#replaceActiveRoles} 完成在线自救或角色切换并持久化。
         *
         * <p>GRASP：控制器（Controller）。乐观锁核对、直接角色子集校验与动态会话约束校验均在领域对象内执行。
         */
        @Override
        @Transactional
        @GrantMutation(eventType = "SESSION_ACTIVE_ROLES_REPLACE", objectType = "SESSION", checkLastAdmin = false)
        public SessionActiveRolesResult replaceSessionActiveRoles(ReplaceSessionActiveRolesCommand command) {
            if (command == null || command.roleIds() == null || command.version() < 0) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "roleIds 与会话预期 version 不能为空");
            }
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            UserSessionAggregate session = repository.loadSessionForUpdate(actor.sessionId());
            SystemSessionPolicyContext policyCtx = repository.loadSystemSessionPolicy(session.systemCode());
            Set<Long> directRoles = repository.loadVerifiedUserDirectRoleIds(session.userId());

            List<Long> beforeActive = session.replaceActiveRoles(
                    command.version(),
                    command.roleIds(),
                    directRoles,
                    policyCtx,
                    constraintEvaluatorRegistry,
                    Instant.now());

            SessionActiveRolesResult updated = repository.saveSessionActiveRoles(session);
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

        private VerifiedJwtClaims parseBearerToken(String rawBearerToken) {
            if (rawBearerToken == null || rawBearerToken.isBlank()) {
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "缺少 Bearer 访问令牌");
            }
            String raw = rawBearerToken.startsWith("Bearer ")
                    ? rawBearerToken.substring("Bearer ".length()).trim()
                    : rawBearerToken.trim();
            return jwtTokenPort.parseAndVerify(raw);
        }
    }

    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
    public static class DddExternalDirectoryApplicationService implements ExternalDirectoryUseCase {

        private final DddIdentityDirectoryRepository repository;

        /**
         * 责任：装配 DDD 身份与组织目录仓储端口。
         *
         * <p>GRASP：低耦合（Low Coupling）。通过领域端口读取已验签解密的目录读模型。
         */
        public DddExternalDirectoryApplicationService(DddIdentityDirectoryRepository repository) {
            this.repository = repository;
        }

        /**
         * 责任：查询启用部门分页并挂载 {@code Spring Cache} {@code rbac:dept-page}。
         *
         * <p>GRASP：保护变化（Protected Variations）。在应用服务边界声明式管理缓存与只读事务。
         */
        @Override
        @Transactional(readOnly = true)
        @Cacheable(
                cacheNames = ServletJpaAndSpringCacheConfig.CACHE_DEPT_PAGE,
                key = "(#query.parentId() == null ? 'root' : #query.parentId()) + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
        public DepartmentPageResult listEnabledDepartments(DepartmentDirectoryQuery query) {
            validatePaging(query.page(), query.pageSize());
            return repository.queryEnabledDepartments(query);
        }

        /**
         * 责任：查询启用部门下的活动用户分页并挂载 {@code Spring Cache} {@code rbac:dept-users}。
         *
         * <p>GRASP：保护变化（Protected Variations）。在应用入口完成零 I/O 分页快检后再进入缓存/持久化层。
         */
        @Override
        @Transactional(readOnly = true)
        @Cacheable(
                cacheNames = ServletJpaAndSpringCacheConfig.CACHE_DEPT_USERS,
                key = "#query.departmentId() + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
        public DepartmentUserPageResult listEnabledDepartmentUsers(DepartmentUserQuery query) {
            validatePaging(query.page(), query.pageSize());
            return repository.queryEnabledDepartmentUsers(query);
        }

        /**
         * 责任：按 {@code subject} 解析有效用户基础档案并挂载 {@code Spring Cache} {@code rbac:user-lookup}。
         *
         * <p>GRASP：保护变化（Protected Variations）。统一由缓存与领域仓储协同保证验签与解密一致性。
         */
        @Override
        @Transactional(readOnly = true)
        @Cacheable(cacheNames = ServletJpaAndSpringCacheConfig.CACHE_USER_LOOKUP, key = "#subject")
        public LookupUserResult lookupUserBySubject(String subject) {
            if (subject == null || subject.isBlank()) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "userId(subject) 不能为空");
            }
            return repository.lookupActiveUserBySubject(subject.trim());
        }

        private static void validatePaging(int page, int pageSize) {
            if (page < 1 || pageSize < 1 || pageSize > 100) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界：须满足 page >= 1 且 1 <= pageSize <= 100");
            }
        }
    }
}
