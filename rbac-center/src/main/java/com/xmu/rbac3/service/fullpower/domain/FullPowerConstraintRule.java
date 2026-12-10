package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * 满血领域对象：RBAC2 约束规则（{@code FullPowerConstraintRule}，显式接收 {@link OperatorContext}，零隐式线程上下文耦合）。
 */
public final class FullPowerConstraintRule implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final ConstraintRuleSpec spec;
    private transient FullPowerRoleCollaborators collaborators;

    /**
     * 基于约束规则规约构造满血约束对象。
     *
     * @param spec 非空的约束规则规约
     */
    public FullPowerConstraintRule(ConstraintRuleSpec spec) {
        this.spec = Objects.requireNonNull(spec, "spec must not be null");
    }

    /** 读取当前约束规则规约快照（只读访问器）。 */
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
     * 由满血约束规则对象基于显式传入的 {@code actor} 核验资格与乐观锁版本号、持久化启用状态，并在静态规则场景触发存量合规复核。
     *
     * @param actor           当前已认证操作者上下文
     * @param expectedVersion 客户端提交的预期乐观锁版本号
     * @return 启用后的最新约束规则规约
     */
    public ConstraintRuleSpec enableSelf(OperatorContext actor, long expectedVersion) {
        Objects.requireNonNull(actor, "actor must not be null");
        FullPowerRoleCollaborators deps = requireCollaborators();
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(actor, false);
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
     * 由满血约束规则对象基于显式传入的 {@code actor} 核验资格与乐观锁版本号并持久化停用状态。
     *
     * @param actor           当前已认证操作者上下文
     * @param expectedVersion 客户端提交的预期乐观锁版本号
     * @return 停用后的最新约束规则规约
     */
    public ConstraintRuleSpec disableSelf(OperatorContext actor, long expectedVersion) {
        Objects.requireNonNull(actor, "actor must not be null");
        FullPowerRoleCollaborators deps = requireCollaborators();
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(actor, false);
        if (spec.version() != expectedVersion) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本冲突");
        }
        return deps.persistencePort().disableConstraintStatus(spec.id());
    }

    /**
     * 由满血约束规则对象基于显式传入的 {@code actor} 校验“仅停用态允许物理删除”不变量并委托端口清理主表与成员记录。
     *
     * @param actor 当前已认证操作者上下文
     */
    public void deleteSelf(OperatorContext actor) {
        Objects.requireNonNull(actor, "actor must not be null");
        FullPowerRoleCollaborators deps = requireCollaborators();
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(actor, false);
        if (spec.enabled()) {
            throw new BusinessException(
                    BusinessErrorCode.CONSTRAINT_ACTIVE_DELETE_FORBIDDEN,
                    "启用态约束规则禁止直接删除，请先停用后再删除");
        }
        deps.persistencePort().deleteConstraintRowAndMembers(spec.id());
    }

    /** 获取已附加的运行期协作者，未附加时立即快速失败。 */
    private FullPowerRoleCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException("FullPowerConstraintRule collaborators not attached; call reattachCollaborators()");
        }
        return collaborators;
    }
}
