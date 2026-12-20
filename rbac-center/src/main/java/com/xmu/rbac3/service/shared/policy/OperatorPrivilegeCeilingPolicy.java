package com.xmu.rbac3.service.shared.policy;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 操作者根部门写资格、内置 {@code SUPER_ADMIN} 角色保护与当前会话授权委派上界（Privilege Ceiling）纯领域策略（零 Spring 注解耦合）。
 */
public final class OperatorPrivilegeCeilingPolicy {

    /**
     * 构造无状态的授权委派上界业务策略。
     *
     * <p>职责：初始化纯内存授权上界裁决器，不持有任何线程或基础设施可变状态。
     * <p>GRASP：纯虚构（Pure Fabrication）。跨操作者会话上下文与目标角色/系统的委派规则不属于任一实体表，收敛为独立无状态策略。
     */
    public OperatorPrivilegeCeilingPolicy() {
    }

    /**
     * 计算指定会话有效角色闭包在全部启用业务系统所覆盖的有效 UI 资源上界映射（{@code systemCode -> Set<uiResourceId>}）。
     *
     * <p>职责：根据会话有效角色闭包与各启用系统 UI 授权快照计算操作者在各系统的最大可委派 UI 集合。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param sessionEffectiveRoleIds 当前会话有效角色闭包 ID 集合
     * @param enabledSystemSnapshots  全部启用系统的 UI 树与直接赋权快照
     * @return 按系统编码索引的可委派 UI 资源 ID 上界映射
     */
    public Map<String, Set<Long>> computeCeilingUiIdsAcrossSystems(
            Collection<Long> sessionEffectiveRoleIds,
            Collection<SystemUiGrantSnapshot> enabledSystemSnapshots) {
        if (sessionEffectiveRoleIds == null || sessionEffectiveRoleIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<Long>> ceilings = new HashMap<>();
        for (SystemUiGrantSnapshot sys : enabledSystemSnapshots) {
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long rid : sessionEffectiveRoleIds) {
                rawUi.addAll(sys.directGrantsByRole().getOrDefault(rid, Set.of()));
            }
            ceilings.put(sys.systemCode(), RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, sys.uiNodes()));
        }
        return Map.copyOf(ceilings);
    }

    /**
     * 核验当前操作者是否具备根部门（{@code /1/}）全局配置写资格。
     *
     * <p>职责：阻断非根部门管理员修改全局角色、继承边、系统资源目录或 RBAC2 约束规则，单独表达根部门资格准入，零布尔控制参数。
     * <p>GRASP：信息专家（Information Expert）。直接依据 {@link OperatorContext} 已验签的部门路径做对象级范围鉴权。
     *
     * @param actor 当前已认证操作者上下文
     */
    public void assertRootDepartmentOperator(OperatorContext actor) {
        if (!actor.isRootDepartmentMember()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "全局角色、继承图与约束配置仅限根部门（/1/）管理用户执行");
        }
    }

    /**
     * 核验触及内置角色（{@code SUPER_ADMIN}）的操作者同时具备根部门资格与当前会话有效超级管理员身份。
     *
     * <p>职责：与 {@link #assertRootDepartmentOperator(OperatorContext)} 语义物理分离，防止普通根部门管理员篡改内置超管角色或其关联继承边。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。
     *
     * @param actor 当前已认证操作者上下文
     */
    public void assertSuperAdminForBuiltinRole(OperatorContext actor) {
        assertRootDepartmentOperator(actor);
        if (!actor.isEffectiveSuperAdmin()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "涉及内置 SUPER_ADMIN 角色的操作仅限有效超级管理员执行");
        }
    }

    /**
     * 核验角色直接赋权新增的 UI 资源集合是否未超出当前操作者会话在目标系统的授权委派上界。
     *
     * <p>职责：对非超级管理员操作者，要求本次新增授予的全部 {@code MENU}/{@code BUTTON} ID 必须包含在其当前会话有效上界内。
     * <p>GRASP：信息专家（Information Expert）。操作者上下文直接携带按系统预计算的有效 UI 上界集合。
     *
     * @param actor           当前已认证操作者上下文
     * @param systemCode      目标业务系统编码
     * @param newlyAddedUiIds 本次赋权相较原状态新增的 UI 资源 ID 集合
     */
    public void assertDeltaUiWithinOperatorCeiling(
            OperatorContext actor,
            String systemCode,
            Set<Long> newlyAddedUiIds) {
        if (actor.isEffectiveSuperAdmin() || newlyAddedUiIds.isEmpty()) {
            return;
        }
        if (!actor.ceilingUiIdsForSystem(systemCode).containsAll(newlyAddedUiIds)) {
            throw new BusinessException(
                    BusinessErrorCode.PRIVILEGE_CEILING_EXCEEDED,
                    "新增授予的菜单/按钮权限超出操作者当前会话在系统 " + systemCode + " 的授权委派上界");
        }
    }

    /**
     * 核验添加角色继承边后，上级角色在各启用业务系统新增获得的有效 UI 权限是否均未超出当前操作者会话的授权委派上界。
     *
     * <p>职责：对比加边前后上级角色的有效角色闭包，在每个启用系统的 UI 快照上计算新增生效的 UI 差集并逐系统核对操作者上界。
     * <p>GRASP：信息专家（Information Expert）与低耦合（Low Coupling）。只接收持久化层读取的 {@link SystemUiGrantSnapshot}，
     * 避免持久化适配器越界抛出 {@code PRIVILEGE_CEILING_EXCEEDED} 业务异常。
     *
     * @param actor                  当前已认证操作者上下文
     * @param enabledRoleIds         当前全局处于启用态的角色 ID 集合
     * @param beforeAdjacency        加边前的全局继承邻接表
     * @param afterAdjacency         加边后的候选全局继承邻接表
     * @param seniorRoleId           本次新增继承边的上级角色 ID
     * @param enabledSystemSnapshots 全部启用系统的 UI 树与角色直接赋权快照
     */
    public void assertHierarchyDeltaWithinOperatorCeiling(
            OperatorContext actor,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> beforeAdjacency,
            Map<Long, Set<Long>> afterAdjacency,
            long seniorRoleId,
            Collection<SystemUiGrantSnapshot> enabledSystemSnapshots) {
        if (actor.isEffectiveSuperAdmin()) {
            return;
        }
        Set<Long> beforeClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                List.of(seniorRoleId), enabledRoleIds, beforeAdjacency);
        Set<Long> afterClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                List.of(seniorRoleId), enabledRoleIds, afterAdjacency);
        for (SystemUiGrantSnapshot sys : enabledSystemSnapshots) {
            Set<Long> beforeRaw = new LinkedHashSet<>();
            beforeClosure.forEach(r -> beforeRaw.addAll(sys.directGrantsByRole().getOrDefault(r, Set.of())));
            Set<Long> afterRaw = new LinkedHashSet<>();
            afterClosure.forEach(r -> afterRaw.addAll(sys.directGrantsByRole().getOrDefault(r, Set.of())));

            Set<Long> delta = new LinkedHashSet<>(RbacDerivationAlgorithms.computeEffectiveUiIds(afterRaw, sys.uiNodes()));
            delta.removeAll(RbacDerivationAlgorithms.computeEffectiveUiIds(beforeRaw, sys.uiNodes()));
            if (!actor.ceilingUiIdsForSystem(sys.systemCode()).containsAll(delta)) {
                throw new BusinessException(
                        BusinessErrorCode.PRIVILEGE_CEILING_EXCEEDED,
                        "添加继承边导致上级角色在系统 " + sys.systemCode() + " 新增的有效权限超出当前会话授权委派上界");
            }
        }
    }
}
