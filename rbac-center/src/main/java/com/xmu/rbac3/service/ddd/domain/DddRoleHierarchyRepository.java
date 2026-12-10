package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import java.util.List;
import java.util.Set;

/**
 * DDD 专属全局角色继承图与角色跨系统赋权领域仓储接口（零 {@code *UseCase} 应用层 DTO 依赖）。
 */
public interface DddRoleHierarchyRepository {

    /**
     * DDD 领域角色系统赋权树节点溯源快照。
     */
    record DomainUiGrantNode(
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

    /**
     * DDD 领域角色系统完整赋权与溯源快照（由应用服务映射为公共用例结果）。
     */
    record DomainRoleSystemGrantSnapshot(
            long roleId,
            String roleCode,
            String roleName,
            String systemCode,
            String strongVersionTag,
            Set<Long> directUiResourceIds,
            Set<Long> effectiveUiResourceIds,
            Set<String> derivedApiOperationIds,
            List<DomainUiGrantNode> uiTree
    ) {
    }

    /**
     * 获取 L3 全局角色继承图事务协调悲观锁（串行化并发双向加边，阻断成环 Write Skew）。
     */
    void acquireGlobalGraphLock();

    /**
     * 加载包含全部角色节点与有向继承边的全局角色图聚合根。
     *
     * @return 全局角色继承图聚合根
     */
    RoleHierarchyGraph loadGlobalGraph();

    /**
     * 加载全部启用业务系统的 UI 树与角色直接授权快照列表。
     *
     * @return 启用业务系统的 UI 赋权快照列表
     */
    List<SystemUiGrantSnapshot> loadEnabledSystemUiGrantSnapshots();

    /**
     * 加载全局静态用户-角色约束与各启用系统角色-权限约束的评估快照。
     *
     * @return 经三表 HMAC 验签的全局静态合规快照
     */
    GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot();

    /**
     * 持久化新增的有向继承边，并递增上级角色及其全部祖先角色的 {@code closure_version}。
     *
     * @param seniorId            上级角色 ID
     * @param juniorId            下级角色 ID
     * @param affectedAncestorIds 受影响需递增闭包版本的自身及祖先角色 ID 集合
     */
    void persistAddedEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestorIds);

    /**
     * 物理移除指定的有向继承边，并递增原上级角色及其全部祖先角色的 {@code closure_version}。
     *
     * @param seniorId            上级角色 ID
     * @param juniorId            下级角色 ID
     * @param affectedAncestorIds 删边前受影响需递增闭包版本的自身及祖先角色 ID 集合
     */
    void persistRemovedEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestorIds);

    /**
     * 加悲观行锁加载指定角色在目标业务系统的直接 UI 授权聚合根。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 目标业务系统编码
     * @return 角色系统直接 UI 授权聚合根
     */
    RoleSystemGrantAggregate loadRoleSystemGrantForUpdate(long roleId, String systemCode);

    /**
     * 加载指定角色在目标业务系统的完整赋权、有效推导与菱形多路径溯源领域快照。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 目标业务系统编码
     * @return 角色系统赋权与溯源领域快照
     */
    DomainRoleSystemGrantSnapshot loadRoleSystemGrantSnapshot(long roleId, String systemCode);

    /**
     * 持久化替换后的角色系统直接 UI 授权集合（逐行生成关系 HMAC-SHA256 签名）并递增受影响祖先角色的 {@code closure_version}。
     *
     * @param aggregate           已完成领域不变量校验的授权聚合根
     * @param affectedAncestorIds 受影响需推进闭包版本的自身及祖先角色 ID 集合
     * @return 保存后的最新角色系统赋权领域快照
     */
    DomainRoleSystemGrantSnapshot saveReplacedRoleSystemGrants(
            RoleSystemGrantAggregate aggregate,
            Set<Long> affectedAncestorIds);
}
