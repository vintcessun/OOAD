package com.xmu.rbac3.infrastructure.persistence.adapter.ddd;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.TokenRevocationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository;
import com.xmu.rbac3.service.ddd.domain.SessionIdentityProjection;
import com.xmu.rbac3.service.ddd.domain.SystemSessionPolicyContext;
import com.xmu.rbac3.service.ddd.domain.UserSessionAggregate;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.model.SessionStatus;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 范式二（{@code ddd}）专属的用户会话聚合窄持久化仓储适配器（单一端口职责，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class JpaDddSessionAdapter implements DddUserSessionRepository {

    private final SystemJpaRepository systemRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final SessionAuthzSnapshotPort sessionSnapshotPort;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;

    /**
     * 装配会话表、激活角色表、撤销名单表仓储及快照解析端口。
     *
     * <p>职责：专职服务 {@link DddUserSessionRepository} 会话加载、退出撤销与激活角色更新，不混入账号口令修改或组织目录查询。
     * <p>GRASP：高内聚（High Cohesion）与保护变化（Protected Variations）。
     *
     * @param systemRepo            业务系统表仓储
     * @param sessionRepo           会话表仓储
     * @param sessionActiveRoleRepo 会话激活角色表仓储
     * @param tokenRevocationRepo   令牌撤销表仓储
     * @param hmacSupport           关系行 HMAC 验签组件
     * @param snapshotLoader        纯数据快照组装加载器
     * @param sessionSnapshotPort   会话一致性授权快照解析端口
     * @param loginAttemptSupport   安全审计日志辅助组件
     */
    public JpaDddSessionAdapter(
            SystemJpaRepository systemRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            TokenRevocationJpaRepository tokenRevocationRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            SessionAuthzSnapshotPort sessionSnapshotPort,
            LoginAttemptPersistenceSupport loginAttemptSupport) {
        this.systemRepo = systemRepo;
        this.sessionRepo = sessionRepo;
        this.sessionActiveRoleRepo = sessionActiveRoleRepo;
        this.tokenRevocationRepo = tokenRevocationRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
        this.sessionSnapshotPort = sessionSnapshotPort;
        this.loginAttemptSupport = loginAttemptSupport;
    }

    /**
     * 加载目标业务系统的会话激活策略上下文。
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
            session.setStatus(SessionStatus.REVOKED.name());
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
     * 读取或推导当前会话快照并映射为 {@link SessionIdentityProjection}。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 会话身份与有效权限投影
     */
    @Override
    public SessionIdentityProjection loadSessionIdentityProjection(long sessionId, String expectedSystemCode) {
        CachedSessionAuthzSnapshot s = sessionSnapshotPort.loadOrComputeSessionSnapshot(sessionId, expectedSystemCode);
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
     * 读取当前会话可激活角色、已激活角色与动态约束状态领域快照。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 会话激活角色领域快照
     */
    @Override
    public DomainSessionActiveRolesSnapshot loadSessionActiveRolesSnapshot(long sessionId, String expectedSystemCode) {
        CachedSessionAuthzSnapshot snapshot = sessionSnapshotPort.loadOrComputeSessionSnapshot(sessionId, expectedSystemCode);
        return toDomainSessionActiveRolesSnapshot(snapshot);
    }

    /**
     * 加悲观行锁按会话主键加载强类型状态的会话聚合根 {@link UserSessionAggregate}。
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
                SessionStatus.fromPersistence(session.getStatus()),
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
     * 持久化会话聚合切换后的直接激活角色集合、推进会话版本并返回刷新后的激活角色领域快照。
     *
     * @param aggregate 已完成激活角色切换校验的会话聚合根
     * @return 更新后的会话激活角色领域快照
     */
    @Override
    public DomainSessionActiveRolesSnapshot saveSessionActiveRoles(UserSessionAggregate aggregate) {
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
        CachedSessionAuthzSnapshot refreshed = sessionSnapshotPort.loadOrComputeSessionSnapshot(sid, aggregate.systemCode());
        return toDomainSessionActiveRolesSnapshot(refreshed);
    }

    /**
     * 将缓存会话授权快照转换为 DDD 领域激活角色快照。
     *
     * @param snapshot 会话授权快照
     * @return DDD 领域激活角色快照
     */
    private DomainSessionActiveRolesSnapshot toDomainSessionActiveRolesSnapshot(CachedSessionAuthzSnapshot snapshot) {
        SessionActiveRolesResult view = snapshotLoader.assembleSessionActiveRolesView(
                snapshot.sessionId(),
                snapshot.sessionVersion(),
                snapshot.systemCode(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                snapshot.activatableDirectRoleIds(),
                snapshot.activeDirectRoleIds(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds());
        List<DomainActivatableRole> roles = view.activatableRoles().stream()
                .map(r -> new DomainActivatableRole(r.id(), r.code(), r.name()))
                .toList();
        List<DomainDynamicConstraintHint> hints = view.dynamicConstraints().stream()
                .map(h -> new DomainDynamicConstraintHint(
                        h.code(), h.name(), h.scope(), h.minCount(), h.maxCount(), h.roleIds()))
                .toList();
        return new DomainSessionActiveRolesSnapshot(
                view.sessionId(),
                view.version(),
                view.conflict(),
                view.conflictReasons(),
                roles,
                view.activeRoleIds(),
                hints,
                view.effectivePermissions());
    }
}
