package com.xmu.rbac3.service.port.governance;

import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.BoundApiSummaryItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.NodeProvenanceDetailItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.SimpleRoleRef;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 单根组织部门树、部门角色准入白名单、加密用户生命周期与用户直接角色指派入站用例契约
 * （{@code ORG-01}..{@code ORG-04}、{@code ID-04}..{@code ID-06}、{@code ROLE-05}）。
 *
 * <p>严格遵守接口隔离原则（ISP）、红线 1（零布尔控制耦合）与红线 6（100% 纯 JDK 契约）。
 */
public interface DepartmentUserGovernanceUseCase {

    /**
     * 新建或重置用户密码时的首次登录改密策略枚举。
     */
    enum PasswordChangePolicy {
        MUST_CHANGE_ON_NEXT_LOGIN,
        NO_FORCED_CHANGE
    }

    /**
     * 组织部门子树检索范围枚举。
     */
    enum DepartmentScopeMode {
        INCLUDE_SUBTREE,
        EXACT_DEPARTMENT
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
     * 编辑用户档案命令。
     */
    record UpdateUserCommand(
            long userId,
            String name,
            String no,
            String phone,
            long expectedVersion
    ) {
    }

    /** 管理员重置用户密码命令。 */
    record ResetUserPasswordCommand(
            long userId,
            String newPassword,
            PasswordChangePolicy passwordPolicy,
            long expectedVersion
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

    /** 更新管辖范围内用户的加密个人资料，保留密码策略与会话。 */
    UserAdminItem updateUser(UpdateUserCommand command);

    /** 管理员重置管辖范围内用户的密码，设置下次登录改密策略并撤销旧会话。 */
    UserAdminItem resetUserPassword(ResetUserPasswordCommand command);

    /** 恢复已停用或已锁定的用户账号为活跃态并清零连续失败计数。 */
    UserAdminItem enableUser(long userId, long expectedVersion);

    /** 停用用户账号并立即作废其名下全部活跃会话与历史令牌（守护最后可操作超级管理员）。 */
    UserAdminItem disableUser(long userId, long expectedVersion);

    /** 逻辑删除用户账号，清空其直接角色、作废全部会话令牌并保留主体标识供历史审计追溯。 */
    void deleteUser(long userId);

    /** 跨部门调动用户至新启用部门，清空原部门直接角色并作废全部旧会话与旧令牌。 */
    UserAdminItem moveUserDepartment(long userId, long targetDepartmentId, long expectedVersion);

    /** 为管辖范围内活跃用户单条新增一个直接角色指派（采用细粒度 L2 用户锁 + 命中人数约束的角色升序行锁，不阻塞其他用户普通赋权）。 */
    UserAdminItem assignUserDirectRole(long userId, long roleId);

    /** 单条撤销管辖范围内用户的指定直接角色指派。 */
    UserAdminItem revokeUserDirectRole(long userId, long roleId);

    /** 成套原子替换管辖范围内用户的全部直接角色集合（支持静态共现角色组成套指派或撤销）。 */
    UserAdminItem replaceUserDirectRoles(long userId, Set<Long> roleIds);

    /** 查询管辖范围内指定用户在目标业务系统的有效角色闭包、多路径（含断路）有效界面权限与推导接口集合（{@code ROLE-05}）。 */
    UserEffectivePermissionsResult getUserEffectivePermissions(long userId, String systemCode);
}
