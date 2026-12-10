package com.xmu.rbac3.infrastructure.persistence.adapter.fullpower;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.TokenRevocationEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.model.SessionStatus;
import java.time.Instant;
import java.util.List;

/**
 * 范式三（{@code fullpower}，Servlet MVC 平面）专属的满血用户会话窄持久化适配器（单一端口职责，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class JpaFullPowerSessionAdapter implements FullPowerSessionPersistencePort {

    private final SystemJpaRepository systemRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final SessionAuthzSnapshotPort sessionSnapshotPort;
    private final LoginAttemptPersistenceSupport loginAttemptSupport;

    /**
     * 装配满血用户会话所需的会话表、激活角色表、撤销名单表仓储及快照解析端口。
     *
     * <p>职责：聚焦 {@link FullPowerSessionPersistencePort}，不混入账号口令修改或组织目录查询。
     * <p>GRASP：高内聚（High Cohesion）与保护变化（Protected Variations）。
     *
     * @param systemRepo            业务系统表仓储
     * @param sessionRepo           会话表仓储
     * @param sessionActiveRoleRepo 会话激活角色表仓储
     * @param tokenRevocationRepo   令牌撤销表仓储
     * @param hmacSupport           关系行 HMAC 验签组件
     * @param snapshotLoader        纯数据快照组装加载器
     * @param sessionSnapshotPort   会话一致性授权快照解析端口
     * @param loginAttemptSupport   安全日志持久化组件
     */
    public JpaFullPowerSessionAdapter(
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
     * 加载目标业务系统的会话认证与动态约束上下文。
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
                "LOGOUT_SESSION_REVOKED", "INFO", systemCode, subject,
                "sys_token_revocation", jti, "用户主动退出当前会话 sessionId=" + sessionId);
    }

    /**
     * 基于满血会话状态构建可激活角色与动态约束提示领域快照。
     *
     * @param session 当前满血用户会话对象
     * @return 会话激活角色与动态约束提示领域快照
     */
    @Override
    public FullPowerSessionActiveRolesSnapshot buildSessionActiveRolesSnapshot(FullPowerUserSession session) {
        SessionActiveRolesResult view = snapshotLoader.assembleSessionActiveRolesView(
                session.sessionId(),
                session.sessionVersion(),
                session.systemCode(),
                session.conflict(),
                session.conflictReasons(),
                session.activatableDirectRoleIds(),
                session.activeDirectRoleIds(),
                session.effectiveUiCodes(),
                session.effectiveApiOperationIds());
        List<FullPowerActivatableRole> roles = view.activatableRoles().stream()
                .map(r -> new FullPowerActivatableRole(r.id(), r.code(), r.name()))
                .toList();
        List<FullPowerDynamicConstraintHint> hints = view.dynamicConstraints().stream()
                .map(h -> new FullPowerDynamicConstraintHint(
                        h.code(), h.name(), h.scope(), h.minCount(), h.maxCount(), h.roleIds()))
                .toList();
        return new FullPowerSessionActiveRolesSnapshot(
                view.sessionId(),
                view.version(),
                view.conflict(),
                view.conflictReasons(),
                roles,
                view.activeRoleIds(),
                hints,
                view.effectivePermissions());
    }

    /**
     * 持久化会话切换后的新直接激活角色列表、推进会话版本并返回刷新状态后的满血会话对象。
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
     * 结合会话实体行与作用域授权快照构造强类型状态、尚未附加协作者的 {@link FullPowerUserSession}。
     */
    private FullPowerUserSession buildUnattachedFullPowerSession(
            SessionEntity sessionEntity,
            String expectedSystemCode) {
        CachedSessionAuthzSnapshot snapshot = sessionSnapshotPort.loadOrComputeSessionSnapshot(
                sessionEntity.getId(), expectedSystemCode);
        return new FullPowerUserSession(
                snapshot.sessionId(),
                snapshot.userId(),
                snapshot.subject(),
                snapshot.systemCode(),
                SessionStatus.fromPersistence(sessionEntity.getStatus()),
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
}
