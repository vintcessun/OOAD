package com.xmu.rbac3.infrastructure.persistence.adapter.ddd;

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
import com.xmu.rbac3.service.ddd.domain.DddUserAccountRepository;
import com.xmu.rbac3.service.ddd.domain.SystemSessionPolicyContext;
import com.xmu.rbac3.service.ddd.domain.UserAccountAggregate;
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
 * 范式二（{@code ddd}）专属的用户账号聚合窄持久化仓储适配器（单一端口职责，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class JpaDddAccountAdapter implements DddUserAccountRepository {

    private final SystemJpaRepository systemRepo;
    private final UserJpaRepository userRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;

    /**
     * 装配用户账号与登录会话创建所需的最小 JPA 仓储集、HMAC 验签组件与登录尝试持久化组件。
     *
     * <p>职责：聚焦 {@link UserAccountAggregate} 的加载验签、失败锁定、改密重签与新建会话落库，不混入部门目录或会话切换查询。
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
    public JpaDddAccountAdapter(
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
     * 加载目标业务系统的会话激活策略上下文值对象。
     *
     * @param systemCode 目标业务系统编码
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
     * 对用户实体执行行级与角色关系 HMAC 验签，并构造强类型状态的 {@link UserAccountAggregate}。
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
                AccountStatus.fromPersistence(user.getStatus()),
                user.getTokenVersion(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                directRoles);
    }
}
