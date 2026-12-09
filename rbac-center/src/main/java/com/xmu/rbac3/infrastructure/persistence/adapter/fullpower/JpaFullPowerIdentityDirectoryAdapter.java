package com.xmu.rbac3.infrastructure.persistence.adapter.fullpower;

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
import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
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
 * 范式三（{@code fullpower}，Servlet MVC 平面）专属的身份账号、活动会话与组织目录 JPA 持久化适配器。
 *
 * <p>设计整改说明（消除审查项 C01、#2 与 H02）：
 * <ul>
 *   <li>同时实现三个按消费者职责隔离的窄端口（{@link FullPowerAccountPersistencePort}、{@link FullPowerSessionPersistencePort}、
 *       {@link FullPowerDirectoryQueryPort}）；</li>
 *   <li>拆分为 {@link #loadUserSession} 与 {@link #loadUserSessionForUpdate} 两个明确方法，零 {@code boolean} 控制开关；</li>
 *   <li>彻底删除原 {@code UnsupportedPasswordPort} 与 {@code UnsupportedJwtPort} 占位异常假桩，由调用方 {@code FullPowerUserSession}
 *       自行将已持有的真实 {@code FullPowerSessionCollaborators} 重附加到刷新后的会话对象上。</li>
 * </ul>
 */
@Repository
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class JpaFullPowerIdentityDirectoryAdapter
        implements FullPowerAccountPersistencePort, FullPowerSessionPersistencePort, FullPowerDirectoryQueryPort {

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
     * 装配用户、部门、会话、撤销名单表 JPA 仓储及行级验签、快照加载和独立事务失败锁定组件。
     *
     * <p>职责：向 FullPower 领域对象隐藏 JPA 实体、AES 解密与三表 HMAC 细节，按窄端口交付数据。
     * <p>GRASP：保护变化（Protected Variations）与多态（Polymorphism）。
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
    public JpaFullPowerIdentityDirectoryAdapter(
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
     * 加载目标业务系统的会话认证与动态约束上下文值对象。
     *
     * @param systemCode 业务系统唯一编码
     * @return 系统鉴权与约束上下文
     */
    @Override
    public FullPowerSystemAuthContext loadSystemAuthContext(String systemCode) {
        SystemEntity system = systemRepo.findByCode(systemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在: " + systemCode));
        return new FullPowerSystemAuthContext(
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
     * 按登录用户名查询并验签还原尚未附加协作者的满血用户账号对象。
     *
     * @param username 登录用户名
     * @return 若存在则返回已验签的满血账号对象
     */
    @Override
    public Optional<FullPowerUserAccount> findUserAccountByUsername(String username) {
        return userRepo.findByUsername(username).map(this::toFullPowerAccountWithoutCollaborators);
    }

    /**
     * 加悲观行锁按用户主键加载并验签还原尚未附加协作者的满血账号对象。
     *
     * @param userId 用户主键 ID
     * @return 已验签的满血账号对象
     */
    @Override
    public FullPowerUserAccount loadUserAccountForUpdate(long userId) {
        UserEntity user = userRepo.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        return toFullPowerAccountWithoutCollaborators(user);
    }

    /**
     * 在独立新事务中记录失败登录尝试并更新行签名。
     *
     * @param userId     用户主键 ID
     * @param systemCode 目标系统编码
     * @return 若新触发账号锁定则返回 {@code true}
     */
    @Override
    public boolean recordFailedAttemptInNewTx(long userId, String systemCode) {
        return loginAttemptSupport.recordFailedAttemptAndResign(userId, systemCode);
    }

    /**
     * 记录未知用户名尝试登录安全日志。
     *
     * @param username   尝试登录的用户名
     * @param systemCode 目标系统编码
     */
    @Override
    public void recordUnknownUsernameSecurityLog(String username, String systemCode) {
        loginAttemptSupport.recordSecurityEvent(
                "LOGIN_UNKNOWN_USERNAME", "WARN", systemCode, username,
                "sys_user", username, "未知用户名尝试登录");
    }

    /**
     * 记录锁定期内拒绝登录安全日志。
     *
     * @param userId      用户主键 ID
     * @param subject     用户永久主体标识
     * @param lockedUntil 锁定截止时间
     * @param systemCode  目标系统编码
     */
    @Override
    public void recordLockedRejectionSecurityLog(long userId, String subject, Instant lockedUntil, String systemCode) {
        loginAttemptSupport.recordSecurityEvent(
                "LOGIN_REJECTED_LOCKED", "WARN", systemCode, subject,
                "sys_user", String.valueOf(userId), "锁定期内拒绝登录，解锁时间=" + lockedUntil);
    }

    /**
     * 登录成功后清零历史失败计数并记录安全日志。
     *
     * @param userId     用户主键 ID
     * @param systemCode 目标系统编码
     */
    @Override
    public void clearFailedAttemptsOnLoginSuccess(long userId, String systemCode) {
        UserEntity entity = userRepo.findById(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        loginAttemptSupport.clearFailedAttemptsOnSuccess(entity, systemCode);
    }

    /**
     * 保存新建的活动登录会话及其初始直接激活角色集合。
     *
     * @param userId              用户主键 ID
     * @param systemId            业务系统主键 ID
     * @param activeDirectRoleIds 初始直接激活角色 ID 列表
     * @param expiresAt           会话过期时间
     * @return 新建会话主键 ID
     */
    @Override
    public long persistNewActiveSession(long userId, long systemId, List<Long> activeDirectRoleIds, Instant expiresAt) {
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
     * 保存满血账号改密后的新口令哈希与递增后的 {@code tokenVersion}，重签用户行 HMAC 并撤销全部活动会话。
     *
     * @param account 已更新口令状态的满血账号对象
     * @return 被撤销的活动会话数量
     */
    @Override
    public int persistPasswordChangeAndRevokeAllSessions(FullPowerUserAccount account) {
        UserEntity entity = userRepo.findByIdForUpdate(account.id())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在"));
        hmacSupport.verifyUserIntegrity(entity);
        entity.setPasswordHash(account.passwordHash());
        entity.setTokenVersion(account.tokenVersion());
        entity.setMustChangePassword(false);
        entity.setFailedLoginCount(0);
        entity.setLockedUntil(null);
        hmacSupport.resignUserRow(entity);
        userRepo.saveAndFlush(entity);
        return sessionRepo.revokeAllActiveByUserId(entity.getId());
    }

    /**
     * 普通只读加载指定会话的满血对象（不申请数据库排他行锁）。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 尚未附加协作者的满血用户会话对象
     */
    @Override
    public FullPowerUserSession loadUserSession(long sessionId, String expectedSystemCode) {
        SessionEntity sessionEntity = sessionRepo.findById(sessionId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        return buildUnattachedFullPowerSession(sessionEntity, expectedSystemCode);
    }

    /**
     * 加悲观排他行锁（{@code FOR UPDATE}）加载指定会话的满血对象供写事务使用。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 尚未附加协作者的已锁定满血用户会话对象
     */
    @Override
    public FullPowerUserSession loadUserSessionForUpdate(long sessionId, String expectedSystemCode) {
        SessionEntity sessionEntity = sessionRepo.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        return buildUnattachedFullPowerSession(sessionEntity, expectedSystemCode);
    }

    /**
     * 原子撤销指定会话、持久化当前令牌 {@code jti} 并记录退出安全日志。
     *
     * @param sessionId  会话主键 ID
     * @param userId     用户主键 ID
     * @param systemCode 受众系统编码
     * @param subject    用户主体标识
     * @param jti        令牌唯一标识
     * @param expiresAt  令牌原始过期时间
     */
    @Override
    public void persistSessionRevocationAndJti(
            long sessionId,
            long userId,
            String systemCode,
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
                "LOGOUT_SESSION_REVOKED", "INFO", systemCode, subject,
                "sys_token_revocation", jti, "用户主动退出当前会话 sessionId=" + sessionId);
    }

    /**
     * 基于满血会话状态构建可激活角色与动态约束提示视图。
     *
     * @param session 当前满血用户会话对象
     * @return 会话激活角色与动态约束提示视图
     */
    @Override
    public SessionActiveRolesResult buildSessionActiveRolesView(FullPowerUserSession session) {
        return snapshotLoader.assembleSessionActiveRolesView(
                session.sessionId(),
                session.sessionVersion(),
                session.systemCode(),
                session.conflict(),
                session.conflictReasons(),
                session.activatableDirectRoleIds(),
                session.activeDirectRoleIds(),
                session.effectiveUiCodes(),
                session.effectiveApiOperationIds());
    }

    /**
     * 持久化会话切换后的新直接激活角色列表、推进会话版本并返回刷新状态后的满血会话对象（由调用方 {@code FullPowerUserSession} 重附加自身真实协作者）。
     *
     * @param sessionId            会话主键 ID
     * @param systemCode           受众业务系统编码
     * @param newActiveDirectRoles 切换后的直接激活角色 ID 列表
     * @return 刷新状态后的满血用户会话对象
     */
    @Override
    public FullPowerUserSession persistReplacedSessionActiveRoles(
            long sessionId,
            String systemCode,
            List<Long> newActiveDirectRoles) {
        SessionEntity entity = sessionRepo.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        entity.setExpiresAt(entity.getExpiresAt().plusMillis(1));
        entity = sessionRepo.saveAndFlush(entity);
        long sid = entity.getId();

        sessionActiveRoleRepo.deleteBySessionId(sid);
        for (Long rid : newActiveDirectRoles) {
            sessionActiveRoleRepo.save(new SessionActiveRoleEntity(sid, rid));
        }
        sessionActiveRoleRepo.flush();
        return buildUnattachedFullPowerSession(entity, systemCode);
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
     * 按永久不可变 {@code subject} 解析活动用户的学工号与姓名。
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
     * 结合会话实体行与作用域授权快照构造尚未附加协作者的 {@link FullPowerUserSession}。
     *
     * @param sessionEntity      已加载的会话实体
     * @param expectedSystemCode 令牌受众系统编码
     * @return 尚未附加协作者的满血用户会话对象
     */
    private FullPowerUserSession buildUnattachedFullPowerSession(
            SessionEntity sessionEntity,
            String expectedSystemCode) {
        CachedSessionAuthzSnapshot snapshot = snapshotLoader.loadOrComputeSessionSnapshot(
                sessionEntity.getId(), expectedSystemCode);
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

    /**
     * 对用户实体执行行级与角色关系 HMAC 验签，并构造尚未附加协作者的 {@link FullPowerUserAccount}。
     *
     * @param user 待验签转换的用户实体
     * @return 尚未附加协作者的满血用户账号对象
     */
    private FullPowerUserAccount toFullPowerAccountWithoutCollaborators(UserEntity user) {
        hmacSupport.verifyUserIntegrity(user);
        Set<Long> directRoles = hmacSupport.loadVerifiedUserRoles(user.getId()).stream()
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
}
