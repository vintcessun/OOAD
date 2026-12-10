package com.xmu.rbac3.infrastructure.persistence.adapter.fullpower;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserAccount;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.model.AccountStatus;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 范式三（{@code fullpower}，Servlet MVC 平面）专属的满血用户账号窄持久化适配器（单一端口职责，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class JpaFullPowerAccountAdapter implements FullPowerAccountPersistencePort {

    private final SystemJpaRepository systemRepo;
    private final UserJpaRepository userRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;

    /**
     * 装配满血用户账号与登录会话新建所需的最小 JPA 仓储集、HMAC 验签与独立事务失败计数记录器。
     *
     * <p>职责：聚焦 {@link FullPowerAccountPersistencePort}，不混入会话切换或组织部门目录查询。
     * <p>GRASP：高内聚（High Cohesion）与保护变化（Protected Variations）。
     *
     * @param systemRepo            业务系统表仓储
     * @param userRepo              用户表仓储
     * @param sessionRepo           会话表仓储
     * @param sessionActiveRoleRepo 会话激活角色表仓储
     * @param hmacSupport           三表 HMAC 验签与重签组件
     * @param snapshotLoader        纯数据快照加载器
     * @param loginAttemptSupport   独立事务失败计数记录器
     */
    public JpaFullPowerAccountAdapter(
            SystemJpaRepository systemRepo,
            UserJpaRepository userRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            LoginAttemptPersistenceSupport loginAttemptSupport) {
        this.systemRepo = systemRepo;
        this.userRepo = userRepo;
        this.sessionRepo = sessionRepo;
        this.sessionActiveRoleRepo = sessionActiveRoleRepo;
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
        session.setStatus(AccountStatus.ACTIVE.name());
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
     * 对用户实体执行行级与角色关系 HMAC 验签，并构造强类型状态、尚未附加协作者的 {@link FullPowerUserAccount}。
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
                AccountStatus.fromPersistence(user.getStatus()),
                user.getTokenVersion(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                directRoles,
                null);
    }
}
