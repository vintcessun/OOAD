package com.xmu.rbac3.service.port.governance;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.NodeProvenanceDetailItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import java.util.List;
import java.util.Set;

/**
 * 全局角色生命周期、角色多路径断路溯源与 RBAC2 约束规则定义编辑入站用例契约
 * （{@code ROLE-01}、{@code ROLE-04}、{@code ROLE-05}、{@code CON-02}）。
 *
 * <p>严格遵守接口隔离原则（ISP）、红线 1（零布尔控制耦合）与红线 6（100% 纯 JDK 契约）。
 */
public interface RoleConstraintGovernanceUseCase {

    /**
     * 角色在指定系统的完整有效路径、断路路径与节点关联 API 溯源结果。
     */
    record RoleProvenanceDetailsResult(
            long roleId,
            String roleCode,
            String roleName,
            String systemCode,
            List<NodeProvenanceDetailItem> nodes
    ) {
    }

    /**
     * 新建全局角色命令。
     */
    record CreateRoleCommand(String code, String name, String description) {
    }

    /**
     * 更新全局角色名称与描述命令。
     */
    record UpdateRoleCommand(long roleId, String name, String description, long expectedVersion) {
    }

    /**
     * 编辑现有 RBAC2 约束规则定义命令（{@code CON-02}）。
     */
    record UpdateConstraintCommand(
            long constraintId,
            String name,
            String description,
            String dimension,
            String kind,
            String scope,
            Integer minCount,
            Integer maxCount,
            Long targetRoleId,
            Set<Long> memberRoleIds,
            Long antecedentRoleId,
            Set<Long> consequentRoleIds,
            Long targetUiResourceId,
            Set<Long> memberUiResourceIds,
            Long antecedentUiResourceId,
            Set<Long> consequentUiResourceIds,
            long expectedVersion
    ) {
    }

    /** 查询指定角色在目标业务系统的全部有效继承路径、因中间停用而断开的路径及每个界面节点的关联 API 摘要。 */
    RoleProvenanceDetailsResult getRoleProvenanceDetails(long roleId, String systemCode);

    /** 新建全局跨系统角色。 */
    RoleNodeItem createRole(CreateRoleCommand command);

    /** 更新全局角色的名称与职责说明。 */
    RoleNodeItem updateRole(UpdateRoleCommand command);

    /** 启用已停用的全局角色，复核全系统静态约束并递增自身及上级祖先闭包版本号。 */
    RoleNodeItem enableRole(long roleId, long expectedVersion);

    /** 停用非内置全局角色，复核静态约束/超管底线并递增自身及上级祖先闭包版本号。 */
    RoleNodeItem disableRole(long roleId, long expectedVersion);

    /** 物理删除已停用且在全库零引用的非内置角色。 */
    void deleteRole(long roleId);

    /** 编辑现有 RBAC2 约束规则的名称、作用域、阈值与成员集合，并在启用态下同步复核静态合规性（{@code CON-02}）。 */
    ConstraintRuleSpec updateConstraintRule(UpdateConstraintCommand command);
}
