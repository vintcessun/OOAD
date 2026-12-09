package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * 满血领域对象：RBAC2 约束规则（{@code FullPowerConstraintRule}）。
 *
 * <p>自主编排启停切换、乐观锁版本核验、存量静态规则合规校验与停用后物理删除。
 */
public final class FullPowerConstraintRule implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final ConstraintRuleSpec spec;
    private transient FullPowerRoleCollaborators collaborators;

    /**
     * 基于约束规则规约构造满血约束对象。
     *
     * <p>职责：封装约束规则配置、当前状态与乐观锁版本号。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param spec 非空的约束规则规约
     */
    public FullPowerConstraintRule(ConstraintRuleSpec spec) {
        this.spec = Objects.requireNonNull(spec, "spec must not be null");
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
     * 在加载或反序列化恢复后重新绑定 {@code transient} 协作端口。
     *
     * @param collaborators 非空的满血协作者集合
     * @return 绑定协作者后的当前实例
     */
    public FullPowerConstraintRule reattachCollaborators(FullPowerRoleCollaborators collaborators) {
        this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
        return this;
    }

    /**
     * 由满血约束规则对象自身核验操作者资格与乐观锁版本号、持久化启用状态，并在静态规则场景触发全库现存数据合规复核。
     *
     * <p>职责：调用语义明确的 {@link FullPowerRolePersistencePort#enableConstraintStatus} 并协同合规网关完成存量复核。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param expectedVersion 客户端提交的预期乐观锁版本号
     * @return 启用后的最新约束规则规约
     */
    public ConstraintRuleSpec enableSelf(long expectedVersion) {
        FullPowerRoleCollaborators deps = requireCollaborators();
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(
                deps.operatorProvider().requireCurrentOperator(), false);
        if (spec.version() != expectedVersion) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本冲突");
        }
        deps.persistencePort().lockGlobalGraph();
        ConstraintRuleSpec updated = deps.persistencePort().enableConstraintStatus(spec.id());
        if (deps.complianceGateway().isStaticMutationRule(updated)) {
            BusinessErrorCode err = updated.dimension() == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            deps.complianceGateway().assertAllSystemsStaticAndRolePermCompliant(
                    deps.persistencePort().loadGlobalAdjacency(), null, null, null, err);
        }
        return updated;
    }

    /**
     * 由满血约束规则对象自身核验操作者资格与乐观锁版本号并持久化停用状态。
     *
     * <p>职责：调用语义明确的 {@link FullPowerRolePersistencePort#disableConstraintStatus} 完成停用落库。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param expectedVersion 客户端提交的预期乐观锁版本号
     * @return 停用后的最新约束规则规约
     */
    public ConstraintRuleSpec disableSelf(long expectedVersion) {
        FullPowerRoleCollaborators deps = requireCollaborators();
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(
                deps.operatorProvider().requireCurrentOperator(), false);
        if (spec.version() != expectedVersion) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本冲突");
        }
        return deps.persistencePort().disableConstraintStatus(spec.id());
    }

    /**
     * 由满血约束规则对象自身校验“仅停用态允许物理删除”不变量并委托端口清理主表与成员记录。
     *
     * <p>职责：拦截对启用态规则的直接删除请求（{@code 409 CONSTRAINT_ACTIVE_DELETE_FORBIDDEN}）。
     * <p>GRASP：信息专家（Information Expert）。规则对象直接掌握自身当前启用状态，自行守护删除条件。
     */
    public void deleteSelf() {
        FullPowerRoleCollaborators deps = requireCollaborators();
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(
                deps.operatorProvider().requireCurrentOperator(), false);
        if (spec.enabled()) {
            throw new BusinessException(
                    BusinessErrorCode.CONSTRAINT_ACTIVE_DELETE_FORBIDDEN,
                    "启用态约束规则禁止直接删除，请先停用后再删除");
        }
        deps.persistencePort().deleteConstraintRowAndMembers(spec.id());
    }

    /**
     * 获取已附加的运行期协作者，未附加时立即快速失败。
     *
     * @return 非空协作者集合
     */
    private FullPowerRoleCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException("FullPowerConstraintRule collaborators not attached; call reattachCollaborators()");
        }
        return collaborators;
    }
}
