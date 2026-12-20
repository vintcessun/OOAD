package com.xmu.rbac3.service.port.constraint;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 核心入站用例契约：全局三类与系统六类 RBAC2 约束开关与双维度约束规则全生命周期管理（{@code ID-01}、{@code CON-01}、{@code CON-02}）。
 *
 * <p>严格遵守审查红线 1 与开闭原则（OCP）：启用、停用、删除与系统开关切换各自拆分为语义明确的独立公开方法，无布尔动作开关耦合。
 */
public interface ConstraintManagementUseCase {

    /**
     * 指定配置范围的类别开关、独立版本号与规则列表只读视图。
     */
    record SystemConstraintsViewResult(
            long systemId,
            String systemCode,
            String systemName,
            Map<String, Boolean> categorySwitches,
            Map<String, Long> switchVersions,
            List<ConstraintRuleSpec> rules
    ) {
    }

    /**
     * 创建 RBAC2 约束规则命令。
     */
    record CreateConstraintCommand(
            String systemCode,
            String code,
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
            Set<Long> consequentUiResourceIds
    ) {
    }

    /**
     * 携带乐观锁预期版本号的约束规则状态变更命令。
     */
    record ChangeConstraintStatusCommand(long constraintId, long expectedVersion) {
    }

    /**
     * 切换单类开关。systemId 为 0 时只控制对应全局静态规则。
     */
    record ToggleSystemSwitchCommand(long systemId, String category, boolean enabled, long expectedVersion) {
    }

    /**
     * 查询指定配置范围的开关状态与按可选维度（{@code USER_ROLE} / {@code ROLE_PERMISSION}）过滤后的规则列表。
     *
     * @param systemCode      业务系统编码或全局配置标识 {@code _global}
     * @param dimensionFilter 可选维度过滤字符串（为空时返回全部维度规则）
     * @return 系统约束开关与规则列表总览结果
     */
    SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter);

    /**
     * 在指定配置范围新建并立即启用一条 RBAC2 约束规则。
     *
     * <p>前置条件：操作者归属根部门；规则编码在同一配置范围唯一；维度/类别/{@code scope} 组合已注册对应多态评估器且参数结构合法；
     * 引用角色或同系统非 {@code DIRECTORY} UI 节点真实存在；静态规则与 DSD 须通过存量数据或单角色继承检查，且至少保留一名可操作超管。
     * <p>副作用与失败语义：写入规则主表及成员子表、仅系统级规则递增目标系统 {@code system_grant_version} 并写入同事务审计；
     * 失败时抛出 {@code INVALID_CONSTRAINT_DEFINITION}（400）、{@code CONFLICT}（409）、{@code CONSTRAINT_EXISTING_VIOLATION}（409）、
     * {@code ROLE_PERMISSION_EXISTING_VIOLATION}（409）或 {@code LAST_SUPER_ADMIN}（409）。
     *
     * @param command 创建约束规则命令
     * @return 已落库的新约束规则规约
     */
    ConstraintRuleSpec createConstraint(CreateConstraintCommand command);

    /**
     * 启用一条当前处于停用态的约束规则。
     *
     * <p>前置条件：操作者归属根部门，目标规则存在且 {@code expectedVersion} 与当前乐观锁版本一致，静态规则与 DSD 通过存量复核且保留可操作超管。
     * <p>副作用：更新状态为 {@code ENABLED}、仅系统级规则推进 {@code system_grant_version} 并写入同事务审计。
     *
     * @param command 携带预期版本号的状态变更命令
     * @return 启用后的最新约束规则规约
     */
    ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command);

    /**
     * 停用一条现有约束规则。
     *
     * <p>前置条件：操作者归属根部门，目标规则存在且 {@code expectedVersion} 匹配。
     * <p>副作用：更新状态为 {@code DISABLED}、仅系统级规则推进 {@code system_grant_version} 并写入同事务审计。
     *
     * @param command 携带预期版本号的状态变更命令
     * @return 停用后的最新约束规则规约
     */
    ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command);

    /**
     * 物理删除一条已处于 {@code DISABLED} 停用态的约束规则及其成员记录，释放同一配置范围规则编码复用。
     *
     * <p>前置条件：操作者归属根部门，目标规则存在且当前必须已停用（对启用态规则直接删除返回 {@code 409 CONSTRAINT_ACTIVE_DELETE_FORBIDDEN}）。
     *
     * @param constraintId 待删除约束规则主键 ID
     */
    void deleteDisabledConstraint(long constraintId);

    /**
     * 切换全局或系统的单类约束开关。
     *
     * <p>前置条件：操作者归属根部门，配置范围与类别存在且 {@code expectedVersion} 匹配；当开启开关时现存静态数据必须合规且保留可操作超管。
     * <p>副作用：更新开关表状态、仅系统级开关递增系统 {@code system_grant_version} 并写入同事务审计。
     *
     * @param command 切换系统约束类别开关命令
     * @return 更新后的全局 3 类或系统 6 类开关状态映射
     */
    Map<String, Boolean> toggleSystemConstraintSwitch(ToggleSystemSwitchCommand command);
}
