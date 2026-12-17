package com.xmu.rbac3.service.governance.port;

import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.DepartmentAllowedRolesPreviewResult;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.DepartmentTreeNodeItem;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.PasswordChangePolicy;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UserAdminItem;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UserPageResult;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.BoundApiSummaryItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.SimpleRoleRef;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.ApiMappingSpec;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 组织部门树、角色准入、加密用户维护与细粒度 L2/L3 锁用户角色指派窄持久化端口（100% 纯 JDK 契约，零布尔控制耦合）。
 */
public interface DepartmentUserPersistencePort {

    /**
     * 组织部门持久化快照。
     */
    record DepartmentRecord(long id, Long parentId, String code, String name, String path, String status, long version) {
    }

    /**
     * 全局角色持久化简要快照。
     */
    record RoleSummaryRecord(long id, String code, String name, String status, boolean builtin) {
    }

    /**
     * 已验签用户核心持久化快照。
     */
    record VerifiedUserRecord(
            long id,
            String subject,
            String username,
            String decryptedName,
            String decryptedPhoneOrNull,
            long departmentId,
            String status,
            long tokenVersion,
            long userRoleVersion,
            boolean mustChangePassword,
            long version
    ) {
    }

    /**
     * 已验签用户直接角色关系记录。
     */
    record VerifiedUserRoleGrant(long roleId, Long assignedBy, Instant assignedAt) {
    }

    /**
     * 数据库下推分页检索用户的规范化筛选规格。
     */
    record ScopedUserSearchSpec(
            String operatorDepartmentPath,
            String targetDeptPathPrefix,
            Long exactDepartmentId,
            String normalizedStatusOrNull,
            String normalizedKeywordLower,
            int page,
            int pageSize
    ) {
    }

    /**
     * 新建加密签名用户持久化规格。
     */
    record NewEncryptedUserSpec(
            String subject,
            String username,
            String passwordHash,
            String plainName,
            String plainNo,
            String plainPhoneOrNull,
            long departmentId,
            PasswordChangePolicy passwordPolicy,
            Instant createdAt
    ) {
    }

    /**
     * 更新用户加密资料（不含口令重置）持久化规格。
     */
    record UpdateUserProfileSpec(
            long userId,
            String plainName,
            String plainNo,
            String plainPhoneOrNull,
            PasswordChangePolicy optionalPasswordPolicy
    ) {
    }

    /**
     * 更新用户加密资料并同步重置口令吊销旧会话持久化规格。
     */
    record UpdateUserWithPasswordResetSpec(
            long userId,
            String plainName,
            String plainNo,
            String plainPhoneOrNull,
            String newPasswordHash,
            PasswordChangePolicy passwordPolicy
    ) {
    }

    /**
     * 多路径有效权限溯源所需的系统资源与授权上下文快照。
     */
    record ProvenanceSystemSnapshot(
            long systemId,
            String systemCode,
            String systemStatus,
            Map<Long, UiNodeSpec> uiSpecs,
            List<ProvenanceUiMeta> uiNodesOrdered,
            Map<Long, List<BoundApiSummaryItem>> boundApisByUiId,
            List<ApiMappingSpec> apiMappings,
            List<BoundApiSummaryItem> allSystemApis,
            Map<Long, Set<Long>> verifiedDirectGrantsByRole
    ) {
    }

    /**
     * 溯源树中的单个 UI 节点展示元数据。
     */
    record ProvenanceUiMeta(long id, Long parentId, String type, String code, String labelZh, String status) {
    }

    /** 获取 L3 全局协调悲观锁（{@code sys_grant_version(id=1) FOR UPDATE}）并推进协调版本号。 */
    long acquireGlobalCoordinationLock();

    /** 判断指定用户当前有效角色闭包是否持有内置 {@code SUPER_ADMIN}（无锁预检，供决定是否前置申请 L3 全局锁）。 */
    boolean doesUserCurrentlyHoldSuperAdmin(long userId);

    /** 对指定用户主键申请 L2 行级悲观写锁（{@code sys_user FOR UPDATE}），执行行级 HMAC 验签并返回用户快照。 */
    Optional<VerifiedUserRecord> lockAndVerifyUserById(long userId);

    /** 按角色主键升序依次对给定角色集合申请 L2 行级悲观写锁（{@code sys_role FOR UPDATE}），消除 {@code ROLE_HOLDER_COUNT} 名额竞争且防止死锁。 */
    void lockRolesInAscendingOrder(Collection<Long> roleIds);

    /** 查询跨全部启用系统当前生效的 {@code ROLE_HOLDER_COUNT} 约束所锁定的目标角色 ID 集合（按升序排列）。 */
    Set<Long> loadActiveRoleHolderCountTargetRoleIds();

    /** 读取非删除态用户并执行行级 HMAC 验签（只读无锁）。 */
    Optional<VerifiedUserRecord> findVerifiedUserById(long userId);

    /** 判断登录用户名是否已存在。 */
    boolean existsUserByUsername(String username);

    /** 读取并逐行执行 HMAC 验签后返回指定用户的全部直接角色关系。 */
    List<VerifiedUserRoleGrant> loadVerifiedUserDirectRoles(long userId);

    /** 查询按主键升序排列的全部全局角色摘要映射。 */
    Map<Long, RoleSummaryRecord> loadAllRolesMap();

    /** 读取全局启用态角色 ID 集合。 */
    Set<Long> loadEnabledRoleIds();

    /** 读取全局角色继承有向邻接表。 */
    Map<Long, Set<Long>> loadGlobalAdjacency();

    /** 加载全部启用业务系统的 UI 树与角色直接授权快照（供委派上界核验）。 */
    List<SystemUiGrantSnapshot> loadEnabledSystemUiGrantSnapshots();

    /** 加载经三表 HMAC 验签的全局静态合规评估快照。 */
    GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot();

    /** 组装单根组织部门树节点列表（使用数据库分组统计计数，避免全表加载用户）。 */
    List<DepartmentTreeNodeItem> assembleDepartmentTree(OperatorContext actor);

    /** 按主键查询部门记录。 */
    Optional<DepartmentRecord> findDepartmentById(long departmentId);

    /** 按唯一部门编码查询部门记录。 */
    Optional<DepartmentRecord> findDepartmentByCode(String code);

    /** 判断指定部门是否存在启用态直接子部门。 */
    boolean hasEnabledChildDepartments(long departmentId);

    /** 判断指定部门是否存在任何直接子部门（含停用态）。 */
    boolean hasAnyChildDepartments(long departmentId);

    /** 判断指定部门是否存在任何现存或历史逻辑删除用户。 */
    boolean hasAnyUsersInDepartment(long departmentId);

    /** 插入新启用子部门、生成物化路径 {@code parentPath + id + "/"} 并在提交后淘汰部门分页缓存。 */
    DepartmentRecord insertSubDepartment(long parentId, String parentPath, String code, String name);

    /** 更新部门名称并在提交后淘汰部门与部门用户缓存。 */
    void updateDepartmentName(long departmentId, String newName);

    /** 将部门状态设为 {@code ENABLED} 并在提交后淘汰部门与部门用户缓存。 */
    void markDepartmentEnabled(long departmentId);

    /** 将部门状态设为 {@code DISABLED} 并在提交后淘汰部门与部门用户缓存。 */
    void markDepartmentDisabled(long departmentId);

    /** 物理删除已停用空叶部门及其准入白名单并在提交后淘汰部门分页缓存。 */
    void deleteEmptyDepartment(long departmentId);

    /** 查询指定部门当前配置的准入角色 ID 集合（按升序排列）。 */
    Set<Long> loadDepartmentAllowedRoleIds(long departmentId);

    /** 计算部门准入角色白名单变更的只读影响预览（含将被回收角色的成员明细）。 */
    DepartmentAllowedRolesPreviewResult computeAllowedRolesPreview(DepartmentRecord dept, Set<Long> targetRoleIds);

    /** 整组替换部门准入角色白名单，联动回收本部门成员被移出白名单的直接角色、重签用户行并撤销受影响成员活跃会话。 */
    int replaceAllowedRolesAndRevokeRemovedFromMembers(long departmentId, Set<Long> requestedRoleIds, Set<Long> removedRoleIds);

    /** 执行数据库下推过滤与分页检索管辖子树内用户列表，对当前页执行 HMAC 验签与 AES 解密脱敏。 */
    UserPageResult searchScopedUsers(OperatorContext actor, ScopedUserSearchSpec spec);

    /** 组装单个已验签用户的完整管理详情视图。 */
    UserAdminItem assembleUserDetail(OperatorContext actor, VerifiedUserRecord user, DepartmentRecord dept);

    /** 持久化新建的加密签名用户并在提交后淘汰部门用户缓存。 */
    long insertEncryptedSignedUser(NewEncryptedUserSpec spec);

    /** 更新用户加密个人资料（不重置密码）、重签用户行并在提交后精确淘汰该用户缓存。 */
    void saveUpdatedUserProfile(UpdateUserProfileSpec spec);

    /** 更新用户加密个人资料并重置密码、递增 {@code tokenVersion}、撤销活跃会话并在提交后精确淘汰缓存。 */
    void saveUpdatedUserWithPasswordReset(UpdateUserWithPasswordResetSpec spec);

    /** 将用户账号恢复为活跃态、清零锁定计数、重签用户行并在提交后精确淘汰缓存。 */
    void markUserEnabledAndUnlocked(long userId);

    /** 将用户账号设为停用态、递增 {@code tokenVersion}、重签用户行、撤销活跃会话并在提交后精确淘汰缓存。 */
    void markUserDisabledAndRevokeSessions(long userId);

    /** 逻辑删除用户账号：清空直接角色、置为 {@code DELETED}、推进版本重签、撤销活跃会话并在提交后精确淘汰缓存。 */
    void markUserDeletedAndClearRoles(long userId);

    /** 跨部门调动用户：清空原部门直接角色、更新部门归属、推进 {@code tokenVersion}/{@code userRoleVersion} 重签并撤销旧会话。 */
    void moveUserToDepartmentAndClearRoles(long userId, long targetDepartmentId);

    /** 原子替换用户的直接角色集合（保留既有角色的原始指派人与指派时间，新角色写入当前操作者签名，推进 {@code userRoleVersion}）。 */
    void replaceUserDirectRoleRowsWithoutRevokingSessions(
            long userId,
            long operatorUserId,
            List<VerifiedUserRoleGrant> existingRows,
            Set<Long> targetRoleIds,
            Instant assignedAt);

    /** 原子替换用户的直接角色集合（含角色缩减：同步推进 {@code userRoleVersion} 与 {@code tokenVersion} 并撤销用户活跃会话）。 */
    void replaceUserDirectRoleRowsAndRevokeSessions(
            long userId,
            long operatorUserId,
            List<VerifiedUserRoleGrant> existingRows,
            Set<Long> targetRoleIds,
            Instant assignedAt);

    /** 加载指定系统用于多路径权限溯源的完整资源与经 HMAC 验签角色授权快照。 */
    Optional<ProvenanceSystemSnapshot> loadProvenanceSystemSnapshot(String systemCode);
}
