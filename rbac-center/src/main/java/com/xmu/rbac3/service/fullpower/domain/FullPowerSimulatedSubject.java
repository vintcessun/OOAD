package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationDecisionReport;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationTargetQuery;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;
import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * 满血领域对象：被模拟鉴权的目标主体上下文（{@code FullPowerSimulatedSubject}，零 {@code *UseCase} 应用层 DTO 依赖）。
 *
 * <p>遵循邱明老师满血模型规范（审查红线 7 与 12）：
 * <ul>
 *   <li>通过 {@code private transient} 持有窄协作者 {@link FullPowerAuthorizationCollaborators}，序列化或缓存恢复后经
 *       {@link #reattachCollaborators} 重新挂载；</li>
 *   <li>当前操作者 {@link OperatorContext} 由应用层显式传入首参，满血对象自主协调入参快检、窄端口快照装载、管辖子树校验与五步推导。</li>
 * </ul>
 */
public final class FullPowerSimulatedSubject implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String systemCode;
    private final long targetUserId;

    private transient FullPowerAuthorizationCollaborators collaborators;

    /**
     * 构造满血模拟鉴权主体对象。
     *
     * <p>职责：绑定目标系统编码、被查用户 ID 与可选的窄协作者集合。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param systemCode    目标业务系统唯一编码
     * @param targetUserId  被模拟用户主键 ID
     * @param collaborators 可选窄协作者集合
     */
    public FullPowerSimulatedSubject(
            String systemCode,
            long targetUserId,
            FullPowerAuthorizationCollaborators collaborators) {
        this.systemCode = systemCode;
        this.targetUserId = targetUserId;
        this.collaborators = collaborators;
    }

    /**
     * 从缓存或反序列化恢复后重新挂载满血窄协作者。
     *
     * <p>职责：恢复 {@code transient} 协作者引用，杜绝将基础设施句柄序列化进缓存。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param collaborators 非空窄协作者集合
     * @return 挂载完成后的当前对象
     */
    public FullPowerSimulatedSubject reattachCollaborators(FullPowerAuthorizationCollaborators collaborators) {
        this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
        return this;
    }

    /**
     * 判断当前满血对象是否已挂载窄协作者。
     *
     * @return 已挂载返回 {@code true}
     */
    public boolean hasCollaboratorsAttached() {
        return collaborators != null;
    }

    /**
     * 由满血对象自主编排：零 I/O 快检 -> 经窄端口读取版本一致且三表验签通过的快照 -> 校验操作者管辖部门子树 -> 产出五步决策报告。
     *
     * <p>职责：将鉴权模拟的业务协作完整封装在满血领域对象内部，使上层 Service 退化为极薄转发壳。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。
     *
     * @param actor 当前认证操作者上下文（显式传入）
     * @param query 纯领域模拟鉴权目标规约
     * @return 不可变的五阶段模拟鉴权报告
     */
    public SimulationDecisionReport simulateAccess(OperatorContext actor, SimulationTargetQuery query) {
        FullPowerAuthorizationCollaborators deps = requireCollaborators();
        deps.simulationPolicy().validateQueryFast(query);
        AuthorizationSimulationInputSnapshot snapshot = deps.simulationPort()
                .loadConsistentSimulationSnapshot(systemCode, targetUserId, query.sessionId());
        deps.simulationPolicy().assertOperatorCanInspectUser(actor, snapshot.userId(), snapshot.userDepartmentPath());
        return deps.simulationPolicy().simulate(snapshot, query);
    }

    /**
     * 校验并返回已挂载的窄协作者，未挂载时快速抛出非法状态异常。
     */
    private FullPowerAuthorizationCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException(
                    "FullPowerSimulatedSubject collaborators not attached; call reattachCollaborators() first");
        }
        return collaborators;
    }

    /** 读取目标系统唯一编码（只读访问器）。 */
    public String systemCode() {
        return systemCode;
    }

    /** 读取被查目标用户主键 ID（只读访问器）。 */
    public long targetUserId() {
        return targetUserId;
    }
}
