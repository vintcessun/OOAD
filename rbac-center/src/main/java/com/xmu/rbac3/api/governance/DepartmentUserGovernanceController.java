package com.xmu.rbac3.api.governance;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.xmu.rbac3.api.common.AdminEnvelope;
import com.xmu.rbac3.api.governance.SystemResourceGovernanceController.ChangeEnableStatusDto;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.CreateDepartmentCommand;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.CreateUserCommand;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.DepartmentAllowedRolesPreviewResult;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.DepartmentScopeMode;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.DepartmentTreeNodeItem;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.PasswordChangePolicy;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.ResetUserPasswordCommand;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UpdateDepartmentCommand;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UpdateUserCommand;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UserAdminItem;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UserEffectivePermissionsResult;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UserPageResult;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UserSearchQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 单根组织部门树、部门角色准入、加密用户维护与用户直接角色指派 HTTP 入口控制器。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class DepartmentUserGovernanceController {

    private final DepartmentUserGovernanceUseCase departmentUserUseCase;

    /**
     * 装配组织部门与用户治理入站用例契约。
     *
     * <p>职责：聚焦部门树、角色准入与用户档案/赋权 REST 入口协议绑定，不耦合系统清单或约束编辑。
     * <p>GRASP：控制器（Controller）与高内聚（High Cohesion）。
     *
     * @param departmentUserUseCase 部门与用户治理用例契约
     */
    public DepartmentUserGovernanceController(DepartmentUserGovernanceUseCase departmentUserUseCase) {
        this.departmentUserUseCase = departmentUserUseCase;
    }

    /** 用户账号活跃/停用目标状态强类型枚举。 */
    public enum UserTargetStatus {
        ACTIVE,
        DISABLED
    }

    /** 切换用户活跃/停用状态请求 DTO。 */
    public record ChangeUserStatusDto(@NotNull UserTargetStatus status, @PositiveOrZero long version) {
    }

    /** 新建子部门请求 DTO。 */
    @CopyTo(CreateDepartmentCommand.class)
    public record CreateDepartmentDto(@Positive long parentId, @NotBlank String code, @NotBlank String name) {
    }

    /** 修改部门名称请求 DTO。 */
    public record UpdateDepartmentDto(@NotBlank String name, @PositiveOrZero long version) {
    }

    /** 部门准入或用户直接角色 ID 集合请求 DTO。 */
    public record RoleIdSetDto(@NotNull Set<Long> roleIds) {
    }

    /** 单条新增用户角色请求 DTO。 */
    public record SingleRoleAssignDto(@Positive long roleId) {
    }

    /** 新建用户账号请求 DTO。 */
    public record CreateUserDto(
            @NotBlank String username,
            @NotBlank String initialPassword,
            @NotBlank String name,
            String no,
            String phone,
            @Positive long departmentId,
            Boolean mustChangePassword
    ) {
    }

    /** 仅对这两种写请求严格校验字段，避免旧客户端把部分写入误认为全部成功。 */
    private interface UserWriteRequest {
        /** GRASP 保护变化。绑定时拒绝混传的字段，不向业务层传递无关数据。 */
        @JsonAnySetter
        default void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("用户写请求包含未声明的字段");
        }
    }

    /** 编辑用户档案请求 DTO。 */
    public record UpdateUserDto(
            @NotBlank String name,
            String no,
            String phone,
            @NotNull @PositiveOrZero Long version
    ) implements UserWriteRequest {
    }

    /** 管理员重置用户密码请求 DTO。 */
    public record ResetUserPasswordDto(
            @NotBlank String newPassword,
            Boolean mustChangePassword,
            @NotNull @PositiveOrZero Long version
    ) implements UserWriteRequest {
    }

    /** 跨部门调动用户请求 DTO。 */
    public record MoveUserDepartmentDto(@Positive long targetDepartmentId, @PositiveOrZero long version) {
    }

    /** 查询单根组织部门树与各部门准入角色白名单。 */
    @GetMapping("/departments/tree")
    public AdminEnvelope<List<DepartmentTreeNodeItem>> getDepartmentTree() {
        return AdminEnvelope.of(departmentUserUseCase.getDepartmentTree());
    }

    /** 在管辖范围内启用父部门下新建子部门。 */
    @PostMapping("/departments")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<DepartmentTreeNodeItem> createDepartment(@Valid @RequestBody CreateDepartmentDto dto) {
        CreateDepartmentCommand cmd = CloneFactory.copy(new CreateDepartmentCommand(0L, "", ""), dto);
        return AdminEnvelope.of(departmentUserUseCase.createDepartment(cmd));
    }

    /** 修改管辖范围内指定部门的名称。 */
    @PutMapping("/departments/{departmentId}")
    public AdminEnvelope<DepartmentTreeNodeItem> updateDepartment(
            @PathVariable long departmentId,
            @Valid @RequestBody UpdateDepartmentDto dto) {
        return AdminEnvelope.of(departmentUserUseCase.updateDepartment(
                new UpdateDepartmentCommand(departmentId, dto.name(), dto.version())));
    }

    /** 切换管辖范围内叶部门的启用或停用状态。 */
    @PutMapping("/departments/{departmentId}/status")
    public AdminEnvelope<DepartmentTreeNodeItem> changeDepartmentStatus(
            @PathVariable long departmentId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(departmentUserUseCase.enableDepartment(departmentId, dto.version()));
            case DISABLED -> AdminEnvelope.of(departmentUserUseCase.disableDepartment(departmentId, dto.version()));
        };
    }

    /** 物理删除已停用空叶部门。 */
    @DeleteMapping("/departments/{departmentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDepartment(@PathVariable long departmentId) {
        departmentUserUseCase.deleteDepartment(departmentId);
    }

    /** 只读预览部门准入角色白名单变更将影响的本部门成员角色回收明细。 */
    @PostMapping("/departments/{departmentId}/allowed-roles/preview")
    public AdminEnvelope<DepartmentAllowedRolesPreviewResult> previewDepartmentAllowedRoles(
            @PathVariable long departmentId,
            @Valid @RequestBody RoleIdSetDto dto) {
        return AdminEnvelope.of(departmentUserUseCase.previewDepartmentAllowedRoles(departmentId, dto.roleIds()));
    }

    /** 整组替换部门准入角色白名单并联动回收移除角色的直接指派。 */
    @PutMapping("/departments/{departmentId}/allowed-roles")
    public AdminEnvelope<DepartmentTreeNodeItem> replaceDepartmentAllowedRoles(
            @PathVariable long departmentId,
            @Valid @RequestBody RoleIdSetDto dto) {
        return AdminEnvelope.of(departmentUserUseCase.replaceDepartmentAllowedRoles(departmentId, dto.roleIds()));
    }

    /** 在管辖部门子树内分页检索用户列表。 */
    @GetMapping("/users")
    public AdminEnvelope<UserPageResult> searchUsers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(defaultValue = "true") boolean includeSubtree,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        DepartmentScopeMode mode = includeSubtree ? DepartmentScopeMode.INCLUDE_SUBTREE : DepartmentScopeMode.EXACT_DEPARTMENT;
        return AdminEnvelope.of(departmentUserUseCase.searchUsers(
                new UserSearchQuery(keyword, departmentId, mode, status, page, pageSize)));
    }

    /** 查询管辖范围内单个用户的详细档案与角色信息。 */
    @GetMapping("/users/{userId}")
    public AdminEnvelope<UserAdminItem> getUserDetail(@PathVariable long userId) {
        return AdminEnvelope.of(departmentUserUseCase.getUserDetail(userId));
    }

    /** 在管辖范围内启用部门下新建加密签名用户账号。 */
    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<UserAdminItem> createUser(@Valid @RequestBody CreateUserDto dto) {
        PasswordChangePolicy policy = Boolean.FALSE.equals(dto.mustChangePassword())
                ? PasswordChangePolicy.NO_FORCED_CHANGE
                : PasswordChangePolicy.MUST_CHANGE_ON_NEXT_LOGIN;
        return AdminEnvelope.of(departmentUserUseCase.createUser(new CreateUserCommand(
                dto.username(), dto.initialPassword(), dto.name(), dto.no(), dto.phone(), dto.departmentId(), policy)));
    }

    /** GRASP 控制器。将路径与资料字段组装为档案命令，管辖权交由用例校验。 */
    @PutMapping("/users/{userId}")
    public AdminEnvelope<UserAdminItem> updateUser(
            @PathVariable long userId,
            @Valid @RequestBody UpdateUserDto dto) {
        return AdminEnvelope.of(departmentUserUseCase.updateUser(new UpdateUserCommand(
                userId, dto.name(), dto.no(), dto.phone(), dto.version())));
    }

    /** GRASP 控制器。把重置请求转为独立命令，未指定策略时要求下次登录改密。 */
    @PutMapping("/users/{userId}/password")
    public AdminEnvelope<UserAdminItem> resetUserPassword(
            @PathVariable long userId,
            @Valid @RequestBody ResetUserPasswordDto dto) {
        PasswordChangePolicy policy = Boolean.FALSE.equals(dto.mustChangePassword())
                ? PasswordChangePolicy.NO_FORCED_CHANGE
                : PasswordChangePolicy.MUST_CHANGE_ON_NEXT_LOGIN;
        return AdminEnvelope.of(departmentUserUseCase.resetUserPassword(new ResetUserPasswordCommand(
                userId, dto.newPassword(), policy, dto.version())));
    }

    /** 切换用户账号的活跃（启用/解锁）或停用状态。 */
    @PutMapping("/users/{userId}/status")
    public AdminEnvelope<UserAdminItem> changeUserStatus(
            @PathVariable long userId,
            @Valid @RequestBody ChangeUserStatusDto dto) {
        return switch (dto.status()) {
            case ACTIVE -> AdminEnvelope.of(departmentUserUseCase.enableUser(userId, dto.version()));
            case DISABLED -> AdminEnvelope.of(departmentUserUseCase.disableUser(userId, dto.version()));
        };
    }

    /** 逻辑删除用户账号并清空直接角色与活跃会话。 */
    @DeleteMapping("/users/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteUser(@PathVariable long userId) {
        departmentUserUseCase.deleteUser(userId);
    }

    /** 跨部门调动用户并清理原部门直接角色与旧会话。 */
    @PutMapping("/users/{userId}/department")
    public AdminEnvelope<UserAdminItem> moveUserDepartment(
            @PathVariable long userId,
            @Valid @RequestBody MoveUserDepartmentDto dto) {
        return AdminEnvelope.of(departmentUserUseCase.moveUserDepartment(userId, dto.targetDepartmentId(), dto.version()));
    }

    /** 单条新增用户直接角色指派。 */
    @PostMapping("/users/{userId}/roles")
    public AdminEnvelope<UserAdminItem> assignUserDirectRole(
            @PathVariable long userId,
            @Valid @RequestBody SingleRoleAssignDto dto) {
        return AdminEnvelope.of(departmentUserUseCase.assignUserDirectRole(userId, dto.roleId()));
    }

    /** 单条撤销用户直接角色指派。 */
    @DeleteMapping("/users/{userId}/roles/{roleId}")
    public AdminEnvelope<UserAdminItem> revokeUserDirectRole(
            @PathVariable long userId,
            @PathVariable long roleId) {
        return AdminEnvelope.of(departmentUserUseCase.revokeUserDirectRole(userId, roleId));
    }

    /** 成套原子替换用户的全部直接角色集合。 */
    @PutMapping("/users/{userId}/roles")
    public AdminEnvelope<UserAdminItem> replaceUserDirectRoles(
            @PathVariable long userId,
            @Valid @RequestBody RoleIdSetDto dto) {
        return AdminEnvelope.of(departmentUserUseCase.replaceUserDirectRoles(userId, dto.roleIds()));
    }

    /** 查询指定用户在目标业务系统的多路径有效权限与推导接口（{@code ROLE-05}）。 */
    @GetMapping("/users/{userId}/effective-permissions/{systemCode}")
    public AdminEnvelope<UserEffectivePermissionsResult> getUserEffectivePermissions(
            @PathVariable long userId,
            @PathVariable String systemCode) {
        return AdminEnvelope.of(departmentUserUseCase.getUserEffectivePermissions(userId, systemCode));
    }
}
