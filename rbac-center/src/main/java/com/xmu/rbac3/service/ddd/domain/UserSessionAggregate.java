package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * DDD 领域聚合根：用户单系统会话聚合（{@code UserSessionAggregate}）。
 *
 * <p>封装会话活跃态校验、乐观锁版本号核对与激活直接角色子集切换自救不变量，零框架依赖。
 */
public final class UserSessionAggregate {

    private final long sessionId;
    private final long userId;
    private final long systemId;
    private final String systemCode;
    private final String status;
    private final Instant expiresAt;
    private final long version;
    private List<Long> activeDirectRoleIds;

    /**
     * 重建用户会话聚合根状态。
     *
     * <p>职责：持有会话标识、绑定系统、有效期、当前乐观锁版本号与当前直接激活角色列表。
     * <p>GRASP：信息专家（Information Expert）。会话版本与激活角色子集集中保存在会话聚合内部。
     *
     * @param sessionId           会话主键 ID
     * @param userId              所属用户主键 ID
     * @param systemId            受众业务系统主键 ID
     * @param systemCode          受众业务系统编码
     * @param status              会话状态（{@code ACTIVE} / {@code REVOKED}）
     * @param expiresAt           会话过期时间
     * @param version             会话当前乐观锁版本号
     * @param activeDirectRoleIds 当前已激活的直接指派角色 ID 列表
     */
    public UserSessionAggregate(
            long sessionId,
            long userId,
            long systemId,
            String systemCode,
            String status,
            Instant expiresAt,
            long version,
            List<Long> activeDirectRoleIds) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.systemId = systemId;
        this.systemCode = systemCode;
        this.status = status;
        this.expiresAt = expiresAt;
        this.version = version;
        this.activeDirectRoleIds = List.copyOf(activeDirectRoleIds);
    }

    /**
     * 校验会话活跃未过期、核对乐观锁 {@code expectedVersion} 并验证目标系统激活策略后，替换当前激活直接角色集并返回变更前列表。
     *
     * <p>职责：拦截已撤销/已过期会话（401）、拦截并发版本冲突（409 VERSION_CONFLICT），委托 {@link SystemSessionPolicyContext}
     * 核验直接角色子集、{@code LOGIN} 根与动态会话约束，最终完成内存状态切换。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。将会话版本守卫与激活集状态替换封存在会话聚合内。
     *
     * @param expectedVersion         客户端提交的预期会话版本号
     * @param requestedRoleIds        请求切换的目标直接激活角色列表
     * @param userDirectAssignedRoles 用户经验签的直接指派角色集合
     * @param policyContext           目标业务系统会话激活策略上下文
     * @param evaluatorRegistry       多态约束评估器注册表
     * @param now                     当前时间戳
     * @return 切换前的直接激活角色 ID 列表（供审计记录变更前快照）
     */
    public List<Long> replaceActiveRoles(
            long expectedVersion,
            List<Long> requestedRoleIds,
            Set<Long> userDirectAssignedRoles,
            SystemSessionPolicyContext policyContext,
            ConstraintEvaluatorRegistry evaluatorRegistry,
            Instant now) {
        if (!"ACTIVE".equals(status) || !expiresAt.isAfter(now)) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期");
        }
        if (this.version != expectedVersion) {
            throw new BusinessException(
                    BusinessErrorCode.VERSION_CONFLICT,
                    "会话并发版本冲突，预期 version=" + expectedVersion + "，实际=" + this.version);
        }
        Set<Long> deduplicated = new LinkedHashSet<>(requestedRoleIds);
        policyContext.validateReplacementRoles(userDirectAssignedRoles, deduplicated, evaluatorRegistry);
        List<Long> before = this.activeDirectRoleIds;
        this.activeDirectRoleIds = List.copyOf(deduplicated);
        return before;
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
     * 读取绑定业务系统主键 ID（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 业务系统主键 ID
     */
    public long systemId() {
        return systemId;
    }

    /**
     * 读取绑定业务系统编码（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 业务系统唯一编码
     */
    public String systemCode() {
        return systemCode;
    }

    /**
     * 读取会话当前乐观锁版本号（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 会话乐观锁版本号
     */
    public long version() {
        return version;
    }

    /**
     * 读取会话当前已激活的直接指派角色 ID 不可变列表（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 当前激活直接角色 ID 列表
     */
    public List<Long> activeDirectRoleIds() {
        return activeDirectRoleIds;
    }
}
