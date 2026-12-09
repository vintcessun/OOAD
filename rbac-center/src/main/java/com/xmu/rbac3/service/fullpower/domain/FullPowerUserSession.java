package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionListResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.UiPermissionCheckResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 满血领域对象：用户会话（{@code FullPowerUserSession}）。
 *
 * <p>同时支撑 Servlet MVC 读写行为与 WebFlux 高频只读判定：
 * <ul>
 *   <li>纯快照读领域行为（{@link #toCurrentIdentity()}、{@link #toApiPermissionList()}、{@link #evaluateApiPermission}、
 *       {@link #evaluateUiPermission}）直接利用对象自身已验签状态完成判定（信息专家），不强迫只读平面注入任何阻塞写端口；</li>
 *   <li>需要持久化协同的行为（{@link #toActiveRolesView()}、{@link #logout}、{@link #switchActiveRoles}）通过窄协作者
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
    private final String status;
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
     * <p>职责：持有当前会话在目标受众系统的有效角色闭包、有效 UI 短码集、有效推导 API 操作集及动态冲突状态。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param sessionId                会话主键 ID
     * @param userId                   所属用户主键 ID
     * @param subject                  永久不可变主体标识
     * @param systemCode               受众业务系统编码
     * @param status                   会话状态
     * @param expiresAt                会话过期时间
     * @param sessionVersion           会话当前乐观锁版本号
     * @param conflict                 是否处于动态会话约束冲突态
     * @param conflictReasons          动态约束冲突原因列表
     * @param activatableDirectRoleIds 可激活直接角色 ID 列表
     * @param activeDirectRoleIds      当前已激活直接角色 ID 列表
     * @param effectiveRoleCodes       当前有效角色编码列表
     * @param effectiveUiCodes         当前有效 UI 短码列表
     * @param effectiveApiOperationIds 当前有效推导 API 操作列表
     * @param collaborators            可选的会话窄协作者（只读平面或持久化初始还原可传 {@code null}）
     */
    public FullPowerUserSession(
            long sessionId,
            long userId,
            String subject,
            String systemCode,
            String status,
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
        this.status = status;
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
     * <p>职责：显式分离纯会话快照数据与运行期基础设施端口引用。
     * <p>GRASP：信息专家（Information Expert）与低耦合（Low Coupling）。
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
     * 由满血会话对象直接产出 {@code GET /auth/me} 当前身份与受众系统合并权限视图（零 I/O，无需阻塞写端口）。
     *
     * <p>职责：合并当前会话自身持有的 {@code effectiveUiCodes} 与 {@code effectiveApiOperationIds}。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 当前身份与有效权限并集结果
     */
    public CurrentIdentityResult toCurrentIdentity() {
        Set<String> merged = new LinkedHashSet<>(effectiveUiCodes);
        merged.addAll(effectiveApiOperationIds);
        return new CurrentIdentityResult(subject, effectiveRoleCodes, List.copyOf(merged));
    }

    /**
     * 产出当前会话获准调用的全部后端 API {@code operationId} 列表（零 I/O）。
     *
     * <p>职责：直接返回会话内已验签推导的 API 操作集合。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 当前会话有效 API 操作列表结果
     */
    public ApiPermissionListResult toApiPermissionList() {
        return new ApiPermissionListResult(effectiveApiOperationIds);
    }

    /**
     * 判定当前会话能否调用指定后端 API {@code operationId}，并原样回显该标识（零 I/O）。
     *
     * <p>职责：对空白参数快速返回 400；处于动态冲突的会话一律返回 {@code allowed = false}，保持默认拒绝（Fail-closed）。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param operationId 待校验的后端 API 操作唯一标识
     * @return 携带原样 {@code operationId} 与布尔允许结果的响应
     */
    public ApiPermissionCheckResult evaluateApiPermission(String operationId) {
        if (operationId == null || operationId.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "operationId 不能为空");
        }
        boolean allowed = !conflict && effectiveApiOperationIds.contains(operationId);
        return new ApiPermissionCheckResult(operationId, allowed);
    }

    /**
     * 判定当前会话在受众业务系统是否拥有指定 UI 菜单或按钮权限短码（零 I/O）。
     *
     * <p>职责：严格按当前受众系统有效 UI 短码集合做包含判定。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param permissionCode 待核验的 UI 权限短码
     * @return 携带原样短码与布尔允许结果的响应
     */
    public UiPermissionCheckResult evaluateUiPermission(String permissionCode) {
        if (permissionCode == null || permissionCode.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "permission 不能为空");
        }
        boolean allowed = !conflict && effectiveUiCodes.contains(permissionCode);
        return new UiPermissionCheckResult(permissionCode, allowed);
    }

    /**
     * 通过会话持久化协作者补齐角色中文名称与动态约束提示，构建完整的会话激活角色视图。
     *
     * <p>职责：在 MVC 平面由满血会话对象协同自身端口输出激活角色与规则提示。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 当前会话激活角色与动态约束状态结果
     */
    public SessionActiveRolesResult toActiveRolesView() {
        return requireCollaborators().persistencePort().buildSessionActiveRolesView(this);
    }

    /**
     * 由满血会话对象自身解析退出令牌并委托会话端口撤销当前会话及持久化 {@code jti}。
     *
     * <p>职责：剥离并验签 Bearer JWT，精确撤销本会话实例。
     * <p>GRASP：信息专家（Information Expert）。退出动作直接作用在当前会话实例自身。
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
     * <p>职责：自主驱动会话激活角色在线自救或降权切换闭环，并返回刷新后的激活角色视图。
     * <p>GRASP：信息专家（Information Expert）与多态（Polymorphism）。
     *
     * @param expectedVersion             客户端提交的预期会话版本号
     * @param requestedRoleIds            请求切换的目标直接激活角色列表
     * @param verifiedDirectAssignedRoles 用户经验签的直接指派角色集合
     * @param now                         当前时间戳
     * @return 更新后的最新会话激活角色与有效权限视图
     */
    public SessionActiveRolesResult switchActiveRoles(
            long expectedVersion,
            List<Long> requestedRoleIds,
            Set<Long> verifiedDirectAssignedRoles,
            Instant now) {
        FullPowerSessionCollaborators deps = requireCollaborators();
        if (!"ACTIVE".equals(status) || (expiresAt != null && !expiresAt.isAfter(now))) {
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
                verifiedDirectAssignedRoles, requestedSet, deps.constraintEvaluatorRegistry());

        this.activeDirectRoleIds = List.copyOf(requestedSet);
        FullPowerUserSession refreshed = deps.persistencePort()
                .persistReplacedSessionActiveRoles(sessionId, systemCode, this.activeDirectRoleIds)
                .reattachCollaborators(deps);
        return refreshed.toActiveRolesView();
    }

    /**
     * 获取已附加的会话协作者，若反序列化后尚未调用 {@link #reattachCollaborators} 则立即快速失败。
     *
     * @return 非空的会话窄协作者集合
     */
    private FullPowerSessionCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException(
                    "FullPowerUserSession collaborators not attached; call reattachCollaborators() after deserialization/cache restore");
        }
        return collaborators;
    }

    /**
     * 读取会话主键 ID（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 会话主键 ID
     */
    public long sessionId() {
        return sessionId;
    }

    /**
     * 读取所属用户主键 ID（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 用户主键 ID
     */
    public long userId() {
        return userId;
    }

    /**
     * 读取永久不可变主体标识（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 主体标识 {@code subject}
     */
    public String subject() {
        return subject;
    }

    /**
     * 读取绑定业务系统编码（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 业务系统编码
     */
    public String systemCode() {
        return systemCode;
    }

    /**
     * 读取会话当前乐观锁版本号（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 会话乐观锁版本号
     */
    public long sessionVersion() {
        return sessionVersion;
    }

    /**
     * 判断会话是否处于动态约束冲突态（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 处于冲突态返回 {@code true}
     */
    public boolean conflict() {
        return conflict;
    }

    /**
     * 读取动态约束冲突原因列表（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 冲突原因字符串列表
     */
    public List<String> conflictReasons() {
        return conflictReasons;
    }

    /**
     * 读取当前系统可激活直接角色 ID 列表（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 可激活直接角色 ID 列表
     */
    public List<Long> activatableDirectRoleIds() {
        return activatableDirectRoleIds;
    }

    /**
     * 读取当前已激活直接角色 ID 列表（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 当前激活直接角色 ID 列表
     */
    public List<Long> activeDirectRoleIds() {
        return activeDirectRoleIds;
    }

    /**
     * 读取当前有效角色编码列表（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 有效角色编码列表
     */
    public List<String> effectiveRoleCodes() {
        return effectiveRoleCodes;
    }

    /**
     * 读取当前有效 UI 短码列表（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 有效 UI 权限短码列表
     */
    public List<String> effectiveUiCodes() {
        return effectiveUiCodes;
    }

    /**
     * 读取当前有效推导 API 操作标识列表（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 有效后端 API 操作标识列表
     */
    public List<String> effectiveApiOperationIds() {
        return effectiveApiOperationIds;
    }
}
