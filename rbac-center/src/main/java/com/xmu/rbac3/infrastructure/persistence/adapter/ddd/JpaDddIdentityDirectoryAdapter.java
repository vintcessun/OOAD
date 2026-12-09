package com.xmu.rbac3.infrastructure.persistence.adapter.ddd;

import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.TokenRevocationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserAccountRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository;
import com.xmu.rbac3.service.ddd.domain.SessionIdentityProjection;
import com.xmu.rbac3.service.ddd.domain.SystemSessionPolicyContext;
import com.xmu.rbac3.service.ddd.domain.UserAccountAggregate;
import com.xmu.rbac3.service.ddd.domain.UserSessionAggregate;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

/**
 * 范式二（{@code ddd}）专属的身份账号、活动会话与外部目录 JPA 仓储适配器（同时实现三个按消费者隔离的窄领域仓储接口）。
 */
@Repository
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
public class JpaDddIdentityDirectoryAdapter
        implements DddUserAccountRepository, DddUserSessionRepository, DddExternalDirectoryRepository {

    private final SystemJpaRepository systemRepo;
    private final DepartmentJpaRepository departmentRepo;
    private final UserJpaRepository userRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;

    /**
     * 装配用户、部门、会话、撤销名单表 JPA 仓储及行级验签、快照加载和独立事务失败计数组件。
     *
     * <p>职责：将底层关系表实体、AES 解密与三表 HMAC 验签还原为纯净 DDD 聚合与只读投影，向各应用服务按窄接口暴露能力。
     * <p>GRASP：多态（Polymorphism）与保护变化（Protected Variations）。屏蔽 JPA Entity 与底层安全验签细节。
     *
     * @param systemRepo            业务系统表仓储
     * @param departmentRepo        部门表仓储
     * @param userRepo              用户表仓储
     * @param sessionRepo           会话表仓储
     * @param sessionActiveRoleRepo 会话当前激活角色表仓储
     * @param tokenRevocationRepo   令牌撤销名单表仓储
     * @param hmacSupport           三表 HMAC 验签与 PII 解密组件
     * @param snapshotLoader        作用域会话快照加载组件
     * @param loginAttemptSupport   独立事务登录失败计数记录器
     */
    public JpaDddIdentityDirectoryAdapter(
            SystemJpaRepository systemRepo,
            DepartmentJpaRepository departmentRepo,
            UserJpaRepository userRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            TokenRevocationJpaRepository tokenRevocationRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            LoginAttemptPersistenceSupport loginAttemptSupport) {
        this.systemRepo = systemRepo;
        this.departmentRepo = departmentRepo;
        this.userRepo = userRepo;
        this.sessionRepo = sessionRepo;
        this.sessionActiveRoleRepo = sessionActiveRoleRepo;
        this.tokenRevocationRepo = tokenRevocationRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
        this.loginAttemptSupport = loginAttemptSupport;
    }

    /**
     * 加载目标业务系统的会话激活策略上下文值对象。
     *
     * @param systemCode 业务系统编码
     * @return 系统会话激活策略上下文
     */
    @Override
    public SystemSessionPolicyContext loadSystemSessionPolicy(String systemCode) {
        SystemEntity system = systemRepo.findByCode(systemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在: " + systemCode));
        return new SystemSessionPolicyContext(
                system.getId(),
                system.getCode(),
                "ENABLED".equals(system.getStatus()),
                snapshotLoader.loadEnabledRoleIds(),
                snapshotLoader.loadGlobalAdjacency(),
                snapshotLoader.loadSystemUiNodes(system.getId()),
                hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId()),
                snapshotLoader.loadEnabledSwitchCategories(system.getId()),
                snapshotLoader.loadSystemConstraintSpecs(system));
    }

    /**
     * 按用户名查询用户行并完成用户行与直接角色关系 HMAC 验签，还原为 {@link UserAccountAggregate}。
     *
     * @param username 登录用户名
     * @return 若存在则返回已验签的账号聚合根
     */
    @Override
    public Optional<UserAccountAggregate> findVerifiedUserByUsername(String username) {
        return userRepo.findByUsername(username).map(this::toVerifiedAggregate);
    }

    /**
     * 加悲观锁按主键加载用户行并验签还原为 {@link UserAccountAggregate}。
     *
     * @param userId 用户主键 ID
     * @return 已验签的账号聚合根
     */
    @Override
    public UserAccountAggregate loadVerifiedUserForUpdate(long userId) {
        UserEntity user = userRepo.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        return toVerifiedAggregate(user);
    }

    /**
     * 在独立新事务中记录失败登录尝试并更新行签名。
     *
     * @param userId     用户主键 ID
     * @param systemCode 目标系统编码
     * @return 若新触发账号锁定则返回 {@code true}
     */
    @Override
    public boolean recordFailedLoginAttemptInNewTx(long userId, String systemCode) {
        return loginAttemptSupport.recordFailedAttemptAndResign(userId, systemCode);
    }

    /**
     * 记录未知用户名登录尝试安全日志。
     *
     * @param username   尝试登录的用户名
     * @param systemCode 目标系统编码
     */
    @Override
    public void recordUnknownUsernameAttempt(String username, String systemCode) {
        loginAttemptSupport.recordSecurityEvent(
                "LOGIN_UNKNOWN_USERNAME", "WARN", systemCode, username,
                "sys_user", username, "未知用户名尝试登录");
    }

    /**
     * 记录锁定期内拒绝登录安全日志。
     *
     * @param user       被拒绝的账号聚合根
     * @param systemCode 目标系统编码
     */
    @Override
    public void recordLockedLoginRejection(UserAccountAggregate user, String systemCode) {
        loginAttemptSupport.recordSecurityEvent(
                "LOGIN_REJECTED_LOCKED", "WARN", systemCode, user.subject(),
                "sys_user", String.valueOf(user.id()), "锁定期内拒绝登录，解锁时间=" + user.lockedUntil());
    }

    /**
     * 登录成功后清零历史失败计数并记录安全日志。
     *
     * @param user       登录成功的账号聚合根
     * @param systemCode 目标系统编码
     */
    @Override
    public void clearFailedAttemptsAndLogSuccess(UserAccountAggregate user, String systemCode) {
        UserEntity entity = userRepo.findById(user.id())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        loginAttemptSupport.clearFailedAttemptsOnSuccess(entity, systemCode);
    }

    /**
     * 保存新建的活动登录会话及其初始直接激活角色记录。
     *
     * @param userId              用户主键 ID
     * @param systemId            业务系统主键 ID
     * @param activeDirectRoleIds 初始直接激活角色 ID 列表
     * @param expiresAt           会话过期时间
     * @return 新建会话主键 ID
     */
    @Override
    public long createActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt) {
        SessionEntity session = new SessionEntity();
        session.setUserId(userId);
        session.setSystemId(systemId);
        session.setStatus("ACTIVE");
        session.setCreatedAt(Instant.now());
        session.setExpiresAt(expiresAt);
        session = sessionRepo.saveAndFlush(session);
        for (Long rid : activeDirectRoleIds) {
            sessionActiveRoleRepo.save(new SessionActiveRoleEntity(session.getId(), rid));
        }
        sessionActiveRoleRepo.flush();
        return session.getId();
    }

    /**
     * 撤销指定单会话、持久化当前令牌 {@code jti} 并记录退出安全日志。
     *
     * @param sessionId          会话主键 ID
     * @param userId             用户主键 ID
     * @param audienceSystemCode 受众系统编码
     * @param subject            用户主体标识
     * @param jti                令牌唯一标识
     * @param expiresAt          令牌原始过期时间
     */
    @Override
    public void revokeSessionAndPersistJti(
            long sessionId,
            long userId,
            String audienceSystemCode,
            String subject,
            String jti,
            Instant expiresAt) {
        sessionRepo.findByIdForUpdate(sessionId).ifPresent(session -> {
            session.setStatus("REVOKED");
            sessionRepo.saveAndFlush(session);
        });
        if (!tokenRevocationRepo.existsByJti(jti)) {
            TokenRevocationEntity rev = new TokenRevocationEntity();
            rev.setJti(jti);
            rev.setSubject(subject);
            rev.setCreatedAt(Instant.now());
            rev.setExpiresAt(expiresAt);
            tokenRevocationRepo.saveAndFlush(rev);
        }
        loginAttemptSupport.recordSecurityEvent(
                "LOGOUT_SESSION_REVOKED", "INFO", audienceSystemCode, subject,
                "sys_token_revocation", jti, "用户主动退出当前会话 sessionId=" + sessionId);
    }

    /**
     * 保存账号改密后的新口令哈希与递增后的 {@code tokenVersion}，重签用户行 HMAC 并撤销全部存量活动会话。
     *
     * @param user 已完成改密演进的账号聚合根
     * @return 被撤销的活动会话数量
     */
    @Override
    public int saveUpdatedPasswordAndRevokeAllSessions(UserAccountAggregate user) {
        UserEntity entity = userRepo.findByIdForUpdate(user.id())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        hmacSupport.verifyUserIntegrity(entity);
        entity.setPasswordHash(user.passwordHash());
        entity.setTokenVersion(user.tokenVersion());
        entity.setMustChangePassword(false);
        entity.setFailedLoginCount(0);
        entity.setLockedUntil(null);
        hmacSupport.resignUserRow(entity);
        userRepo.saveAndFlush(entity);
        return sessionRepo.revokeAllActiveByUserId(entity.getId());
    }

    /**
     * 读取或计算当前会话快照并映射为 {@link SessionIdentityProjection}。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 会话身份与有效权限投影
     */
    @Override
    public SessionIdentityProjection loadSessionIdentityProjection(long sessionId, String expectedSystemCode) {
        CachedSessionAuthzSnapshot s = snapshotLoader.loadOrComputeSessionSnapshot(sessionId, expectedSystemCode);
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

    /**
     * 读取当前会话可激活角色、已激活角色与动态约束状态视图。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 会话激活角色与动态约束状态结果
     */
    @Override
    public SessionActiveRolesResult loadSessionActiveRolesView(long sessionId, String expectedSystemCode) {
        CachedSessionAuthzSnapshot snapshot = snapshotLoader.loadOrComputeSessionSnapshot(sessionId, expectedSystemCode);
        return toSessionActiveRolesResult(snapshot);
    }

    /**
     * 加悲观行锁按会话主键加载会话聚合根 {@link UserSessionAggregate}。
     *
     * @param sessionId 会话主键 ID
     * @return 用户会话聚合根
     */
    @Override
    public UserSessionAggregate loadSessionForUpdate(long sessionId) {
        SessionEntity session = sessionRepo.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        SystemEntity system = systemRepo.findById(session.getSystemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        List<Long> currentActive = sessionActiveRoleRepo.findByIdSessionId(sessionId).stream()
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

    /**
     * 加载并逐行校验 HMAC 签名后返回指定用户的直接角色 ID 集合。
     *
     * @param userId 用户主键 ID
     * @return 经验签的用户直接指派角色 ID 集合
     */
    @Override
    public Set<Long> loadVerifiedUserDirectRoleIds(long userId) {
        return hmacSupport.loadVerifiedUserRoles(userId).stream()
                .map(UserRoleEntity::getRoleId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 持久化会话聚合切换后的直接激活角色集合、推进会话版本并返回刷新后的激活角色视图。
     *
     * @param aggregate 已完成激活角色切换校验的会话聚合根
     * @return 更新后的会话激活角色与有效权限结果
     */
    @Override
    public SessionActiveRolesResult saveSessionActiveRoles(UserSessionAggregate aggregate) {
        SessionEntity entity = sessionRepo.findByIdForUpdate(aggregate.sessionId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        entity.setExpiresAt(entity.getExpiresAt().plusMillis(1));
        entity = sessionRepo.saveAndFlush(entity);
        long sid = entity.getId();

        sessionActiveRoleRepo.deleteBySessionId(sid);
        for (Long rid : aggregate.activeDirectRoleIds()) {
            sessionActiveRoleRepo.save(new SessionActiveRoleEntity(sid, rid));
        }
        sessionActiveRoleRepo.flush();
        CachedSessionAuthzSnapshot refreshed = snapshotLoader.loadOrComputeSessionSnapshot(sid, aggregate.systemCode());
        return toSessionActiveRolesResult(refreshed);
    }

    /**
     * 分页查询启用态组织部门列表。
     *
     * @param query 部门目录分页与过滤参数
     * @return 启用部门分页结果
     */
    @Override
    public DepartmentPageResult queryEnabledDepartments(DepartmentDirectoryQuery query) {
        PageRequest pageable = PageRequest.of(query.page() - 1, query.pageSize());
        String kw = query.keyword() == null ? "" : query.keyword().trim();
        Page<DepartmentEntity> pageData;
        if (!kw.isEmpty()) {
            pageData = departmentRepo.searchEnabledByKeyword(kw, pageable);
        } else if (query.parentId() == null) {
            pageData = departmentRepo.findEnabledRoots(pageable);
        } else {
            pageData = departmentRepo.findEnabledByParentId(query.parentId(), pageable);
        }
        List<DepartmentEntity> content = pageData.getContent();
        Set<Long> parentsWithChildren = content.isEmpty()
                ? Set.of()
                : new HashSet<>(departmentRepo.findParentIdsHavingEnabledChildren(
                        content.stream().map(DepartmentEntity::getId).toList()));
        List<DepartmentItemResult> items = content.stream()
                .map(d -> new DepartmentItemResult(
                        d.getId(), d.getCode(), d.getName(), d.getParentId(), parentsWithChildren.contains(d.getId())))
                .toList();
        return new DepartmentPageResult(query.page(), query.pageSize(), pageData.getTotalElements(), items);
    }

    /**
     * 分页查询指定启用部门下的活动用户（逐行 HMAC 验签 + AES-256-GCM 解密）。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 部门活动用户分页结果
     */
    @Override
    public DepartmentUserPageResult queryEnabledDepartmentUsers(DepartmentUserQuery query) {
        DepartmentEntity dept = departmentRepo.findById(query.departmentId())
                .filter(d -> "ENABLED".equals(d.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "启用部门不存在: " + query.departmentId()));
        String kw = query.keyword() == null ? "" : query.keyword().trim().toLowerCase(Locale.ROOT);
        List<DepartmentUserItemResult> matched = new ArrayList<>();
        for (UserEntity u : userRepo.findByDepartmentIdAndStatusOrderByIdAsc(dept.getId(), "ACTIVE")) {
            hmacSupport.verifyUserIntegrity(u);
            String name = hmacSupport.decryptUserName(u);
            String safeNo = hmacSupport.decryptUserNumberOrUsername(u);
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

    /**
     * 按永久不可变 {@code subject} 查询活动用户的学工号与姓名（行级 HMAC 验签 + AES-256-GCM 解密）。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名解析结果
     */
    @Override
    public LookupUserResult lookupActiveUserBySubject(String subject) {
        UserEntity user = userRepo.findBySubject(subject)
                .filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "有效用户不存在: " + subject));
        hmacSupport.verifyUserIntegrity(user);
        return new LookupUserResult(
                user.getSubject(),
                hmacSupport.decryptUserNumberOrUsername(user),
                hmacSupport.decryptUserName(user));
    }

    /**
     * 对用户实体执行行级与角色关系 HMAC 验签，并构造 {@link UserAccountAggregate}。
     *
     * @param user 待验签转换的用户实体
     * @return 已验签的用户账号聚合根
     */
    private UserAccountAggregate toVerifiedAggregate(UserEntity user) {
        hmacSupport.verifyUserIntegrity(user);
        Set<Long> directRoles = hmacSupport.loadVerifiedUserRoles(user.getId()).stream()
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

    /**
     * 将缓存会话授权快照转换为 {@link SessionActiveRolesResult}。
     *
     * @param snapshot 会话授权快照
     * @return 会话激活角色与动态约束状态视图
     */
    private SessionActiveRolesResult toSessionActiveRolesResult(CachedSessionAuthzSnapshot snapshot) {
        return snapshotLoader.assembleSessionActiveRolesView(
                snapshot.sessionId(),
                snapshot.sessionVersion(),
                snapshot.systemCode(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                snapshot.activatableDirectRoleIds(),
                snapshot.activeDirectRoleIds(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds());
    }
}
