package com.xmu.rbac3.infrastructure.persistence.adapter.fullpower;

import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.TokenRevocationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerIdentityPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ActivatableRoleItem;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.DynamicConstraintHint;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentItemResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserItemResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

/**
 * 范式三（{@code fullpower}，Servlet MVC 平面）专属的身份、会话与组织目录 JPA 持久化适配器。
 */
@Repository
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class JpaFullPowerIdentityDirectoryAdapter implements FullPowerIdentityPersistencePort {

    private final SharedRbacPersistenceSupport support;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;

    /**
     * 责任：注入共享持久化密码学底座与独立事务失败锁定辅助组件。
     *
     * <p>GRASP：保护变化（Protected Variations）。向 FullPower 领域对象隐藏 JPA 实体、AES 解密与三表 HMAC 细节。
     */
    public JpaFullPowerIdentityDirectoryAdapter(
            SharedRbacPersistenceSupport support,
            LoginAttemptPersistenceSupport loginAttemptSupport) {
        this.support = support;
        this.loginAttemptSupport = loginAttemptSupport;
    }

    @Override
    public FullPowerSystemAuthContext loadSystemAuthContext(String systemCode) {
        SystemEntity system = support.systemRepo().findByCode(systemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在: " + systemCode));
        Set<Long> enabledRoleIds = support.roleRepo().findAllByOrderByIdAsc().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        return new FullPowerSystemAuthContext(
                system.getId(),
                system.getCode(),
                "ENABLED".equals(system.getStatus()),
                enabledRoleIds,
                support.loadGlobalAdjacency(),
                support.loadSystemUiNodes(system.getId()),
                support.loadVerifiedDirectGrantsBySystem(system.getId()),
                support.loadEnabledSwitchCategories(system.getId()),
                support.loadSystemConstraintSpecs(system));
    }

    @Override
    public Optional<FullPowerUserAccount> findUserAccountByUsername(String username) {
        return support.userRepo().findByUsername(username).map(this::toFullPowerAccountWithoutCollaborators);
    }

    @Override
    public FullPowerUserAccount loadUserAccountForUpdate(long userId) {
        UserEntity user = support.userRepo().findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        return toFullPowerAccountWithoutCollaborators(user);
    }

    @Override
    public boolean recordFailedAttemptInNewTx(long userId, String systemCode) {
        return loginAttemptSupport.recordFailedAttemptAndResign(userId, systemCode);
    }

    @Override
    public void recordUnknownUsernameSecurityLog(String username, String systemCode) {
        loginAttemptSupport.recordSecurityEvent(
                "LOGIN_UNKNOWN_USERNAME", "WARN", systemCode, username,
                "sys_user", username, "未知用户名尝试登录");
    }

    @Override
    public void recordLockedRejectionSecurityLog(long userId, String subject, Instant lockedUntil, String systemCode) {
        loginAttemptSupport.recordSecurityEvent(
                "LOGIN_REJECTED_LOCKED", "WARN", systemCode, subject,
                "sys_user", String.valueOf(userId), "锁定期内拒绝登录，解锁时间=" + lockedUntil);
    }

    @Override
    public void clearFailedAttemptsOnLoginSuccess(long userId, String systemCode) {
        UserEntity entity = support.userRepo().findById(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        loginAttemptSupport.clearFailedAttemptsOnSuccess(entity, systemCode);
    }

    @Override
    public long persistNewActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt) {
        SessionEntity session = new SessionEntity();
        session.setUserId(userId);
        session.setSystemId(systemId);
        session.setStatus("ACTIVE");
        session.setCreatedAt(Instant.now());
        session.setExpiresAt(expiresAt);
        session = support.sessionRepo().saveAndFlush(session);
        for (Long rid : activeDirectRoleIds) {
            support.sessionActiveRoleRepo().save(new SessionActiveRoleEntity(session.getId(), rid));
        }
        support.sessionActiveRoleRepo().flush();
        return session.getId();
    }

    @Override
    public int persistPasswordChangeAndRevokeAllSessions(FullPowerUserAccount account) {
        UserEntity entity = support.userRepo().findByIdForUpdate(account.id())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        support.verifyUserIntegrity(entity);
        entity.setPasswordHash(account.passwordHash());
        entity.setTokenVersion(account.tokenVersion());
        entity.setMustChangePassword(false);
        entity.setFailedLoginCount(0);
        entity.setLockedUntil(null);
        support.resignUserRow(entity);
        support.userRepo().saveAndFlush(entity);
        return support.sessionRepo().revokeAllActiveByUserId(entity.getId());
    }

    @Override
    public FullPowerUserSession loadUserSession(long sessionId, String expectedSystemCode, boolean forUpdate) {
        SessionEntity sessionEntity = forUpdate
                ? support.sessionRepo().findByIdForUpdate(sessionId)
                        .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"))
                : support.sessionRepo().findById(sessionId)
                        .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        CachedSessionAuthzSnapshot snapshot = support.loadOrComputeSessionSnapshot(sessionId, expectedSystemCode);
        return new FullPowerUserSession(
                snapshot.sessionId(),
                snapshot.userId(),
                snapshot.subject(),
                snapshot.systemCode(),
                sessionEntity.getStatus(),
                sessionEntity.getExpiresAt(),
                snapshot.sessionVersion(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                snapshot.activatableDirectRoleIds(),
                snapshot.activeDirectRoleIds(),
                snapshot.effectiveRoleCodes(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds(),
                null);
    }

    @Override
    public void persistSessionRevocationAndJti(
            long sessionId,
            long userId,
            String systemCode,
            String subject,
            String jti,
            Instant expiresAt) {
        support.sessionRepo().findByIdForUpdate(sessionId).ifPresent(session -> {
            session.setStatus("REVOKED");
            support.sessionRepo().saveAndFlush(session);
        });
        if (!support.tokenRevocationRepo().existsByJti(jti)) {
            TokenRevocationEntity rev = new TokenRevocationEntity();
            rev.setJti(jti);
            rev.setSubject(subject);
            rev.setCreatedAt(Instant.now());
            rev.setExpiresAt(expiresAt);
            support.tokenRevocationRepo().saveAndFlush(rev);
        }
        loginAttemptSupport.recordSecurityEvent(
                "LOGOUT_SESSION_REVOKED", "INFO", systemCode, subject,
                "sys_token_revocation", jti, "用户主动退出当前会话 sessionId=" + sessionId);
    }

    @Override
    public SessionActiveRolesResult buildSessionActiveRolesView(FullPowerUserSession session) {
        Map<Long, RoleEntity> rolesById = support.roleRepo().findAllByOrderByIdAsc().stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> r, (a, b) -> a, LinkedHashMap::new));
        List<ActivatableRoleItem> activatable = session.activatableDirectRoleIds().stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(r -> new ActivatableRoleItem(r.getId(), r.getCode(), r.getName()))
                .toList();
        SystemEntity system = support.systemRepo().findByCode(session.systemCode())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "系统不存在"));
        Set<String> enabledSwitches = support.loadEnabledSwitchCategories(system.getId());
        List<DynamicConstraintHint> dynamicHints = new ArrayList<>();
        for (ConstraintRuleSpec spec : support.loadSystemConstraintSpecs(system)) {
            if (!spec.enabled() || !enabledSwitches.contains(spec.key().switchCategory())) {
                continue;
            }
            if ("DSD".equals(spec.scope()) || "DYNAMIC_CO".equals(spec.scope()) || "SESSION_ROLE_COUNT".equals(spec.scope())) {
                List<Long> related = new ArrayList<>();
                if (spec.antecedentRoleId() != null) related.add(spec.antecedentRoleId());
                related.addAll(spec.memberRoleIds());
                related.addAll(spec.consequentRoleIds());
                dynamicHints.add(new DynamicConstraintHint(
                        spec.code(), spec.name(), spec.scope(), spec.minCount(), spec.maxCount(), List.copyOf(related)));
            }
        }
        Set<String> merged = new LinkedHashSet<>(session.effectiveUiCodes());
        merged.addAll(session.effectiveApiOperationIds());
        return new SessionActiveRolesResult(
                session.sessionId(),
                session.sessionVersion(),
                session.conflict(),
                session.conflictReasons(),
                activatable,
                session.activeDirectRoleIds(),
                List.copyOf(dynamicHints),
                List.copyOf(merged));
    }

    @Override
    public FullPowerUserSession persistReplacedSessionActiveRoles(
            long sessionId,
            String systemCode,
            List<Long> newActiveDirectRoles) {
        SessionEntity entity = support.sessionRepo().findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        entity.setExpiresAt(entity.getExpiresAt().plusMillis(1));
        entity = support.sessionRepo().saveAndFlush(entity);
        long sid = entity.getId();

        support.sessionActiveRoleRepo().deleteBySessionId(sid);
        for (Long rid : newActiveDirectRoles) {
            support.sessionActiveRoleRepo().save(new SessionActiveRoleEntity(sid, rid));
        }
        support.sessionActiveRoleRepo().flush();
        Instant refreshedExp = entity.getExpiresAt();
        // 返回已重算并回填作用域 Redis 缓存的新满血会话状态
        CachedSessionAuthzSnapshot refreshed = support.loadOrComputeSessionSnapshot(sid, systemCode);
        return new FullPowerUserSession(
                refreshed.sessionId(),
                refreshed.userId(),
                refreshed.subject(),
                refreshed.systemCode(),
                "ACTIVE",
                refreshedExp,
                refreshed.sessionVersion(),
                refreshed.conflict(),
                refreshed.conflictReasons(),
                refreshed.activatableDirectRoleIds(),
                refreshed.activeDirectRoleIds(),
                refreshed.effectiveRoleCodes(),
                refreshed.effectiveUiCodes(),
                refreshed.effectiveApiOperationIds(),
                new com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerIdentityCollaborators(
                        this,
                        new UnsupportedPasswordPort(),
                        new UnsupportedJwtPort(),
                        support.constraintEvaluatorRegistry()));
    }

    @Override
    public DepartmentPageResult queryEnabledDepartments(DepartmentDirectoryQuery query) {
        PageRequest pageable = PageRequest.of(query.page() - 1, query.pageSize());
        String kw = query.keyword() == null ? "" : query.keyword().trim();
        Page<DepartmentEntity> pageData;
        if (!kw.isEmpty()) {
            pageData = support.departmentRepo().searchEnabledByKeyword(kw, pageable);
        } else if (query.parentId() == null) {
            pageData = support.departmentRepo().findEnabledRoots(pageable);
        } else {
            pageData = support.departmentRepo().findEnabledByParentId(query.parentId(), pageable);
        }
        List<DepartmentEntity> content = pageData.getContent();
        Set<Long> parentsWithChildren = content.isEmpty()
                ? Set.of()
                : new HashSet<>(support.departmentRepo().findParentIdsHavingEnabledChildren(
                        content.stream().map(DepartmentEntity::getId).toList()));
        List<DepartmentItemResult> items = content.stream()
                .map(d -> new DepartmentItemResult(
                        d.getId(), d.getCode(), d.getName(), d.getParentId(), parentsWithChildren.contains(d.getId())))
                .toList();
        return new DepartmentPageResult(query.page(), query.pageSize(), pageData.getTotalElements(), items);
    }

    @Override
    public DepartmentUserPageResult queryEnabledDepartmentUsers(DepartmentUserQuery query) {
        DepartmentEntity dept = support.departmentRepo().findById(query.departmentId())
                .filter(d -> "ENABLED".equals(d.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "启用部门不存在: " + query.departmentId()));
        String kw = query.keyword() == null ? "" : query.keyword().trim().toLowerCase(Locale.ROOT);
        List<DepartmentUserItemResult> matched = new ArrayList<>();
        for (UserEntity u : support.userRepo().findByDepartmentIdAndStatusOrderByIdAsc(dept.getId(), "ACTIVE")) {
            support.verifyUserIntegrity(u);
            String name = support.fieldEncryptionPort().decryptUserPii(
                    u.getSubject(), "name", u.getNameCiphertext(), u.getNameNonce(), u.getPiiKeyVersion());
            String no = support.fieldEncryptionPort().decryptUserPii(
                    u.getSubject(), "no", u.getNoCiphertext(), u.getNoNonce(), u.getPiiKeyVersion());
            String safeNo = no == null ? u.getUsername() : no;
            if (kw.isEmpty()
                    || u.getSubject().toLowerCase(Locale.ROOT).contains(kw)
                    || safeNo.toLowerCase(Locale.ROOT).contains(kw)
                    || (name != null && name.toLowerCase(Locale.ROOT).contains(kw))) {
                matched.add(new DepartmentUserItemResult(u.getSubject(), safeNo, name, dept.getId(), dept.getName()));
            }
        }
        int total = matched.size();
        int from = Math.min((query.page() - 1) * query.pageSize(), total);
        int to = Math.min(from + query.pageSize(), total);
        return new DepartmentUserPageResult(query.page(), query.pageSize(), total, List.copyOf(matched.subList(from, to)));
    }

    @Override
    public LookupUserResult lookupActiveUserBySubject(String subject) {
        UserEntity user = support.userRepo().findBySubject(subject)
                .filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "有效用户不存在: " + subject));
        support.verifyUserIntegrity(user);
        String name = support.fieldEncryptionPort().decryptUserPii(
                user.getSubject(), "name", user.getNameCiphertext(), user.getNameNonce(), user.getPiiKeyVersion());
        String no = support.fieldEncryptionPort().decryptUserPii(
                user.getSubject(), "no", user.getNoCiphertext(), user.getNoNonce(), user.getPiiKeyVersion());
        return new LookupUserResult(user.getSubject(), no == null ? user.getUsername() : no, name);
    }

    private FullPowerUserAccount toFullPowerAccountWithoutCollaborators(UserEntity user) {
        support.verifyUserIntegrity(user);
        Set<Long> directRoles = support.loadVerifiedUserRoles(user.getId()).stream()
                .map(UserRoleEntity::getRoleId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return new FullPowerUserAccount(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                user.getPasswordHash(),
                user.getStatus(),
                user.getTokenVersion(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                directRoles,
                null);
    }

    private static final class UnsupportedPasswordPort implements com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort {
        @Override public String hashNewPassword(String rawPassword) { throw new UnsupportedOperationException(); }
        @Override public boolean matchesLoginPassword(String rawPassword, String bcryptHash) { throw new UnsupportedOperationException(); }
    }

    private static final class UnsupportedJwtPort implements com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort {
        @Override public com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken issueToken(String s, long sid, String aud, long tv) { throw new UnsupportedOperationException(); }
        @Override public com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims parseAndVerify(String rawJwt) { throw new UnsupportedOperationException(); }
        @Override public Map<String, Object> publicJwks() { throw new UnsupportedOperationException(); }
    }
}
