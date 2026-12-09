package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.Objects;

/**
 * DDD 领域聚合根：RBAC2 约束规则生命周期聚合（{@code ConstraintRuleAggregate}）。
 *
 * <p>GRASP：信息专家（Information Expert）。保护乐观锁版本号与“仅停用态规则允许物理删除”的状态机不变量。
 */
public final class ConstraintRuleAggregate {

    private final ConstraintRuleSpec spec;

    /**
     * 基于约束规则领域规约构造聚合根。
     *
     * <p>职责：持有单条约束规则的当前状态、乐观锁版本及配置详情。
     * <p>GRASP：信息专家（Information Expert）。聚合根掌握规则当前启停状态与版本号。
     *
     * @param spec 非空的约束规则规约
     */
    public ConstraintRuleAggregate(ConstraintRuleSpec spec) {
        this.spec = Objects.requireNonNull(spec, "ConstraintRuleSpec must not be null");
    }

    /**
     * 读取当前约束规则规约快照（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 约束规则规约
     */
    public ConstraintRuleSpec spec() {
        return spec;
    }

    /**
     * 核验客户端提交的预期乐观锁版本号与当前规则版本一致，失配时抛出 {@code 409 VERSION_CONFLICT}。
     *
     * <p>职责：防止管理员基于过期的界面状态并发启停同一条约束规则。
     * <p>GRASP：信息专家（Information Expert）。聚合根直接持有自身当前 {@code version}。
     *
     * @param expectedVersion 客户端携带的预期版本号
     */
    public void assertVersionMatches(long expectedVersion) {
        if (spec.version() != expectedVersion) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本冲突，请刷新重试");
        }
    }

    /**
     * 断言当前约束规则处于允许物理删除的 {@code DISABLED} 停用态，否则抛出 {@code 409 CONSTRAINT_ACTIVE_DELETE_FORBIDDEN}。
     *
     * <p>职责：强制落实“先停用、后物理删除”的安全生命周期规则。
     * <p>GRASP：信息专家（Information Expert）。由持有 {@code enabled} 状态的规则聚合自行守护删除前置不变量。
     */
    public void assertDeletable() {
        if (spec.enabled()) {
            throw new BusinessException(
                    BusinessErrorCode.CONSTRAINT_ACTIVE_DELETE_FORBIDDEN,
                    "启用态约束规则禁止直接删除，请先停用后再删除");
        }
    }
}
