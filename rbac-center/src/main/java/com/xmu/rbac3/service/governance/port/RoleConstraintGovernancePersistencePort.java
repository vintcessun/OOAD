package com.xmu.rbac3.service.governance.port;

import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ProvenanceSystemSnapshot;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.RoleSummaryRecord;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 全局角色生命周期、多路径溯源与 RBAC2 约束规则编辑窄持久化端口（100% 纯 JDK 契约，零布尔控制耦合）。
 */
public interface RoleConstraintGovernancePersistencePort {

    /**
     * 完整全局角色记录快照。
     */
    record RoleDetailRecord(
            long id,
            String code,
            String name,
            String description,
            String status,
            boolean builtin,
            long closureVersion,
            long version
    ) {
    }

    /**
     * 约束规则持久化头部快照。
     */
    record ConstraintHeaderRecord(
            long id,
            long systemId,
            String systemCode,
            String code,
            String status,
            long version
    ) {
    }

    /** 获取 L3 全局协调悲观锁（{@code sys_grant_version(id=1) FOR UPDATE}）并推进协调序号。 */
    long acquireGlobalCoordinationLock();

    /** 按主键查询完整角色记录。 */
    Optional<RoleDetailRecord> findRoleById(long roleId);

    /** 按唯一角色编码查询完整角色记录。 */
    Optional<RoleDetailRecord> findRoleByCode(String code);

    /** 查询全部全局角色摘要映射（按主键升序）。 */
    Map<Long, RoleSummaryRecord> loadAllRolesMap();

    /** 仅查询候选角色 ID 集合中真实存在的角色主键集合（避免加载完整角色摘要对象产生印记耦合）。 */
    Set<Long> findExistingRoleIds(Collection<Long> candidateRoleIds);

    /** 读取全局启用态角色 ID 集合。 */
    Set<Long> loadEnabledRoleIds();

    /** 读取全局角色继承有向邻接表。 */
    Map<Long, Set<Long>> loadGlobalAdjacency();

    /** 加载全部启用业务系统的 UI 树与角色直接赋权快照。 */
    List<SystemUiGrantSnapshot> loadEnabledSystemUiGrantSnapshots();

    /** 加载经三表 HMAC 验签的全局静态合规评估快照。 */
    GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot();

    /** 加载指定系统用于多路径权限溯源的完整资源与直接授权快照。 */
    Optional<ProvenanceSystemSnapshot> loadProvenanceSystemSnapshot(String systemCode);

    /** 插入新建的全局启用角色。 */
    RoleNodeItem insertNewRole(String code, String name, String descriptionOrNull);

    /** 更新全局角色的名称与职责描述。 */
    RoleNodeItem updateRoleNameAndDescription(long roleId, String name, String descriptionOrNull);

    /** 将角色持久化为 {@code ENABLED}。 */
    void markRoleEnabled(long roleId);

    /** 将角色持久化为 {@code DISABLED}。 */
    void markRoleDisabled(long roleId);

    /** 批量递增指定角色集合（自身及受影响祖先）的 {@code closure_version} 并返回最新单角色视图。 */
    RoleNodeItem bumpClosureVersionsAndReload(Collection<Long> affectedRoleIds, long targetRoleId);

    /** 判断指定角色在继承图、用户角色、角色系统赋权、部门准入、约束成员或会话激活角色六处关联表中是否存在任何引用。 */
    boolean isRoleReferencedAnywhere(long roleId);

    /** 物理删除已停用且零引用的全局角色。 */
    void deleteRoleById(long roleId);

    /** 按主键查询约束规则头部及所属系统编码。 */
    Optional<ConstraintHeaderRecord> findConstraintHeaderById(long constraintId);

    /** 读取指定业务系统的 UI 节点规约映射。 */
    Map<Long, UiNodeSpec> loadSystemUiNodes(long systemId);

    /** 更新约束规则主表属性与角色/UI 成员子表，并递增所属系统的 {@code system_grant_version}。 */
    void saveUpdatedConstraintAndMembers(long constraintId, long systemId, ConstraintRuleSpec validatedDraft);

    /** 重新读取并返回更新后的完整 {@link ConstraintRuleSpec}。 */
    ConstraintRuleSpec reloadConstraintSpec(long constraintId, String systemCode);
}
