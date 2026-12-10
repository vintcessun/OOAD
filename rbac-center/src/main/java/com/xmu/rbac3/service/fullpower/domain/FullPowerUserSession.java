package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort.FullPowerSessionActiveRolesSnapshot;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.shared.model.SessionStatus;
import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 满血领域对象：用户会话（{@code FullPowerUserSession}，零 {@code *UseCase} 应用层 DTO 依赖）。
 *
 * <p>同时支撑 Servlet MVC 读写行为与 WebFlux 高频只读判定：
 * <ul>
 *   <li>纯快照读领域行为（{@link #mergedEffectivePermissions()}、{@link #isApiOperationAllowed}、{@link #isUiPermissionAllowed}）
 *       直接利用对象自身已验签状态完成判定（信息专家），不强迫只读平面注入任何阻塞写端口；</li>
 *   <li>需要持久化协同的行为（{@link #describeActiveRoles()}、{@link #logout}、{@link #switchActiveRoles}）通过窄协作者
 *       {@link FullPowerSessionCollaborators} 执行，反序列化后经 {@link #reattachCollaborators} 恢复。</li>
 * </ul>
 */
public final class FullPowerUserSession implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final long sessionId;
    private final long userId;
    private final String subject;
    private final String systemCode;
    private final SessionStatus status;
    private final Instant expiresAt;
    private final long sessionVersion;
    private final boolean conflict;
    private final List<String> conflictReasons;
    private final List<Long> activatableDirectRoleIds;
    private List<Long> activeDirectRoleIds;
    private final List<String> effectiveRoleCodes;
    private final List<String> effectiveUiCodes;
    private final List<String> effectiveApiOperationIds;

    private transient FullPowerSessionCollaborators collaborators;

    /**
     * 构造满血用户会话对象。
     *
     * @param sessionId                会话主键 ID
     * @param userId                   所属用户主键 ID
     * @param subject                  永久不可变主体标识
     * @param systemCode               受众业务系统编码
     * @param status                   强类型会话状态枚举
     * @param expiresAt                会话过期时间
     * @param sessionVersion           会话当前乐观锁版本号
     * @param conflict                 是否处于动态会话约束冲突态
     * @param conflictReasons          动态约束冲突原因列表
     * @param activatableDirectRoleIds 可激活直接角色 ID 列表
     * @param activeDirectRoleIds      当前已激活直接角色 ID 列表
     * @param effectiveRoleCodes       当前有效角色编码列表
     * @param effectiveUiCodes         当前有效 UI 短码列表
     * @param effectiveApiOperationIds 当前有效推导 API 操作列表
     * @param collaborators            可选的会话窄协作者
     */
    public FullPowerUserSession(
            long sessionId,
            long userId,
            String subject,
            String systemCode,
            SessionStatus status,
            Instant expiresAt,
            long sessionVersion,
            boolean conflict,
            List<String> conflictReasons,
            List<Long> activatableDirectRoleIds,
            List<Long> activeDirectRoleIds,
            List<String> effectiveRoleCodes,
            List<String> effectiveUiCodes,
            List<String> effectiveApiOperationIds,
            FullPowerSessionCollaborators collaborators) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.subject = subject;
        this.systemCode = systemCode;
        this.status = Objects.requireNonNull(status, "status must not be null");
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
     * 从缓存或序列化字节流恢复满血会话对象后重新挂载会话专属窄协作者。
     *
     * @param collaborators 非空的会话窄协作者集合
     * @return 绑定协作者后的当前实例
     */
    public FullPowerUserSession reattachCollaborators(FullPowerSessionCollaborators collaborators) {
        this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
        return this;
    }

    /**
     * 判断当前满血会话对象是否已挂载会话协作者。
     *
     * @return 已附加协作者返回 {@code true}
     */
    public boolean hasCollaboratorsAttached() {
        return collaborators != null;
    }

    /**
     * 由满血会话对象直接合并当前受众系统有效 UI 短码与映射推导 API {@code operationId} 并集（零 I/O）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 去重保序的合并权限短码列表
     */
    public List<String> mergedEffectivePermissions() {
        Set<String> merged = new LinkedHashSet<>(effectiveUiCodes);
        merged.addAll(effectiveApiOperationIds);
        return List.copyOf(merged);
    }

    /**
     * 判定当前会话能否调用指定后端 API {@code operationId}（零 I/O，动态冲突时按 Fail-closed 一律返回 {@code false}）。
     *
     * @param operationId 待校验的后端 API 操作唯一标识
     * @return 获准调用返回 {@code true}
     */
    public boolean isApiOperationAllowed(String operationId) {
        if (operationId == null || operationId.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "operationId 不能为空");
        }
        return !conflict && effectiveApiOperationIds.contains(operationId);
    }

    /**
     * 判定当前会话在受众业务系统是否拥有指定 UI 菜单或按钮权限短码（零 I/O）。
     *
     * @param permissionCode 待核验的 UI 权限短码
     * @return 拥有有效权限返回 {@code true}
     */
    public boolean isUiPermissionAllowed(String permissionCode) {
        if (permissionCode == null || permissionCode.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "permission 不能为空");
        }
        return !conflict && effectiveUiCodes.contains(permissionCode);
    }

    /**
     * 通过会话持久化协作者补齐角色中文名称与动态约束提示，产出领域激活角色状态快照。
     *
     * @return 当前会话激活角色领域快照
     */
    public FullPowerSessionActiveRolesSnapshot describeActiveRoles() {
        return requireCollaborators().persistencePort().buildSessionActiveRolesSnapshot(this);
    }

    /**
     * 由满血会话对象自身解析退出令牌并委托会话端口撤销当前会话及持久化 {@code jti}。
     *
     * @param rawBearerToken 请求头携带的原始 Bearer 令牌
     */
    public void logout(String rawBearerToken) {
        FullPowerSessionCollaborators deps = requireCollaborators();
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
     * 由满血会话对象自身完成活跃态核验、乐观锁 {@code expectedVersion} 核对、直接指派子集与动态约束校验及落库刷新。
     *
     * @param expectedVersion             客户端提交的预期会话版本号
     * @param requestedRoleIds            请求切换的目标直接激活角色列表
     * @param verifiedDirectAssignedRoles 用户经验签的直接指派角色集合
     * @param now                         当前时间戳
     * @return 更新后的最新会话激活角色领域快照
     */
    public FullPowerSessionActiveRolesSnapshot switchActiveRoles(
            long expectedVersion,
            List<Long> requestedRoleIds,
            Set<Long> verifiedDirectAssignedRoles,
            Instant now) {
        FullPowerSessionCollaborators deps = requireCollaborators();
        if (!status.isActive() || (expiresAt != null && !expiresAt.isAfter(now))) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期");
        }
        if (this.sessionVersion != expectedVersion) {
            throw new BusinessException(
                    BusinessErrorCode.VERSION_CONFLICT,
                    "会话并发版本冲突，预期 version=" + expectedVersion + "，实际=" + this.sessionVersion);
        }
        FullPowerSystemAuthContext sysCtx = deps.persistencePort().loadSystemAuthContext(systemCode);
        Set<Long> requestedSet = new LinkedHashSet<>(requestedRoleIds);
        sysCtx.validateReplacementActiveRoles(
                verifiedDirectAssignedRoles, requestedSet, deps.constraintRuleEngine());

        this.activeDirectRoleIds = List.copyOf(requestedSet);
        FullPowerUserSession refreshed = deps.persistencePort()
                .persistReplacedSessionActiveRoles(sessionId, systemCode, this.activeDirectRoleIds)
                .reattachCollaborators(deps);
        return refreshed.describeActiveRoles();
    }

    /**
     * 获取已附加的会话协作者，若反序列化后尚未调用 {@link #reattachCollaborators} 则立即快速失败。
     */
    private FullPowerSessionCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException(
                    "FullPowerUserSession collaborators not attached; call reattachCollaborators() after deserialization/cache restore");
        }
        return collaborators;
    }

    /** 读取会话主键 ID（只读访问器）。 */
    public long sessionId() {
        return sessionId;
    }

    /** 读取所属用户主键 ID（只读访问器）。 */
    public long userId() {
        return userId;
    }

    /** 读取永久不可变主体标识（只读访问器）。 */
    public String subject() {
        return subject;
    }

    /** 读取绑定业务系统编码（只读访问器）。 */
    public String systemCode() {
        return systemCode;
    }

    /** 读取强类型会话状态枚举（只读访问器）。 */
    public SessionStatus status() {
        return status;
    }

    /** 读取会话当前乐观锁版本号（只读访问器）。 */
    public long sessionVersion() {
        return sessionVersion;
    }

    /** 判断会话是否处于动态约束冲突态（只读访问器）。 */
    public boolean conflict() {
        return conflict;
    }

    /** 读取动态约束冲突原因列表（只读访问器）。 */
    public List<String> conflictReasons() {
        return conflictReasons;
    }

    /** 读取当前系统可激活直接角色 ID 列表（只读访问器）。 */
    public List<Long> activatableDirectRoleIds() {
        return activatableDirectRoleIds;
    }

    /** 读取当前已激活直接角色 ID 列表（只读访问器）。 */
    public List<Long> activeDirectRoleIds() {
        return activeDirectRoleIds;
    }

    /** 读取当前有效角色编码列表（只读访问器）。 */
    public List<String> effectiveRoleCodes() {
        return effectiveRoleCodes;
    }

    /** 读取当前有效 UI 短码列表（只读访问器）。 */
    public List<String> effectiveUiCodes() {
        return effectiveUiCodes;
    }

    /** 读取当前有效推导 API 操作标识列表（只读访问器）。 */
    public List<String> effectiveApiOperationIds() {
        return effectiveApiOperationIds;
    }
}
