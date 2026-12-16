package com.xmu.rbac3.service.port.governance;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ActivatableRoleItem;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.DynamicConstraintHint;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 权限中心管理控制台统一治理入站用例契约（{@code ID-01}、{@code ID-04}..{@code ID-06}、{@code ORG-01}..{@code ORG-04}、
 * {@code RES-01}、{@code RES-02}、{@code ROLE-01}、{@code ROLE-05}、{@code CON-02}）。
 *
 * <p>严格遵守审查红线 1 与红线 6：
 * <ul>
 *   <li>本接口位于 {@code service.port.governance}，保持 100% 纯 JDK 契约（零 Spring/Jakarta 注解或传输层状态码耦合）；</li>
 *   <li>启用/停用、指派/撤销、预览/同步等业务动作全部拆分为语义单一的动宾方法，零 {@code boolean} 控制耦合参数。</li>
 * </ul>
 */
public interface AdminGovernanceUseCase {

    /**
     * 新建或重置用户密码时的首次登录改密策略枚举。
     */
    enum PasswordChangePolicy {
        MUST_CHANGE_ON_NEXT_LOGIN,
        NO_FORCED_CHANGE
    }

    /**
     * 登记后端 API 操作时的初始启用状态枚举。
     */
    enum ApiInitialState {
        ENABLED,
        DISABLED
    }

    /**
     * 组织部门子树检索范围枚举。
     */
    enum DepartmentScopeMode {
        INCLUDE_SUBTREE,
        EXACT_DEPARTMENT
    }

    /**
     * 经继承获得的只读角色视图（标明由哪些已激活直接角色继承而来）。
     */
    record InheritedRoleItem(
            long id,
            String code,
            String name,
            List<String> sourceDirectRoleCodes
    ) {
    }

    /**
     * 权限中心界面资源导航节点视图。
     */
    record SessionUiNodeItem(
            long id,
            Long parentId,
            String type,
            String code,
            String labelZh,
            String frontendPath,
            String status,
            boolean effective
    ) {
    }

    /**
     * 当前已认证管理端会话的完整个人档案、角色状态与界面导航权限快照。
     */
    record CurrentSessionProfileResult(
            long userId,
            String subject,
            String username,
            String name,
            String no,
            String maskedPhone,
            long departmentId,
            String departmentCode,
            String departmentName,
            String departmentPath,
            boolean mustChangePassword,
            String systemCode,
            long sessionId,
            long sessionVersion,
            boolean conflict,
            List<String> conflictReasons,
            List<ActivatableRoleItem> activatableRoles,
            List<Long> activeRoleIds,
            List<InheritedRoleItem> inheritedRoles,
            List<String> effectiveRoleCodes,
            List<DynamicConstraintHint> dynamicConstraints,
            List<String> effectiveUiCodes,
            List<String> effectiveApiOperationIds,
            List<SessionUiNodeItem> centerUiTree
    ) {
    }

    /**
     * 已登记业务系统摘要与统计视图。
     */
    record SystemSummaryItem(
            long id,
            String code,
            String name,
            String status,
            long systemGrantVersion,
            long version,
            int uiResourceCount,
            int apiOperationCount,
            int constraintRuleCount,
            Map<String, Boolean> switches
    ) {
    }

    /**
     * 新建业务系统命令。
     */
    record CreateSystemCommand(String code, String name) {
    }

    /**
     * 更新业务系统基础资料命令。
     */
    record UpdateSystemCommand(long systemId, String name, long expectedVersion) {
    }

    /**
     * 关联在 UI 权限节点上的后端 API 摘要项。
     */
    record BoundApiSummaryItem(
            long id,
            String operationId,
            String method,
            String pathTemplate,
            String accessPolicy,
            boolean enabled
    ) {
    }

    /**
     * 业务系统权限目录树节点完整管理视图。
     */
    record UiResourceCatalogItem(
            long id,
            Long parentId,
            String type,
            String code,
            String frontendName,
            String labelZh,
            String frontendPath,
            String descriptionZh,
            String status,
            boolean ancestorDisabled,
            boolean protectedCore,
            long version,
            List<BoundApiSummaryItem> boundApis
    ) {
    }

    /**
     * 业务系统已登记后端 API 操作与关联界面节点视图。
     */
    record ApiOperationCatalogItem(
            long id,
            String operationId,
            String method,
            String pathTemplate,
            String accessPolicy,
            boolean enabled,
            boolean protectedCore,
            long version,
            boolean mappingApplicable,
            List<Long> boundUiResourceIds,
            List<String> boundUiCodes
    ) {
    }

    /**
     * 单业务系统的完整 UI 权限树与后端 API 映射目录视图。
     */
    record SystemResourceCatalogResult(
            long systemId,
            String systemCode,
            String systemName,
            String systemStatus,
            long systemGrantVersion,
            List<UiResourceCatalogItem> uiNodes,
            List<ApiOperationCatalogItem> apiOperations
    ) {
    }

    /**
     * 新建 UI 权限树节点命令。
     */
    record CreateUiResourceCommand(
            String systemCode,
            Long parentId,
            String type,
            String code,
            String frontendName,
            String labelZh,
            String frontendPath,
            String descriptionZh
    ) {
    }

    /**
     * 更新 UI 权限树节点命令。
     */
    record UpdateUiResourceCommand(
            long resourceId,
            Long parentId,
            String type,
            String frontendName,
            String labelZh,
            String frontendPath,
            String descriptionZh,
            long expectedVersion
    ) {
    }

    /**
     * 新建后端 API 操作并同步关联界面权限节点的统一命令。
     */
    record CreateApiOperationCommand(
            String systemCode,
            String operationId,
            String method,
            String pathTemplate,
            String accessPolicy,
            ApiInitialState initialState,
            Set<Long> boundUiResourceIds
    ) {
    }

    /**
     * 更新后端 API 操作并同步更新界面权限节点绑定的统一命令。
     */
    record UpdateApiOperationCommand(
            long apiId,
            String method,
            String pathTemplate,
            String accessPolicy,
            Set<Long> boundUiResourceIds,
            long expectedVersion
    ) {
    }

    /**
     * 清单导入中的单条 UI 资源声明项。
     */
    record ManifestUiItem(
            String code,
            String parentCode,
            String type,
            String labelZh,
            String frontendName,
            String frontendPath,
            String descriptionZh,
            String status
    ) {
    }

    /**
     * 清单导入中的单条 API 操作与关联 UI 编码声明项。
     */
    record ManifestApiItem(
            String operationId,
            String method,
            String pathTemplate,
            String accessPolicy,
            String status,
            List<String> boundUiCodes
    ) {
    }

    /**
     * 业务系统权限与接口清单同步命令。
     */
    record SystemManifestCommand(
            String systemCode,
            List<ManifestUiItem> uiResources,
            List<ManifestApiItem> apiOperations
    ) {
    }

    /**
     * 清单校验中的逐项冲突或非法条目详情。
     */
    record ManifestValidationIssue(String itemType, String identifier, String reasonZh) {
    }

    /**
     * 清单导入差异预览与冲突核验结果。
     */
    record ManifestPreviewResult(
            String systemCode,
            boolean valid,
            List<String> addedUiCodes,
            List<String> updatedUiCodes,
            List<String> unchangedUiCodes,
            List<String> untouchedExistingUiCodes,
            List<String> addedApiOperationIds,
            List<String> updatedApiOperationIds,
            int totalDeclaredMappings,
            List<ManifestValidationIssue> issues
    ) {
    }

    /**
     * 角色简要引用项。
     */
    record SimpleRoleRef(long id, String code, String name, String status) {
    }

    /**
     * 组织部门树节点与准入角色管理视图。
     */
    record DepartmentTreeNodeItem(
            long id,
            Long parentId,
            String code,
            String name,
            String path,
            String status,
            long version,
            int childCount,
            int enabledChildCount,
            int activeUserCount,
            int totalUserCount,
            boolean withinOperatorScope,
            List<SimpleRoleRef> allowedRoles
    ) {
    }

    /**
     * 新建子部门命令。
     */
    record CreateDepartmentCommand(long parentId, String code, String name) {
    }

    /**
     * 修改部门名称命令。
     */
    record UpdateDepartmentCommand(long departmentId, String name, long expectedVersion) {
    }

    /**
     * 部门准入白名单变更受影响成员项。
     */
    record AffectedDepartmentMemberItem(
            long userId,
            String username,
            String name,
            List<String> revokedRoleCodes
    ) {
    }

    /**
     * 部门准入角色白名单变更影响预览结果。
     */
    record DepartmentAllowedRolesPreviewResult(
            long departmentId,
            String departmentName,
            List<SimpleRoleRef> addedRoles,
            List<SimpleRoleRef> removedRoles,
            List<AffectedDepartmentMemberItem> affectedMembers
    ) {
    }

    /**
     * 用户列表与详情管理视图。
     */
    record UserAdminItem(
            long id,
            String subject,
            String username,
            String name,
            String no,
            String maskedPhone,
            long departmentId,
            String departmentCode,
            String departmentName,
            String departmentPath,
            String status,
            boolean mustChangePassword,
            int failedLoginCount,
            Instant lockedUntil,
            long version,
            Instant createdAt,
            boolean withinOperatorScope,
            List<SimpleRoleRef> directRoles,
            List<SimpleRoleRef> departmentAllowedRoles
    ) {
    }

    /**
     * 用户检索查询条件。
     */
    record UserSearchQuery(
            String keyword,
            Long departmentId,
            DepartmentScopeMode scopeMode,
            String status,
            int page,
            int pageSize
    ) {
    }

    /**
     * 用户分页检索结果。
     */
    record UserPageResult(long total, int page, int pageSize, List<UserAdminItem> items) {
    }

    /**
     * 新建用户命令。
     */
    record CreateUserCommand(
            String username,
            String initialPassword,
            String name,
            String no,
            String phone,
            long departmentId,
            PasswordChangePolicy passwordPolicy
    ) {
    }

    /**
     * 编辑用户档案与可选重置密码命令。
     */
    record UpdateUserCommand(
            long userId,
            String name,
            String no,
            String phone,
            String resetPassword,
            PasswordChangePolicy passwordPolicy,
            long expectedVersion
    ) {
    }

    /**
     * 单条继承路径及其有效/断路状态说明。
     */
    record ProvenancePathItem(
            List<String> roleCodes,
            boolean effective,
            String brokenReasonZh
    ) {
    }

    /**
     * 角色或用户在单系统下的单个界面节点扩展溯源与关联 API 详情。
     */
    record NodeProvenanceDetailItem(
            long uiResourceId,
            Long parentId,
            String type,
            String code,
            String labelZh,
            String status,
            boolean ancestorDisabled,
            boolean directlyGranted,
            boolean effectivelyGranted,
            List<ProvenancePathItem> paths,
            List<BoundApiSummaryItem> boundApis
    ) {
    }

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
     * 用户在指定业务系统的多路径有效权限汇总结果（{@code ROLE-05}）。
     */
    record UserEffectivePermissionsResult(
            long userId,
            String username,
            String name,
            String systemCode,
            List<SimpleRoleRef> directRoles,
            List<SimpleRoleRef> effectiveRoles,
            List<NodeProvenanceDetailItem> uiNodes,
            List<BoundApiSummaryItem> derivedApis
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

    /** 读取当前已登录管理端用户的会话个人档案、可激活直接角色、继承只读角色与导航树快照。 */
    CurrentSessionProfileResult getCurrentSessionProfile();

    /** 查询全部已登记业务系统及其六类约束总开关与资源统计摘要。 */
    List<SystemSummaryItem> listSystems();

    /** 新建接入业务系统并自动初始化顶层 {@code LOGIN} 入口与六类默认开启的约束开关。 */
    SystemSummaryItem createSystem(CreateSystemCommand command);

    /** 修改已登记业务系统的中文名称。 */
    SystemSummaryItem updateSystem(UpdateSystemCommand command);

    /** 启用已停用的业务系统。 */
    SystemSummaryItem enableSystem(long systemId, long expectedVersion);

    /** 停用非核心业务系统（阻断该系统的新登录与存量会话访问；核心 {@code rbac-center} 禁止停用）。 */
    SystemSummaryItem disableSystem(long systemId, long expectedVersion);

    /** 查询指定业务系统的完整 UI 权限目录树与后端 API 映射目录。 */
    SystemResourceCatalogResult getSystemResourceCatalog(String systemCode);

    /** 在指定业务系统下新建目录、菜单或按钮节点。 */
    UiResourceCatalogItem createUiResource(CreateUiResourceCommand command);

    /** 更新现有 UI 权限树节点的父节点、类型或展示属性。 */
    UiResourceCatalogItem updateUiResource(UpdateUiResourceCommand command);

    /** 启用已停用的 UI 权限树节点。 */
    UiResourceCatalogItem enableUiResource(long resourceId, long expectedVersion);

    /** 停用现有 UI 权限树节点（级联阻断下级节点生效并守护最后可操作超级管理员）。 */
    UiResourceCatalogItem disableUiResource(long resourceId, long expectedVersion);

    /** 物理删除已停用、无下级子节点且无角色/约束引用的 UI 权限节点。 */
    void deleteUiResource(long resourceId);

    /** 整组替换单个可授权界面节点（{@code MENU}/{@code BUTTON}）关联的同系统受保护 API 操作集合。 */
    UiResourceCatalogItem replaceUiResourceApiMappings(long resourceId, Set<Long> apiOperationIds);

    /** 在同一事务内登记后端 API 操作并完成与同系统界面权限节点的关联校验与绑定。 */
    ApiOperationCatalogItem createApiOperation(CreateApiOperationCommand command);

    /** 在同一事务内更新后端 API 操作属性及其关联的同系统界面权限节点集合。 */
    ApiOperationCatalogItem updateApiOperation(UpdateApiOperationCommand command);

    /** 启用后端 API 操作（若为 {@code PROTECTED} 策略则必须至少关联一个同系统可授权界面节点）。 */
    ApiOperationCatalogItem enableApiOperation(long apiId, long expectedVersion);

    /** 停用后端 API 操作（守护核心自举路由与最后可操作超级管理员）。 */
    ApiOperationCatalogItem disableApiOperation(long apiId, long expectedVersion);

    /** 物理删除已停用且非核心保护的后端 API 操作登记及其映射记录。 */
    void deleteApiOperation(long apiId);

    /** 只读预演系统资源与接口映射清单导入，输出增改差异与逐条校验冲突（零写库副作用）。 */
    ManifestPreviewResult previewSystemManifest(SystemManifestCommand command);

    /** 单事务原子同步系统资源与接口映射清单，存在任一冲突条目时整体回滚并返回逐项错误原因。 */
    SystemResourceCatalogResult syncSystemManifest(SystemManifestCommand command);

    /** 查询单根组织部门树、各部门人员计数、当前操作者管辖范围标记及准入角色白名单。 */
    List<DepartmentTreeNodeItem> getDepartmentTree();

    /** 在管辖范围内处于启用状态的父部门下新建子部门并生成物化路径。 */
    DepartmentTreeNodeItem createDepartment(CreateDepartmentCommand command);

    /** 修改管辖范围内指定部门的中文名称。 */
    DepartmentTreeNodeItem updateDepartment(UpdateDepartmentCommand command);

    /** 启用已停用部门（要求直接父部门处于启用态）。 */
    DepartmentTreeNodeItem enableDepartment(long departmentId, long expectedVersion);

    /** 停用无启用子部门的叶部门（禁止停用根部门）。 */
    DepartmentTreeNodeItem disableDepartment(long departmentId, long expectedVersion);

    /** 物理删除已停用、无子部门且无任何现存或历史逻辑删除用户的空叶部门。 */
    void deleteDepartment(long departmentId);

    /** 只读预览更新指定部门准入角色白名单将新增/移除的角色及将被联动回收直接角色的本部门成员清单。 */
    DepartmentAllowedRolesPreviewResult previewDepartmentAllowedRoles(long departmentId, Set<Long> roleIds);

    /** 整组替换指定部门的准入角色白名单，并同事务联动回收被移出白名单的角色指派。 */
    DepartmentTreeNodeItem replaceDepartmentAllowedRoles(long departmentId, Set<Long> roleIds);

    /** 在管辖部门子树内按姓名、学工号、用户名、部门与状态分页检索用户列表。 */
    UserPageResult searchUsers(UserSearchQuery query);

    /** 查询管辖范围内单个用户的详细档案、直接角色与当前部门准入角色清单。 */
    UserAdminItem getUserDetail(long userId);

    /** 在管辖范围内启用部门下新建加密签名完备的用户账号。 */
    UserAdminItem createUser(CreateUserCommand command);

    /** 更新管辖范围内用户的加密个人资料及可选重置密码。 */
    UserAdminItem updateUser(UpdateUserCommand command);

    /** 恢复已停用或已锁定的用户账号为活跃态并清零连续失败计数。 */
    UserAdminItem enableUser(long userId, long expectedVersion);

    /** 停用用户账号并立即作废其名下全部活跃会话与历史令牌（守护最后可操作超级管理员）。 */
    UserAdminItem disableUser(long userId, long expectedVersion);

    /** 逻辑删除用户账号，清空其直接角色、作废全部会话令牌并保留主体标识供历史审计追溯。 */
    void deleteUser(long userId);

    /** 跨部门调动用户至新启用部门，清空原部门直接角色并作废全部旧会话与旧令牌。 */
    UserAdminItem moveUserDepartment(long userId, long targetDepartmentId, long expectedVersion);

    /** 为管辖范围内活跃用户单条新增一个直接角色指派。 */
    UserAdminItem assignUserDirectRole(long userId, long roleId);

    /** 单条撤销管辖范围内用户的指定直接角色指派。 */
    UserAdminItem revokeUserDirectRole(long userId, long roleId);

    /** 成套原子替换管辖范围内用户的全部直接角色集合（支持静态共现角色组成套指派或撤销）。 */
    UserAdminItem replaceUserDirectRoles(long userId, Set<Long> roleIds);

    /** 查询管辖范围内指定用户在目标业务系统的有效角色闭包、多路径（含断路）有效界面权限与推导接口集合（{@code ROLE-05}）。 */
    UserEffectivePermissionsResult getUserEffectivePermissions(long userId, String systemCode);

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
