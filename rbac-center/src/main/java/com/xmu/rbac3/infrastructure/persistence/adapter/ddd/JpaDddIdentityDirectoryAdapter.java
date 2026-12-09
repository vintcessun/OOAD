package com.xmu.rbac3.infrastructure.persistence.adapter.ddd;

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
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.DddIdentityDirectoryRepository;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.SessionIdentityProjection;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.SystemSessionPolicyContext;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.UserAccountAggregate;
import com.xmu.rbac3.service.ddd.domain.DddIdentitySessionDomain.UserSessionAggregate;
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
 * 范式二（{@code ddd}）专属的身份、会话与外部目录 JPA 仓储适配器。
 */
@Repository
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
public class JpaDddIdentityDirectoryAdapter implements DddIdentityDirectoryRepository {

    private final SharedRbacPersistenceSupport support;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;

    /**
     * 责任：装配共享 JPA/密码学底座与独立事务登录尝试持久化组件。
     *
     * <p>GRASP：多态与保护变化（Polymorphism &amp; Protected Variations）。将 JPA 实体、AES 解密与三表 HMAC 验签转换为纯净 DDD 聚合。
     */
    public JpaDddIdentityDirectoryAdapter(
            SharedRbacPersistenceSupport support,
            LoginAttemptPersistenceSupport loginAttemptSupport) {
        this.support = support;
        this.loginAttemptSupport = loginAttemptSupport;
    }

    @Override
    public SystemSessionPolicyContext loadSystemSessionPolicy(String systemCode) {
        SystemEntity system = support.systemRepo().findByCode(systemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在: " + systemCode));
        Set<Long> enabledRoleIds = support.roleRepo().findAllByOrderByIdAsc().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        return new SystemSessionPolicyContext(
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
    public Optional<UserAccountAggregate> findVerifiedUserByUsername(String username) {
        return support.userRepo().findByUsername(username).map(this::toVerifiedAggregate);
    }

    @Override
    public UserAccountAggregate loadVerifiedUserForUpdate(long userId) {
        UserEntity user = support.userRepo().findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        return toVerifiedAggregate(user);
    }

    @Override
    public boolean recordFailedLoginAttemptInNewTx(long userId, String systemCode) {
        return loginAttemptSupport.recordFailedAttemptAndResign(userId, systemCode);
    }

    @Override
    public void recordUnknownUsernameAttempt(String username, String systemCode) {
        loginAttemptSupport.recordSecurityEvent(
                "LOGIN_UNKNOWN_USERNAME", "WARN", systemCode, username,
                "sys_user", username, "未知用户名尝试登录");
    }

    @Override
    public void recordLockedLoginRejection(UserAccountAggregate user, String systemCode) {
        loginAttemptSupport.recordSecurityEvent(
                "LOGIN_REJECTED_LOCKED", "WARN", systemCode, user.subject(),
                "sys_user", String.valueOf(user.id()), "锁定期内拒绝登录，解锁时间=" + user.lockedUntil());
    }

    @Override
    public void clearFailedAttemptsAndLogSuccess(UserAccountAggregate user, String systemCode) {
        UserEntity entity = support.userRepo().findById(user.id())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        loginAttemptSupport.clearFailedAttemptsOnSuccess(entity, systemCode);
    }

    @Override
    public long createActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt) {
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
    public void revokeSessionAndPersistJti(
            long sessionId,
            long userId,
            String audienceSystemCode,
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
                "LOGOUT_SESSION_REVOKED", "INFO", audienceSystemCode, subject,
                "sys_token_revocation", jti, "用户主动退出当前会话 sessionId=" + sessionId);
    }

    @Override
    public int saveUpdatedPasswordAndRevokeAllSessions(UserAccountAggregate user) {
        UserEntity entity = support.userRepo().findByIdForUpdate(user.id())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        support.verifyUserIntegrity(entity);
        entity.setPasswordHash(user.passwordHash());
        entity.setTokenVersion(user.tokenVersion());
        entity.setMustChangePassword(false);
        entity.setFailedLoginCount(0);
        entity.setLockedUntil(null);
        support.resignUserRow(entity);
        support.userRepo().saveAndFlush(entity);
        return support.sessionRepo().revokeAllActiveByUserId(entity.getId());
    }

    @Override
    public SessionIdentityProjection loadSessionIdentityProjection(long sessionId, String expectedSystemCode) {
        CachedSessionAuthzSnapshot s = support.loadOrComputeSessionSnapshot(sessionId, expectedSystemCode);
        return new SessionIdentityProjection(
                s.userId(),
                s.subject(),
                s.sessionId(),
                s.systemCode(),
                s.sessionVersion(),
                s.conflict(),
                s.effectiveRoleCodes(),
                s.effectiveUiCodes(),
                s.effectiveApiOperationIds());
    }

    @Override
    public SessionActiveRolesResult loadSessionActiveRolesView(long sessionId, String expectedSystemCode) {
        CachedSessionAuthzSnapshot snapshot = support.loadOrComputeSessionSnapshot(sessionId, expectedSystemCode);
        return buildSessionActiveRolesResult(snapshot);
    }

    @Override
    public UserSessionAggregate loadSessionForUpdate(long sessionId) {
        SessionEntity session = support.sessionRepo().findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        SystemEntity system = support.systemRepo().findById(session.getSystemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        List<Long> currentActive = support.sessionActiveRoleRepo().findByIdSessionId(sessionId).stream()
                .map(a -> a.getId().getRoleId())
                .sorted()
                .toList();
        return new UserSessionAggregate(
                session.getId(),
                session.getUserId(),
                session.getSystemId(),
                system.getCode(),
                session.getStatus(),
                session.getExpiresAt(),
                session.getVersion(),
                currentActive);
    }

    @Override
    public Set<Long> loadVerifiedUserDirectRoleIds(long userId) {
        return support.loadVerifiedUserRoles(userId).stream()
                .map(UserRoleEntity::getRoleId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @Override
    public SessionActiveRolesResult saveSessionActiveRoles(UserSessionAggregate aggregate) {
        SessionEntity entity = support.sessionRepo().findByIdForUpdate(aggregate.sessionId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        entity.setExpiresAt(entity.getExpiresAt().plusMillis(1));
        entity = support.sessionRepo().saveAndFlush(entity);
        long sid = entity.getId();

        support.sessionActiveRoleRepo().deleteBySessionId(sid);
        for (Long rid : aggregate.activeDirectRoleIds()) {
            support.sessionActiveRoleRepo().save(new SessionActiveRoleEntity(sid, rid));
        }
        support.sessionActiveRoleRepo().flush();
        CachedSessionAuthzSnapshot refreshed = support.loadOrComputeSessionSnapshot(sid, aggregate.systemCode());
        return buildSessionActiveRolesResult(refreshed);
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

    private UserAccountAggregate toVerifiedAggregate(UserEntity user) {
        support.verifyUserIntegrity(user);
        Set<Long> directRoles = support.loadVerifiedUserRoles(user.getId()).stream()
                .map(UserRoleEntity::getRoleId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return new UserAccountAggregate(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                user.getPasswordHash(),
                user.getStatus(),
                user.getTokenVersion(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                directRoles);
    }

    private SessionActiveRolesResult buildSessionActiveRolesResult(CachedSessionAuthzSnapshot snapshot) {
        Map<Long, RoleEntity> rolesById = support.roleRepo().findAllByOrderByIdAsc().stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> r, (a, b) -> a, LinkedHashMap::new));
        List<ActivatableRoleItem> activatable = snapshot.activatableDirectRoleIds().stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(r -> new ActivatableRoleItem(r.getId(), r.getCode(), r.getName()))
                .toList();
        SystemEntity system = support.systemRepo().findByCode(snapshot.systemCode())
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
        Set<String> merged = new LinkedHashSet<>(snapshot.effectiveUiCodes());
        merged.addAll(snapshot.effectiveApiOperationIds());
        return new SessionActiveRolesResult(
                snapshot.sessionId(),
                snapshot.sessionVersion(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                activatable,
                snapshot.activeDirectRoleIds(),
                List.copyOf(dynamicHints),
                List.copyOf(merged));
    }
}
