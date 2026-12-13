package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationDecisionReport;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationTargetQuery;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;
import java.util.Objects;

/**
 * DDD 纯领域只读聚合：鉴权模拟上下文聚合（{@code AuthorizationSimulationAggregate}，零框架与零 {@code *UseCase} DTO 依赖）。
 *
 * <p>封装经版本一致性校验与三表 HMAC 验签的目标系统与被查用户快照，不持有任何仓储句柄，
 * 由应用服务显式传入 {@link OperatorContext} 与纯领域策略 {@link AuthorizationSimulationPolicy} 完成管辖子树校验与五步推导。
 */
public final class AuthorizationSimulationAggregate {

    private final AuthorizationSimulationInputSnapshot snapshot;

    /**
     * 以一致性输入快照构造 DDD 鉴权模拟聚合。
     *
     * <p>职责：封装被模拟用户与目标系统的不可变状态快照。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param snapshot 经三表 HMAC 验签的一致性输入快照
     */
    public AuthorizationSimulationAggregate(AuthorizationSimulationInputSnapshot snapshot) {
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot must not be null");
    }

    /**
     * 核验当前操作者对本聚合目标用户的管辖子树代查资格，并委托纯领域策略产出五阶段模拟决策报告。
     *
     * <p>职责：由聚合自身基于持有的被查用户 {@code userId} 与 {@code userDepartmentPath} 守护部门范围边界，再执行纯内存推导。
     * <p>GRASP：信息专家（Information Expert）与低耦合（Low Coupling）。不持有基础设施端口，所有输入显式传入。
     *
     * @param actor  当前请求操作者上下文
     * @param query  纯领域模拟查询目标
     * @param policy 纯领域模拟推导策略
     * @return 五阶段模拟决策报告
     */
    public SimulationDecisionReport evaluateForOperator(
            OperatorContext actor,
            SimulationTargetQuery query,
            AuthorizationSimulationPolicy policy) {
        Objects.requireNonNull(policy, "policy must not be null");
        policy.assertOperatorCanInspectUser(actor, snapshot.userId(), snapshot.userDepartmentPath());
        return policy.simulate(snapshot, query);
    }

    /**
     * 读取被查用户主键 ID（只读访问器）。
     *
     * @return 被查用户主键 ID
     */
    public long userId() {
        return snapshot.userId();
    }

    /**
     * 读取目标业务系统唯一编码（只读访问器）。
     *
     * @return 目标业务系统唯一编码
     */
    public String systemCode() {
        return snapshot.systemCode();
    }
}
