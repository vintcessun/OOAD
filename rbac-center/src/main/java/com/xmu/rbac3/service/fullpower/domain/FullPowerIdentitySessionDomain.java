package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionListResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.LoginTokenResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.UiPermissionCheckResult;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import java.io.Serial;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 范式三（{@code fullpower} 邱明老师满血领域模型）：链路二满血用户账号、满血用户会话及专属协作端口。
 *
 * <p>核心设计特征（对齐 {@code shared-controller-backends/references/fullpower-pattern.md}）：
 * <ul>
 *   <li>领域对象自身持有 {@code transient} {@link FullPowerIdentityCollaborators} 接口引用（绝不注入 {@code EntityManager} 或 Spring 容器）；</li>
 *   <li>反序列化或从 Redis 缓存恢复对象后必须显式调用 {@code reattachCollaborators(...)} 重新挂载协作者，未挂载时调用写/协作行为立即快速失败；</li>
 *   <li>用例 Service 退化为极薄的事务与缓存边界转发层，认证锁定、口令世代演进、会话激活角色自救与令牌签发均由满血对象自主闭环完成。</li>
 * </ul>
 */
public final class FullPowerIdentitySessionDomain {

    private FullPowerIdentitySessionDomain() {
    }

    /** FullPower 目标系统鉴权与动态约束快照（纯数据载体）。 */
    public record FullPowerSystemAuthContext(
            long systemId,
            String systemCode,
            boolean systemEnabled,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> globalAdjacency,
            Map<Long, UiNodeSpec> systemUiNodes,
            Map<Long, Set<Long>> systemDirectGrants,
            Set<String> enabledSwitchCategories,
            List<ConstraintRuleSpec> systemRules
    ) implements Serializable {
    }

    /** FullPower 专属持久化与外部目录协作端口（独立于 DDD 仓储，绝不跨范式耦合）。 */
    public interface FullPowerIdentityPersistencePort {

        FullPowerSystemAuthContext loadSystemAuthContext(String systemCode);

        Optional<FullPowerUserAccount> findUserAccountByUsername(String username);

        FullPowerUserAccount loadUserAccountForUpdate(long userId);

        boolean recordFailedAttemptInNewTx(long userId, String systemCode);

        void recordUnknownUsernameSecurityLog(String username, String systemCode);

        void recordLockedRejectionSecurityLog(long userId, String subject, Instant lockedUntil, String systemCode);

        void clearFailedAttemptsOnLoginSuccess(long userId, String systemCode);

        long persistNewActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt);

        int persistPasswordChangeAndRevokeAllSessions(FullPowerUserAccount account);

        FullPowerUserSession loadUserSession(long sessionId, String expectedSystemCode, boolean forUpdate);

        void persistSessionRevocationAndJti(long sessionId, long userId, String systemCode, String subject, String jti, Instant expiresAt);

        SessionActiveRolesResult buildSessionActiveRolesView(FullPowerUserSession session);

        FullPowerUserSession persistReplacedSessionActiveRoles(long sessionId, String systemCode, List<Long> newActiveDirectRoles);

        DepartmentPageResult queryEnabledDepartments(DepartmentDirectoryQuery query);

        DepartmentUserPageResult queryEnabledDepartmentUsers(DepartmentUserQuery query);

        LookupUserResult lookupActiveUserBySubject(String subject);
    }

    /**
     * 按对象职责收拢的 FullPower 协作者依赖集合（不作为业务字段序列化）。
     */
    public record FullPowerIdentityCollaborators(
            FullPowerIdentityPersistencePort persistencePort,
            PasswordCryptoPort passwordCryptoPort,
            JwtTokenPort jwtTokenPort,
            ConstraintEvaluatorRegistry constraintEvaluatorRegistry
    ) {
        public FullPowerIdentityCollaborators {
            Objects.requireNonNull(persistencePort, "persistencePort must not be null");
            Objects.requireNonNull(passwordCryptoPort, "passwordCryptoPort must not be null");
            Objects.requireNonNull(jwtTokenPort, "jwtTokenPort must not be null");
            Objects.requireNonNull(constraintEvaluatorRegistry, "constraintEvaluatorRegistry must not be null");
        }
    }

    /**
     * 满血用户账号领域对象：内聚认证锁定状态机、初始会话激活选取、令牌签发与本人改密闭环。
     */
    public static final class FullPowerUserAccount implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        private static final Duration SESSION_TTL = Duration.ofHours(2);

        private final long id;
        private final String subject;
        private final String username;
        private String passwordHash;
        private final String status;
        private long tokenVersion;
        private final int failedLoginCount;
        private final Instant lockedUntil;
        private final Set<Long> directAssignedRoleIds;

        private transient FullPowerIdentityCollaborators collaborators;

        /**
         * 责任：构造满血用户账号状态并支持后续挂载 {@code transient} 协作端口。
         *
         * <p>GRASP：信息专家（Information Expert）。汇聚账号认证状态、令牌世代与直接角色指派边界。
         */
        public FullPowerUserAccount(
                long id,
                String subject,
                String username,
                String passwordHash,
                String status,
                long tokenVersion,
                int failedLoginCount,
                Instant lockedUntil,
                Set<Long> directAssignedRoleIds,
                FullPowerIdentityCollaborators collaborators) {
            this.id = id;
            this.subject = subject;
            this.username = username;
            this.passwordHash = passwordHash;
            this.status = status;
            this.tokenVersion = tokenVersion;
            this.failedLoginCount = failedLoginCount;
            this.lockedUntil = lockedUntil;
            this.directAssignedRoleIds = Set.copyOf(directAssignedRoleIds);
            this.collaborators = collaborators;
        }

        /**
         * 责任：在从缓存或序列化字节流恢复满血账号对象后，重新绑定执行业务行为所需的 {@code transient} 协作者。
         *
         * <p>GRASP：信息专家与低耦合（Information Expert &amp; Low Coupling）。保证缓存数据零容器污染的同时恢复完整满血行为能力。
         */
        public FullPowerUserAccount reattachCollaborators(FullPowerIdentityCollaborators collaborators) {
            this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
            return this;
        }

        /**
         * 责任：由满血账号对象自主完成登录准入、BCrypt 校验、5 次失败锁定、直接角色激活选取、新会话落库与最小化 RS256 JWT 签发。
         *
         * <p>GRASP：信息专家与多态（Information Expert &amp; Polymorphism）。账号对象直接利用自身状态与协作端口闭环完成登录全流程。
         */
        public LoginTokenResult authenticateAndOpenSession(
                String rawPassword,
                FullPowerSystemAuthContext sysCtx,
                List<Long> explicitActiveRoleIds,
                Instant now) {
            FullPowerIdentityCollaborators deps = requireCollaborators();
            if (!sysCtx.systemEnabled()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，暂停新登录");
            }
            if (!"ACTIVE".equals(status)) {
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "账号已停用或已注销");
            }
            if (lockedUntil != null && lockedUntil.isAfter(now)) {
                deps.persistencePort().recordLockedRejectionSecurityLog(id, subject, lockedUntil, sysCtx.systemCode());
                throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "账号因连续密码错误处于锁定期，请稍后再试");
            }
            if (!deps.passwordCryptoPort().matchesLoginPassword(rawPassword, passwordHash)) {
                boolean newlyLocked = deps.persistencePort().recordFailedAttemptInNewTx(id, sysCtx.systemCode());
                if (newlyLocked) {
                    throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "连续 5 次密码错误，账号已锁定 15 分钟");
                }
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
            }

            deps.persistencePort().clearFailedAttemptsOnLoginSuccess(id, sysCtx.systemCode());
            List<Long> chosenDirectRoles = selectInitialRolesForSystem(
                    sysCtx, explicitActiveRoleIds, deps.constraintEvaluatorRegistry());

            long sessionId = deps.persistencePort().persistNewActiveSession(
                    id, sysCtx.systemId(), chosenDirectRoles, now.plus(SESSION_TTL));
            IssuedAccessToken issued = deps.jwtTokenPort().issueToken(
                    subject, sessionId, sysCtx.systemCode(), tokenVersion);
            return new LoginTokenResult(issued.accessToken(), "Bearer", issued.expiresInSeconds());
        }

        /**
         * 责任：由满血账号对象自身校验旧口令与新口令 72 字节边界、更新 BCrypt 哈希、递增 {@code tokenVersion} 并通过自身端口持久化及撤销存量会话。
         *
         * <p>GRASP：信息专家（Information Expert）。对象在修改自身敏感状态后通过自身持久化端口完成落库闭环。
         */
        public int changeMyPasswordAndRevokeSessions(String oldRawPassword, String newRawPassword) {
            FullPowerIdentityCollaborators deps = requireCollaborators();
            if (oldRawPassword == null || oldRawPassword.isEmpty()
                    || newRawPassword == null || newRawPassword.isBlank()) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "原密码与新密码不能为空");
            }
            if (newRawPassword.length() < 8 || newRawPassword.length() > 64) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "新密码长度须在 8–64 字符之间");
            }
            int utf8Bytes = newRawPassword.getBytes(StandardCharsets.UTF_8).length;
            if (utf8Bytes > 72) {
                throw new BusinessException(
                        BusinessErrorCode.INVALID_ARGUMENT,
                        "新密码 UTF-8 字节长度（" + utf8Bytes + "）不得超过 BCrypt 72 字节上限");
            }
            if (!deps.passwordCryptoPort().matchesLoginPassword(oldRawPassword, passwordHash)) {
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "原密码校验不通过");
            }
            this.passwordHash = deps.passwordCryptoPort().hashNewPassword(newRawPassword);
            this.tokenVersion = this.tokenVersion + 1;
            return deps.persistencePort().persistPasswordChangeAndRevokeAllSessions(this);
        }

        private List<Long> selectInitialRolesForSystem(
                FullPowerSystemAuthContext sysCtx,
                List<Long> explicitActiveRoleIds,
                ConstraintEvaluatorRegistry registry) {
            Long loginRootId = findEnabledLoginRoot(sysCtx.systemUiNodes(), sysCtx.systemCode());
            Set<Long> activatable = computeActivatableDirectRoles(directAssignedRoleIds, sysCtx);

            if (explicitActiveRoleIds != null) {
                if (explicitActiveRoleIds.isEmpty()) {
                    throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "登录激活角色集合不能为空");
                }
                Set<Long> chosen = new LinkedHashSet<>(explicitActiveRoleIds);
                assertAllActivatable(chosen, activatable);
                Set<Long> effRoles = RbacDerivationAlgorithms.computeEnabledClosure(
                        chosen, sysCtx.enabledRoleIds(), sysCtx.globalAdjacency());
                if (!effectiveUi(effRoles, sysCtx).contains(loginRootId)) {
                    throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "所选激活角色不含目标系统顶层 LOGIN 根权限");
                }
                assertDynamicCompliant(sysCtx, chosen, effRoles, registry);
                return List.copyOf(chosen);
            }

            if (activatable.isEmpty()) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "用户在目标系统无任何可激活角色");
            }
            Set<Long> fullEff = RbacDerivationAlgorithms.computeEnabledClosure(
                    activatable, sysCtx.enabledRoleIds(), sysCtx.globalAdjacency());
            Set<Long> fullUi = effectiveUi(fullEff, sysCtx);
            if (fullUi.contains(loginRootId) && dynamicViolations(sysCtx, activatable, fullEff, registry).isEmpty()) {
                return List.copyOf(activatable);
            }
            for (Long single : activatable) {
                Set<Long> singleSet = Set.of(single);
                Set<Long> singleEff = RbacDerivationAlgorithms.computeEnabledClosure(
                        singleSet, sysCtx.enabledRoleIds(), sysCtx.globalAdjacency());
                if (effectiveUi(singleEff, sysCtx).contains(loginRootId)
                        && dynamicViolations(sysCtx, singleSet, singleEff, registry).isEmpty()) {
                    return List.of(single);
                }
            }
            List<Long> ordered = List.copyOf(activatable);
            for (int i = 0; i < ordered.size(); i++) {
                for (int j = i + 1; j < ordered.size(); j++) {
                    Set<Long> pair = new LinkedHashSet<>(List.of(ordered.get(i), ordered.get(j)));
                    Set<Long> pairEff = RbacDerivationAlgorithms.computeEnabledClosure(
                            pair, sysCtx.enabledRoleIds(), sysCtx.globalAdjacency());
                    if (effectiveUi(pairEff, sysCtx).contains(loginRootId)
                            && dynamicViolations(sysCtx, pair, pairEff, registry).isEmpty()) {
                        return List.copyOf(pair);
                    }
                }
            }
            if (!fullUi.contains(loginRootId)) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "用户在目标系统缺少顶层 LOGIN 根权限");
            }
            assertDynamicCompliant(sysCtx, activatable, fullEff, registry);
            return List.copyOf(activatable);
        }

        private FullPowerIdentityCollaborators requireCollaborators() {
            if (collaborators == null) {
                throw new IllegalStateException("FullPowerUserAccount collaborators not attached; call reattachCollaborators() after deserialization/cache restore");
            }
            return collaborators;
        }

        public long id() { return id; }
        public String subject() { return subject; }
        public String username() { return username; }
        public String passwordHash() { return passwordHash; }
        public long tokenVersion() { return tokenVersion; }
        public Set<Long> directAssignedRoleIds() { return directAssignedRoleIds; }
    }

    /**
     * 满血用户会话领域对象：同时支撑 MVC 读写行为与 WebFlux 高频只读判定，支持缓存反序列化后 {@code reattachCollaborators}。
     */
    public static final class FullPowerUserSession implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private final long sessionId;
        private final long userId;
        private final String subject;
        private final String systemCode;
        private final String status;
        private final Instant expiresAt;
        private final long sessionVersion;
        private final boolean conflict;
        private final List<String> conflictReasons;
        private final List<Long> activatableDirectRoleIds;
        private List<Long> activeDirectRoleIds;
        private final List<String> effectiveRoleCodes;
        private final List<String> effectiveUiCodes;
        private final List<String> effectiveApiOperationIds;

        private transient FullPowerIdentityCollaborators collaborators;

        /**
         * 责任：构造满血用户会话对象。
         *
         * <p>GRASP：信息专家（Information Expert）。直接持有当前会话的有效角色闭包、UI 短码集、API 操作集与动态冲突状态。
         */
        public FullPowerUserSession(
                long sessionId,
                long userId,
                String subject,
                String systemCode,
                String status,
                Instant expiresAt,
                long sessionVersion,
                boolean conflict,
                List<String> conflictReasons,
                List<Long> activatableDirectRoleIds,
                List<Long> activeDirectRoleIds,
                List<String> effectiveRoleCodes,
                List<String> effectiveUiCodes,
                List<String> effectiveApiOperationIds,
                FullPowerIdentityCollaborators collaborators) {
            this.sessionId = sessionId;
            this.userId = userId;
            this.subject = subject;
            this.systemCode = systemCode;
            this.status = status;
            this.expiresAt = expiresAt;
            this.sessionVersion = sessionVersion;
            this.conflict = conflict;
            this.conflictReasons = List.copyOf(conflictReasons);
            this.activatableDirectRoleIds = List.copyOf(activatableDirectRoleIds);
            this.activeDirectRoleIds = List.copyOf(activeDirectRoleIds);
            this.effectiveRoleCodes = List.copyOf(effectiveRoleCodes);
            this.effectiveUiCodes = List.copyOf(effectiveUiCodes);
            this.effectiveApiOperationIds = List.copyOf(effectiveApiOperationIds);
            this.collaborators = collaborators;
        }

        /**
         * 责任：从 Redis 快照或序列化字节流恢复满血会话对象后重新挂载协作者。
         *
         * <p>GRASP：信息专家（Information Expert）。显式分离纯会话快照数据与运行期基础设施端口引用。
         */
        public FullPowerUserSession reattachCollaborators(FullPowerIdentityCollaborators collaborators) {
            this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
            return this;
        }

        /**
         * 责任：由满血会话对象直接产出 {@code GET /auth/me} 当前身份与受众系统合并权限视图。
         *
         * <p>GRASP：信息专家（Information Expert）。会话自身持有 {@code effectiveUiCodes} 与 {@code effectiveApiOperationIds}。
         */
        public CurrentIdentityResult toCurrentIdentity() {
            Set<String> merged = new LinkedHashSet<>(effectiveUiCodes);
            merged.addAll(effectiveApiOperationIds);
            return new CurrentIdentityResult(subject, effectiveRoleCodes, List.copyOf(merged));
        }

        /**
         * 责任：产出当前会话获准调用的全部后端 API {@code operationId} 列表。
         *
         * <p>GRASP：信息专家（Information Expert）。直接读取会话内已验签推导的 API 权限集合。
         */
        public ApiPermissionListResult toApiPermissionList() {
            return new ApiPermissionListResult(effectiveApiOperationIds);
        }

        /**
         * 责任：判定当前会话能否调用指定后端 API {@code operationId}，并原样回显 {@code operationId}。
         *
         * <p>GRASP：信息专家（Information Expert）。冲突会话一律返回 {@code allowed = false}，保持 Fail-closed。
         */
        public ApiPermissionCheckResult evaluateApiPermission(String operationId) {
            if (operationId == null || operationId.isBlank()) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "operationId 不能为空");
            }
            boolean allowed = !conflict && effectiveApiOperationIds.contains(operationId);
            return new ApiPermissionCheckResult(operationId, allowed);
        }

        /**
         * 责任：判定当前会话在受众系统是否拥有指定 UI 菜单/按钮权限短码。
         *
         * <p>GRASP：信息专家（Information Expert）。严格按当前受众系统 UI 权限集判定。
         */
        public UiPermissionCheckResult evaluateUiPermission(String permissionCode) {
            if (permissionCode == null || permissionCode.isBlank()) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "permission 不能为空");
            }
            boolean allowed = !conflict && effectiveUiCodes.contains(permissionCode);
            return new UiPermissionCheckResult(permissionCode, allowed);
        }

        /**
         * 责任：通过自身协作端口构建完整的会话激活角色与动态约束视图。
         *
         * <p>GRASP：信息专家（Information Expert）。由满血会话对象协同持久化端口补齐角色展示名与动态规则提示。
         */
        public SessionActiveRolesResult toActiveRolesView() {
            return requireCollaborators().persistencePort().buildSessionActiveRolesView(this);
        }

        /**
         * 责任：由满血会话对象自身解析退出令牌并委托端口撤销会话与持久化 {@code jti}。
         *
         * <p>GRASP：信息专家（Information Expert）。退出行为直接作用在当前会话实例自身。
         */
        public void logout(String rawBearerToken) {
            FullPowerIdentityCollaborators deps = requireCollaborators();
            if (rawBearerToken == null || rawBearerToken.isBlank()) {
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "缺少 Bearer 访问令牌");
            }
            String raw = rawBearerToken.startsWith("Bearer ")
                    ? rawBearerToken.substring("Bearer ".length()).trim()
                    : rawBearerToken.trim();
            VerifiedJwtClaims claims = deps.jwtTokenPort().parseAndVerify(raw);
            deps.persistencePort().persistSessionRevocationAndJti(
                    sessionId, userId, systemCode, subject, claims.jti(), claims.expiresAt());
        }

        /**
         * 责任：由满血会话对象自身完成乐观锁 {@code expectedVersion} 核对、直接指派子集校验、{@code LOGIN} 根校验、动态会话约束评估及落库刷新。
         *
         * <p>GRASP：信息专家与多态（Information Expert &amp; Polymorphism）。无需外部应用层编排，满血会话对象自主驱动校验与持久化闭环。
         */
        public SessionActiveRolesResult switchActiveRoles(
                long expectedVersion,
                List<Long> requestedRoleIds,
                Set<Long> verifiedDirectAssignedRoles,
                Instant now) {
            FullPowerIdentityCollaborators deps = requireCollaborators();
            if (!"ACTIVE".equals(status) || (expiresAt != null && !expiresAt.isAfter(now))) {
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期");
            }
            if (this.sessionVersion != expectedVersion) {
                throw new BusinessException(
                        BusinessErrorCode.VERSION_CONFLICT,
                        "会话并发版本冲突，预期 version=" + expectedVersion + "，实际=" + this.sessionVersion);
            }
            FullPowerSystemAuthContext sysCtx = deps.persistencePort().loadSystemAuthContext(systemCode);
            if (!sysCtx.systemEnabled()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用，禁止切换会话角色");
            }
            Long loginRootId = findEnabledLoginRoot(sysCtx.systemUiNodes(), sysCtx.systemCode());
            Set<Long> activatable = computeActivatableDirectRoles(verifiedDirectAssignedRoles, sysCtx);
            Set<Long> requestedSet = new LinkedHashSet<>(requestedRoleIds);
            assertAllActivatable(requestedSet, activatable);

            Set<Long> effClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                    requestedSet, sysCtx.enabledRoleIds(), sysCtx.globalAdjacency());
            if (!requestedSet.isEmpty() && !effectiveUi(effClosure, sysCtx).contains(loginRootId)) {
                throw new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING,
                        "非空激活角色集合在目标系统必须包含顶层 LOGIN 根权限");
            }
            assertDynamicCompliant(sysCtx, requestedSet, effClosure, deps.constraintEvaluatorRegistry());

            this.activeDirectRoleIds = List.copyOf(requestedSet);
            FullPowerUserSession refreshed = deps.persistencePort()
                    .persistReplacedSessionActiveRoles(sessionId, systemCode, this.activeDirectRoleIds);
            return refreshed.toActiveRolesView();
        }

        private FullPowerIdentityCollaborators requireCollaborators() {
            if (collaborators == null) {
                throw new IllegalStateException("FullPowerUserSession collaborators not attached; call reattachCollaborators() after deserialization/cache restore");
            }
            return collaborators;
        }

        public long sessionId() { return sessionId; }
        public long userId() { return userId; }
        public String subject() { return subject; }
        public String systemCode() { return systemCode; }
        public long sessionVersion() { return sessionVersion; }
        public boolean conflict() { return conflict; }
        public List<String> conflictReasons() { return conflictReasons; }
        public List<Long> activatableDirectRoleIds() { return activatableDirectRoleIds; }
        public List<Long> activeDirectRoleIds() { return activeDirectRoleIds; }
        public List<String> effectiveRoleCodes() { return effectiveRoleCodes; }
        public List<String> effectiveUiCodes() { return effectiveUiCodes; }
        public List<String> effectiveApiOperationIds() { return effectiveApiOperationIds; }
    }

    static Set<Long> computeActivatableDirectRoles(Set<Long> directAssigned, FullPowerSystemAuthContext sysCtx) {
        Set<Long> activatable = new LinkedHashSet<>();
        for (Long rid : directAssigned) {
            if (!sysCtx.enabledRoleIds().contains(rid)) {
                continue;
            }
            Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                    List.of(rid), sysCtx.enabledRoleIds(), sysCtx.globalAdjacency());
            if (!effectiveUi(closure, sysCtx).isEmpty()) {
                activatable.add(rid);
            }
        }
        return Set.copyOf(activatable);
    }

    static void assertAllActivatable(Set<Long> requested, Set<Long> activatable) {
        for (Long rid : requested) {
            if (!activatable.contains(rid)) {
                throw new BusinessException(
                        BusinessErrorCode.ROLE_NOT_ACTIVATABLE,
                        "角色 ID=" + rid + " 非用户直接指派的可激活角色（禁止跳过父角色直接激活继承子角色）");
            }
        }
    }

    static Set<Long> effectiveUi(Set<Long> roleClosure, FullPowerSystemAuthContext sysCtx) {
        Set<Long> raw = new LinkedHashSet<>();
        for (Long rid : roleClosure) {
            raw.addAll(sysCtx.systemDirectGrants().getOrDefault(rid, Set.of()));
        }
        return RbacDerivationAlgorithms.computeEffectiveUiIds(raw, sysCtx.systemUiNodes());
    }

    static Long findEnabledLoginRoot(Map<Long, UiNodeSpec> uiNodes, String systemCode) {
        return uiNodes.values().stream()
                .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                .map(UiNodeSpec::id)
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "目标系统 " + systemCode + " 顶层 LOGIN 根菜单未启用"));
    }

    static List<ConstraintViolationDetail> dynamicViolations(
            FullPowerSystemAuthContext sysCtx,
            Set<Long> activeDirect,
            Set<Long> effectiveClosure,
            ConstraintEvaluatorRegistry registry) {
        ConstraintEvaluationContext ctx = new ConstraintEvaluationContext(
                sysCtx.systemCode(), sysCtx.enabledRoleIds(), Map.of(), Map.of(), Map.of(), activeDirect, effectiveClosure);
        return registry.evaluateRules(
                sysCtx.enabledSwitchCategories(), sysCtx.systemRules(), EnforcementPhase.DYNAMIC_SESSION, ctx);
    }

    static void assertDynamicCompliant(
            FullPowerSystemAuthContext sysCtx,
            Set<Long> activeDirect,
            Set<Long> effectiveClosure,
            ConstraintEvaluatorRegistry registry) {
        List<ConstraintViolationDetail> violations = dynamicViolations(sysCtx, activeDirect, effectiveClosure, registry);
        if (!violations.isEmpty()) {
            ConstraintViolationDetail first = violations.get(0);
            throw new BusinessException(
                    BusinessErrorCode.SESSION_CONSTRAINT_VIOLATION,
                    first.messageZh(),
                    Map.of("ruleCode", first.ruleCode(), "ruleName", first.ruleName(), "scope", first.key().scope()));
        }
    }
}
