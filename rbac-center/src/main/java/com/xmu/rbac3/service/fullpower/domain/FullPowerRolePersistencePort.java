package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * FullPower 专属角色继承、系统直接赋权与约束规则持久化协作端口（与 DDD 仓储完全独立，零 {@code *UseCase} 应用层 DTO 依赖）。
 */
public interface FullPowerRolePersistencePort {

    /** FullPower 领域 UI 权限树节点赋权与溯源快照。 */
    record FullPowerUiGrantNode(
            long id,
            Long parentId,
            String type,
            String code,
            String labelZh,
            String status,
            boolean protectedCore,
            boolean directGranted,
            boolean effective,
            List<List<String>> provenancePaths
    ) {
    }

    /** FullPower 领域角色系统赋权与溯源快照。 */
    record FullPowerRoleSystemGrantSnapshot(
            long roleId,
            String roleCode,
            String roleName,
            String systemCode,
            String strongVersionTag,
            Set<Long> directUiResourceIds,
            Set<Long> effectiveUiResourceIds,
            Set<String> derivedApiOperationIds,
            List<FullPowerUiGrantNode> uiTree
    ) {
    }

    /** FullPower 领域系统约束总开关与规则列表快照。 */
    record FullPowerSystemConstraintsSnapshot(
            long systemId,
            String systemCode,
            String systemName,
            Map<String, Boolean> switches,
            Map<String, Long> switchVersions,
            List<ConstraintRuleSpec> rules
    ) {
    }

    /**
     * 获取 L3 全局继承图与静态约束事务协调悲观锁。
     */
    void lockGlobalGraph();

    /**
     * 持久化新增的有向继承边，并递增上级及祖先角色的 {@code closure_version}。
     *
     * @param seniorId          上级角色主键 ID
     * @param juniorId          下级角色主键 ID
     * @param affectedAncestors 受影响需递增闭包版本的自身及祖先角色 ID 集合
     */
    void insertHierarchyEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestors);

    /**
     * 物理删除指定的有向继承边，并递增删边前上级及原祖先角色的 {@code closure_version}。
     *
     * @param seniorId          上级角色主键 ID
     * @param juniorId          下级角色主键 ID
     * @param affectedAncestors 受影响需递增闭包版本的自身及原祖先角色 ID 集合
     */
    void deleteHierarchyEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestors);

    /**
     * 按业务系统编码解析系统主键 ID，不存在时抛出 {@code SYSTEM_NOT_FOUND}。
     *
     * @param systemCode 业务系统唯一编码
     * @return 业务系统主键 ID
     */
    long resolveSystemId(String systemCode);

    /**
     * 读取指定业务系统的 UI 资源树映射。
     *
     * @param systemId 业务系统主键 ID
     * @return UI 资源节点映射
     */
    Map<Long, UiNodeSpec> loadSystemUiTree(long systemId);

    /**
     * 读取并逐行校验 HMAC 后返回指定角色在目标系统的当前直接 UI 资源 ID 集合。
     *
     * @param systemId 业务系统主键 ID
     * @param roleId   角色主键 ID
     * @return 角色直接授权 UI ID 集合
     */
    Set<Long> loadRoleDirectUiIds(long systemId, long roleId);

    /**
     * 读取全局角色继承邻接表。
     *
     * @return 全局角色继承邻接表
     */
    Map<Long, Set<Long>> loadGlobalAdjacency();

    /**
     * 读取当前全局启用态角色 ID 集合。
     *
     * @return 启用角色 ID 集合
     */
    Set<Long> loadEnabledRoleIds();

    /**
     * 读取全部启用业务系统的 UI 树与角色直接授权快照列表（供业务网关裁决上界）。
     *
     * @return 启用业务系统的 UI 赋权快照列表
     */
    List<SystemUiGrantSnapshot> loadEnabledSystemUiGrantSnapshots();

    /**
     * 读取全局静态合规评估快照（供业务网关裁决静态约束与角色-权限约束）。
     *
     * @return 全局静态合规评估快照
     */
    GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot();

    /**
     * 保存角色在指定系统的替换后直接 UI 授权（逐行生成关系 HMAC 签名），递增受影响祖先闭包版本并返回最新领域快照。
     *
     * @param systemId          业务系统主键 ID
     * @param roleId            角色主键 ID
     * @param directUiIds       替换后的直接 UI 资源 ID 集合
     * @param affectedAncestors 受影响需递增闭包版本的自身及祖先角色 ID 集合
     * @return 最新角色系统赋权与溯源领域快照
     */
    FullPowerRoleSystemGrantSnapshot saveRoleDirectGrantsWithHmacAndBumpAncestors(
            long systemId,
            long roleId,
            Set<Long> directUiIds,
            Set<Long> affectedAncestors);

    /**
     * 组装指定角色在目标业务系统的完整赋权、有效推导与多路径溯源领域快照。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统编码
     * @return 角色系统赋权与溯源领域快照
     */
    FullPowerRoleSystemGrantSnapshot buildRoleSystemGrantSnapshot(long roleId, String systemCode);

    /**
     * 持久化新建的约束规则及其成员子表记录，并推进系统的 {@code system_grant_version}。
     *
     * @param draft 经定义校验的约束规则草稿
     * @return 已落库的约束规则规约
     */
    ConstraintRuleSpec insertNewConstraint(ConstraintRuleSpec draft);

    /**
     * 将指定约束规则持久化设为启用态并推进系统授权版本号。
     *
     * @param constraintId 约束规则主键 ID
     * @return 更新后的约束规则规约
     */
    ConstraintRuleSpec enableConstraintStatus(long constraintId);

    /**
     * 将指定约束规则持久化设为停用态并推进系统授权版本号。
     *
     * @param constraintId 约束规则主键 ID
     * @return 更新后的约束规则规约
     */
    ConstraintRuleSpec disableConstraintStatus(long constraintId);

    /**
     * 物理删除已停用的约束规则及其成员子表记录。
     *
     * @param constraintId 约束规则主键 ID
     */
    void deleteConstraintRowAndMembers(long constraintId);

    /**
     * 核对乐观锁版本后更新系统单类约束总开关目标状态并推进系统授权版本号。
     *
     * @param systemId        业务系统主键 ID
     * @param category        约束开关类别名
     * @param targetEnabled   客户端请求的目标布尔开关值
     * @param expectedVersion 预期乐观锁版本号
     * @return 该系统全部 6 类约束开关最新状态映射
     */
    Map<String, Boolean> toggleSystemSwitch(
            long systemId,
            String category,
            boolean targetEnabled,
            long expectedVersion);

    /**
     * 查询指定业务系统的约束类别开关与按维度过滤后的规则列表领域快照。
     *
     * @param systemCode      业务系统编码
     * @param dimensionFilter 可选的维度过滤字符串
     * @return 系统约束领域快照
     */
    FullPowerSystemConstraintsSnapshot querySystemConstraintsSnapshot(String systemCode, String dimensionFilter);
}
