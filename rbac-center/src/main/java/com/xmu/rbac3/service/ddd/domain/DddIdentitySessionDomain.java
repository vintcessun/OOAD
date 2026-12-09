package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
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
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 范式二（{@code ddd} 领域驱动设计）：链路二纯净领域模型、领域策略与 DDD 专属仓储端口。
 *
 * <p>严格遵守 DDD 纯净性红线：零 Spring、零 JPA、零 Redis/MongoDB、零 Servlet 依赖，
 * 将账号锁定准入、口令策略推进、直接角色激活不变量、{@code LOGIN} 根权限底线与会话乐观锁变迁内聚于聚合内部。
 */
public final class DddIdentitySessionDomain {

    private DddIdentitySessionDomain() {
    }

    /** 认证快照读模型（纯净值对象）。 */
    public record SessionIdentityProjection(
            long userId,
            String subject,
            long sessionId,
            String systemCode,
            long sessionVersion,
            boolean conflict,
            List<String> effectiveRoles,
            List<String> effectiveUiPermissions,
            List<String> effectiveApiOperations
    ) {
        /**
         * 责任：合并当前受众系统有效 UI 短码与映射推导出的 API {@code operationId} 并集。
         *
         * <p>GRASP：信息专家（Information Expert）。由持有两类权限短码的投影值对象自行产出合并视图。
         */
        public List<String> mergedPermissions() {
            Set<String> merged = new LinkedHashSet<>(effectiveUiPermissions);
            merged.addAll(effectiveApiOperations);
            return List.copyOf(merged);
        }
    }

    /**
     * 目标业务系统的会话激活策略上下文（值对象）。
     */
    public record SystemSessionPolicyContext(
            long systemId,
            String systemCode,
            boolean systemEnabled,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> globalAdjacency,
            Map<Long, UiNodeSpec> systemUiNodes,
            Map<Long, Set<Long>> systemDirectGrants,
            Set<String> enabledSwitchCategories,
            List<ConstraintRuleSpec> systemRules
    ) {
        /**
         * 责任：校验目标系统处于启用态，否则按登录或会话切换场景抛出领域异常。
         *
         * <p>GRASP：信息专家（Information Expert）。系统启用态属于系统上下文自身的不变量。
         */
        public void assertSystemEnabled() {
            if (!systemEnabled) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用");
            }
        }

        /**
         * 责任：计算指定用户在当前系统的可激活直接角色集合 {@code R_activatable(u, S)}。
         *
         * <p>GRASP：信息专家（Information Expert）。唯有在当前系统有效闭包非空的直接指派启用角色才允许被会话激活。
         */
        public Set<Long> computeActivatableDirectRoles(Set<Long> directAssignedRoles) {
            Set<Long> activatable = new LinkedHashSet<>();
            for (Long rid : directAssignedRoles) {
                if (!enabledRoleIds.contains(rid)) {
                    continue;
                }
                Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                        List.of(rid), enabledRoleIds, globalAdjacency);
                if (!effectiveUiIds(closure).isEmpty()) {
                    activatable.add(rid);
                }
            }
            return Set.copyOf(activatable);
        }

        /**
         * 责任：在登录阶段选定并验证初始激活的直接指派角色集合，强制校验直接角色限制、{@code LOGIN} 根权限与动态会话约束。
         *
         * <p>GRASP：信息专家与多态（Information Expert &amp; Polymorphism）。将 RBAC3 会话角色激活规则内聚于领域策略，并通过策略注册表评估动态约束。
         */
        public List<Long> selectInitialLoginRoles(
                Set<Long> directAssignedRoles,
                List<Long> explicitActiveRoleIds,
                ConstraintEvaluatorRegistry evaluatorRegistry) {
            assertSystemEnabled();
            Long loginRootId = requireEnabledLoginRootId();
            Set<Long> activatable = computeActivatableDirectRoles(directAssignedRoles);

            if (explicitActiveRoleIds != null) {
                if (explicitActiveRoleIds.isEmpty()) {
                    throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "登录激活角色集合不能为空");
                }
                Set<Long> chosen = new LinkedHashSet<>(explicitActiveRoleIds);
                assertSubsetOfActivatable(chosen, activatable);
                Set<Long> effRoles = RbacDerivationAlgorithms.computeEnabledClosure(chosen, enabledRoleIds, globalAdjacency);
                if (!effectiveUiIds(effRoles).contains(loginRootId)) {
                    throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "所选激活角色不含目标系统顶层 LOGIN 根权限");
                }
                assertDynamicCompliant(chosen, effRoles, evaluatorRegistry);
                return List.copyOf(chosen);
            }

            if (activatable.isEmpty()) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "用户在目标系统无任何可激活角色");
            }
            Set<Long> fullEff = RbacDerivationAlgorithms.computeEnabledClosure(activatable, enabledRoleIds, globalAdjacency);
            Set<Long> fullUi = effectiveUiIds(fullEff);
            if (fullUi.contains(loginRootId) && dynamicViolations(activatable, fullEff, evaluatorRegistry).isEmpty()) {
                return List.copyOf(activatable);
            }
            for (Long single : activatable) {
                Set<Long> singleSet = Set.of(single);
                Set<Long> singleEff = RbacDerivationAlgorithms.computeEnabledClosure(singleSet, enabledRoleIds, globalAdjacency);
                if (effectiveUiIds(singleEff).contains(loginRootId)
                        && dynamicViolations(singleSet, singleEff, evaluatorRegistry).isEmpty()) {
                    return List.of(single);
                }
            }
            List<Long> ordered = List.copyOf(activatable);
            for (int i = 0; i < ordered.size(); i++) {
                for (int j = i + 1; j < ordered.size(); j++) {
                    Set<Long> pair = new LinkedHashSet<>(List.of(ordered.get(i), ordered.get(j)));
                    Set<Long> pairEff = RbacDerivationAlgorithms.computeEnabledClosure(pair, enabledRoleIds, globalAdjacency);
                    if (effectiveUiIds(pairEff).contains(loginRootId)
                            && dynamicViolations(pair, pairEff, evaluatorRegistry).isEmpty()) {
                        return List.copyOf(pair);
                    }
                }
            }
            if (!fullUi.contains(loginRootId)) {
                throw new BusinessException(BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "用户在目标系统缺少顶层 LOGIN 根权限");
            }
            assertDynamicCompliant(activatable, fullEff, evaluatorRegistry);
            return List.copyOf(activatable);
        }

        /**
         * 责任：校验会话运行期切换的目标直接角色集合（允许空集降权或合法非空子集自救）。
         *
         * <p>GRASP：信息专家（Information Expert）。集中保证非空激活集必含 {@code LOGIN} 根且绝不越权激活未直接指派的继承角色。
         */
        public void validateReplacementRoles(
                Set<Long> directAssignedRoles,
                Set<Long> requestedDirectRoles,
                ConstraintEvaluatorRegistry evaluatorRegistry) {
            assertSystemEnabled();
            Long loginRootId = requireEnabledLoginRootId();
            Set<Long> activatable = computeActivatableDirectRoles(directAssignedRoles);
            assertSubsetOfActivatable(requestedDirectRoles, activatable);

            Set<Long> effRoles = RbacDerivationAlgorithms.computeEnabledClosure(
                    requestedDirectRoles, enabledRoleIds, globalAdjacency);
            if (!requestedDirectRoles.isEmpty() && !effectiveUiIds(effRoles).contains(loginRootId)) {
                throw new BusinessException(
                        BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING,
                        "非空激活角色集合必须包含目标系统顶层 LOGIN 根权限");
            }
            assertDynamicCompliant(requestedDirectRoles, effRoles, evaluatorRegistry);
        }

        private void assertSubsetOfActivatable(Set<Long> requested, Set<Long> activatable) {
            for (Long r : requested) {
                if (!activatable.contains(r)) {
                    throw new BusinessException(
                            BusinessErrorCode.ROLE_NOT_ACTIVATABLE,
                            "角色 ID=" + r + " 非用户直接指派的可激活角色（禁止跳过父角色直接激活继承子角色）");
                }
            }
        }

        private Set<Long> effectiveUiIds(Set<Long> roleClosure) {
            Set<Long> raw = new LinkedHashSet<>();
            for (Long rid : roleClosure) {
                raw.addAll(systemDirectGrants.getOrDefault(rid, Set.of()));
            }
            return RbacDerivationAlgorithms.computeEffectiveUiIds(raw, systemUiNodes);
        }

        private Long requireEnabledLoginRootId() {
            return systemUiNodes.values().stream()
                    .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                    .map(UiNodeSpec::id)
                    .findFirst()
                    .orElseThrow(() -> new BusinessException(
                            BusinessErrorCode.LOGIN_ROOT_PERMISSION_MISSING, "目标系统 LOGIN 根菜单未启用"));
        }

        private List<ConstraintViolationDetail> dynamicViolations(
                Set<Long> activeDirect,
                Set<Long> effectiveClosure,
                ConstraintEvaluatorRegistry registry) {
            ConstraintEvaluationContext ctx = new ConstraintEvaluationContext(
                    systemCode, enabledRoleIds, Map.of(), Map.of(), Map.of(), activeDirect, effectiveClosure);
            return registry.evaluateRules(enabledSwitchCategories, systemRules, EnforcementPhase.DYNAMIC_SESSION, ctx);
        }

        private void assertDynamicCompliant(
                Set<Long> activeDirect,
                Set<Long> effectiveClosure,
                ConstraintEvaluatorRegistry registry) {
            List<ConstraintViolationDetail> violations = dynamicViolations(activeDirect, effectiveClosure, registry);
            if (!violations.isEmpty()) {
                ConstraintViolationDetail first = violations.get(0);
                throw new BusinessException(
                        BusinessErrorCode.SESSION_CONSTRAINT_VIOLATION,
                        first.messageZh(),
                        Map.of("ruleCode", first.ruleCode(), "ruleName", first.ruleName(), "scope", first.key().scope()));
            }
        }
    }

    /**
     * 用户账号聚合根（封装登录状态准入、BCrypt 口令核验与改密 {@code tokenVersion} 演进）。
     */
    public static final class UserAccountAggregate {
        private final long id;
        private final String subject;
        private final String username;
        private String passwordHash;
        private final String status;
        private long tokenVersion;
        private final int failedLoginCount;
        private final Instant lockedUntil;
        private final Set<Long> directAssignedRoleIds;

        /**
         * 责任：重建用户账号聚合根及其经 HMAC 验签后的直接角色集合。
         *
         * <p>GRASP：信息专家（Information Expert）。聚合根完整持有口令哈希、令牌世代、锁定状态与直接角色边界。
         */
        public UserAccountAggregate(
                long id,
                String subject,
                String username,
                String passwordHash,
                String status,
                long tokenVersion,
                int failedLoginCount,
                Instant lockedUntil,
                Set<Long> directAssignedRoleIds) {
            this.id = id;
            this.subject = subject;
            this.username = username;
            this.passwordHash = passwordHash;
            this.status = status;
            this.tokenVersion = tokenVersion;
            this.failedLoginCount = failedLoginCount;
            this.lockedUntil = lockedUntil;
            this.directAssignedRoleIds = Set.copyOf(directAssignedRoleIds);
        }

        /**
         * 责任：校验账号处于活动状态且未处于连续失败锁定期。
         *
         * <p>GRASP：信息专家（Information Expert）。账号自身拥有 {@code status} 与 {@code lockedUntil}，是最适合判定准入资格的对象。
         */
        public void assertEligibleForLogin(Instant now) {
            if (!"ACTIVE".equals(status)) {
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "账号已停用或已注销");
            }
            if (lockedUntil != null && lockedUntil.isAfter(now)) {
                throw new BusinessException(BusinessErrorCode.ACCOUNT_LOCKED, "账号因连续密码错误处于锁定期，请稍后再试");
            }
        }

        /**
         * 责任：校验登录明文口令是否与当前 BCrypt 哈希匹配。
         *
         * <p>GRASP：保护变化（Protected Variations）。通过 {@link PasswordCryptoPort} 屏蔽底层 BCrypt 与 72 字节检查细节。
         */
        public boolean matchesPassword(String rawPassword, PasswordCryptoPort cryptoPort) {
            return cryptoPort.matchesLoginPassword(rawPassword, passwordHash);
        }

        /**
         * 责任：执行本人改密业务规则（校验新密码长度与 UTF-8 {@code <= 72} 字节、核对旧密码、更新哈希并递增 {@code tokenVersion}）。
         *
         * <p>GRASP：信息专家与高内聚（Information Expert &amp; High Cohesion）。确保每次口令变更必定原子推进 {@code tokenVersion}。
         */
        public void changePassword(String oldRawPassword, String newRawPassword, PasswordCryptoPort cryptoPort) {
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
            if (!cryptoPort.matchesLoginPassword(oldRawPassword, passwordHash)) {
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "原密码校验不通过");
            }
            this.passwordHash = cryptoPort.hashNewPassword(newRawPassword);
            this.tokenVersion = this.tokenVersion + 1;
        }

        public long id() { return id; }
        public String subject() { return subject; }
        public String username() { return username; }
        public String passwordHash() { return passwordHash; }
        public long tokenVersion() { return tokenVersion; }
        public int failedLoginCount() { return failedLoginCount; }
        public Instant lockedUntil() { return lockedUntil; }
        public Set<Long> directAssignedRoleIds() { return directAssignedRoleIds; }
    }

    /**
     * 用户会话聚合根（封装乐观锁版本核对与激活角色子集切换）。
     */
    public static final class UserSessionAggregate {
        private final long sessionId;
        private final long userId;
        private final long systemId;
        private final String systemCode;
        private final String status;
        private final Instant expiresAt;
        private final long version;
        private List<Long> activeDirectRoleIds;

        /**
         * 责任：重建会话聚合根状态。
         *
         * <p>GRASP：信息专家（Information Expert）。聚合根持有会话自身版本、有效期与当前直接激活角色集。
         */
        public UserSessionAggregate(
                long sessionId,
                long userId,
                long systemId,
                String systemCode,
                String status,
                Instant expiresAt,
                long version,
                List<Long> activeDirectRoleIds) {
            this.sessionId = sessionId;
            this.userId = userId;
            this.systemId = systemId;
            this.systemCode = systemCode;
            this.status = status;
            this.expiresAt = expiresAt;
            this.version = version;
            this.activeDirectRoleIds = List.copyOf(activeDirectRoleIds);
        }

        /**
         * 责任：在校验会话有效性、乐观锁 {@code expectedVersion} 与目标系统动态约束后，替换激活直接角色集。
         *
         * <p>GRASP：信息专家（Information Expert）。把版本冲突检测与激活子集切换统一收敛于会话聚合内部。
         */
        public List<Long> replaceActiveRoles(
                long expectedVersion,
                List<Long> requestedRoleIds,
                Set<Long> userDirectAssignedRoles,
                SystemSessionPolicyContext policyContext,
                ConstraintEvaluatorRegistry evaluatorRegistry,
                Instant now) {
            if (!"ACTIVE".equals(status) || !expiresAt.isAfter(now)) {
                throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期");
            }
            if (this.version != expectedVersion) {
                throw new BusinessException(
                        BusinessErrorCode.VERSION_CONFLICT,
                        "会话并发版本冲突，预期 version=" + expectedVersion + "，实际=" + this.version);
            }
            Set<Long> deduplicated = new LinkedHashSet<>(requestedRoleIds);
            policyContext.validateReplacementRoles(userDirectAssignedRoles, deduplicated, evaluatorRegistry);
            List<Long> before = this.activeDirectRoleIds;
            this.activeDirectRoleIds = List.copyOf(deduplicated);
            return before;
        }

        public long sessionId() { return sessionId; }
        public long userId() { return userId; }
        public long systemId() { return systemId; }
        public String systemCode() { return systemCode; }
        public long version() { return version; }
        public List<Long> activeDirectRoleIds() { return activeDirectRoleIds; }
    }

    /**
     * DDD 专属身份、会话与组织目录仓储端口（收发 DDD 纯净领域对象，与 structured / fullpower 完全解耦）。
     */
    public interface DddIdentityDirectoryRepository {

        SystemSessionPolicyContext loadSystemSessionPolicy(String systemCode);

        Optional<UserAccountAggregate> findVerifiedUserByUsername(String username);

        UserAccountAggregate loadVerifiedUserForUpdate(long userId);

        boolean recordFailedLoginAttemptInNewTx(long userId, String systemCode);

        void recordUnknownUsernameAttempt(String username, String systemCode);

        void recordLockedLoginRejection(UserAccountAggregate user, String systemCode);

        void clearFailedAttemptsAndLogSuccess(UserAccountAggregate user, String systemCode);

        long createActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt);

        void revokeSessionAndPersistJti(long sessionId, long userId, String audienceSystemCode, String subject, String jti, Instant expiresAt);

        int saveUpdatedPasswordAndRevokeAllSessions(UserAccountAggregate user);

        SessionIdentityProjection loadSessionIdentityProjection(long sessionId, String expectedSystemCode);

        SessionActiveRolesResult loadSessionActiveRolesView(long sessionId, String expectedSystemCode);

        UserSessionAggregate loadSessionForUpdate(long sessionId);

        Set<Long> loadVerifiedUserDirectRoleIds(long userId);

        SessionActiveRolesResult saveSessionActiveRoles(UserSessionAggregate session);

        DepartmentPageResult queryEnabledDepartments(DepartmentDirectoryQuery query);

        DepartmentUserPageResult queryEnabledDepartmentUsers(DepartmentUserQuery query);

        LookupUserResult lookupActiveUserBySubject(String subject);
    }
}
