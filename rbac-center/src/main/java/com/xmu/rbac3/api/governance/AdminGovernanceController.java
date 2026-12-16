package com.xmu.rbac3.api.governance;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.xmu.rbac3.api.common.AdminEnvelope;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.ApiInitialState;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.ApiOperationCatalogItem;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.CreateApiOperationCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.CreateDepartmentCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.CreateRoleCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.CreateSystemCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.CreateUiResourceCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.CreateUserCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.CurrentSessionProfileResult;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.DepartmentAllowedRolesPreviewResult;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.DepartmentScopeMode;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.DepartmentTreeNodeItem;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.ManifestApiItem;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.ManifestPreviewResult;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.ManifestUiItem;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.PasswordChangePolicy;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.RoleProvenanceDetailsResult;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.SystemManifestCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.SystemResourceCatalogResult;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.SystemSummaryItem;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UiResourceCatalogItem;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UpdateApiOperationCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UpdateConstraintCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UpdateDepartmentCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UpdateRoleCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UpdateSystemCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UpdateUiResourceCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UpdateUserCommand;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UserAdminItem;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UserEffectivePermissionsResult;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UserPageResult;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase.UserSearchQuery;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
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
 * 共享 HTTP 入口：权限中心管理工作台统一目录、组织用户、角色生命周期、约束编辑与清单治理 Controller。
 *
 * <p>仅依赖纯契约 {@link AdminGovernanceUseCase}，在 HTTP 协议边界将强类型请求 DTO 转换为语义单一的业务命令并统一封装 {@link AdminEnvelope}。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AdminGovernanceController {

    private final AdminGovernanceUseCase governanceUseCase;

    /**
     * 装配跨三套后端范式共享的管理端治理入站用例契约。
     *
     * <p>职责：接收并验证管理端 REST 请求，将其委派至 {@link AdminGovernanceUseCase}，零感知底层持久化与范式实现。
     * <p>GRASP：控制器（Controller）与低耦合（Low Coupling）。
     *
     * @param governanceUseCase 管理端治理用例契约
     */
    public AdminGovernanceController(AdminGovernanceUseCase governanceUseCase) {
        this.governanceUseCase = governanceUseCase;
    }

    /** 通用资源启用/停用目标状态强类型枚举。 */
    public enum TargetEnableStatus {
        ENABLED,
        DISABLED
    }

    /** 用户账号活跃/停用目标状态强类型枚举。 */
    public enum UserTargetStatus {
        ACTIVE,
        DISABLED
    }

    /** 新建业务系统请求 DTO。 */
    @CopyTo(CreateSystemCommand.class)
    public record CreateSystemDto(@NotBlank String code, @NotBlank String name) {
    }

    /** 更新业务系统名称请求 DTO。 */
    public record UpdateSystemDto(@NotBlank String name, @PositiveOrZero long version) {
    }

    /** 切换启用/停用状态请求 DTO。 */
    public record ChangeEnableStatusDto(@NotNull TargetEnableStatus status, @PositiveOrZero long version) {
    }

    /** 切换用户活跃/停用状态请求 DTO。 */
    public record ChangeUserStatusDto(@NotNull UserTargetStatus status, @PositiveOrZero long version) {
    }

    /** 新建 UI 权限树节点请求 DTO。 */
    public record CreateUiResourceDto(
            Long parentId,
            @NotBlank String type,
            @NotBlank String code,
            String frontendName,
            @NotBlank String labelZh,
            String frontendPath,
            String descriptionZh
    ) {
    }

    /** 更新 UI 权限树节点请求 DTO。 */
    public record UpdateUiResourceDto(
            Long parentId,
            @NotBlank String type,
            String frontendName,
            @NotBlank String labelZh,
            String frontendPath,
            String descriptionZh,
            @PositiveOrZero long version
    ) {
    }

    /** 整组替换 UI 节点关联的后端 API 操作请求 DTO。 */
    public record ReplaceUiApiMappingsDto(@NotNull Set<Long> apiOperationIds) {
    }

    /** 新建后端 API 操作并绑定界面节点请求 DTO。 */
    public record CreateApiOperationDto(
            @NotBlank String operationId,
            @NotBlank String method,
            @NotBlank String pathTemplate,
            @NotBlank String accessPolicy,
            TargetEnableStatus status,
            Set<Long> boundUiResourceIds
    ) {
    }

    /** 更新后端 API 操作并绑定界面节点请求 DTO。 */
    public record UpdateApiOperationDto(
            @NotBlank String method,
            @NotBlank String pathTemplate,
            @NotBlank String accessPolicy,
            Set<Long> boundUiResourceIds,
            @PositiveOrZero long version
    ) {
    }

    /** 系统资源与接口清单导入请求 DTO。 */
    public record SystemManifestDto(
            List<ManifestUiItem> uiResources,
            List<ManifestApiItem> apiOperations
    ) {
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

    /** 编辑用户档案请求 DTO。 */
    public record UpdateUserDto(
            @NotBlank String name,
            String no,
            String phone,
            String resetPassword,
            Boolean mustChangePassword,
            @PositiveOrZero long version
    ) {
    }

    /** 跨部门调动用户请求 DTO。 */
    public record MoveUserDepartmentDto(@Positive long targetDepartmentId, @PositiveOrZero long version) {
    }

    /** 新建全局角色请求 DTO。 */
    @CopyTo(CreateRoleCommand.class)
    public record CreateRoleDto(@NotBlank String code, @NotBlank String name, String description) {
    }

    /** 更新全局角色请求 DTO。 */
    public record UpdateRoleDto(@NotBlank String name, String description, @PositiveOrZero long version) {
    }

    /** 编辑现有 RBAC2 约束规则请求 DTO。 */
    public record UpdateConstraintDto(
            @NotBlank String name,
            String description,
            @NotBlank String dimension,
            @NotBlank String kind,
            @NotBlank String scope,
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
            @PositiveOrZero long version
    ) {
    }

    /**
     * 读取当前已登录管理端用户的会话个人档案、可激活直接角色、只读继承角色与导航树快照。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/session/profile")
    public AdminEnvelope<CurrentSessionProfileResult> getSessionProfile() {
        return AdminEnvelope.of(governanceUseCase.getCurrentSessionProfile());
    }

    /**
     * 查询全部已登记业务系统列表及其资源与约束开关摘要。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/systems")
    public AdminEnvelope<List<SystemSummaryItem>> listSystems() {
        return AdminEnvelope.of(governanceUseCase.listSystems());
    }

    /**
     * 新建接入业务系统并初始化顶层 {@code LOGIN} 入口与六类约束总开关。
     *
     * <p>GRASP：控制器（Controller）。经编译期 {@link CloneFactory} 拷贝请求 DTO 为不可变命令。
     */
    @PostMapping("/systems")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<SystemSummaryItem> createSystem(@Valid @RequestBody CreateSystemDto dto) {
        CreateSystemCommand cmd = CloneFactory.copy(new CreateSystemCommand("", ""), dto);
        return AdminEnvelope.of(governanceUseCase.createSystem(cmd));
    }

    /**
     * 修改指定业务系统的中文名称。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/systems/{systemId}")
    public AdminEnvelope<SystemSummaryItem> updateSystem(
            @PathVariable long systemId,
            @Valid @RequestBody UpdateSystemDto dto) {
        return AdminEnvelope.of(governanceUseCase.updateSystem(new UpdateSystemCommand(systemId, dto.name(), dto.version())));
    }

    /**
     * 切换指定业务系统的启用或停用状态。
     *
     * <p>GRASP：控制器（Controller）。在入口按强类型枚举分派至语义独立的启用或停用方法。
     */
    @PutMapping("/systems/{systemId}/status")
    public AdminEnvelope<SystemSummaryItem> changeSystemStatus(
            @PathVariable long systemId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(governanceUseCase.enableSystem(systemId, dto.version()));
            case DISABLED -> AdminEnvelope.of(governanceUseCase.disableSystem(systemId, dto.version()));
        };
    }

    /**
     * 查询指定业务系统的完整 UI 权限目录树与后端 API 关联目录。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/systems/{systemCode}/resource-catalog")
    public AdminEnvelope<SystemResourceCatalogResult> getSystemResourceCatalog(@PathVariable String systemCode) {
        return AdminEnvelope.of(governanceUseCase.getSystemResourceCatalog(systemCode));
    }

    /**
     * 在指定业务系统下新建目录、菜单或按钮节点。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/systems/{systemCode}/ui-resources")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<UiResourceCatalogItem> createUiResource(
            @PathVariable String systemCode,
            @Valid @RequestBody CreateUiResourceDto dto) {
        return AdminEnvelope.of(governanceUseCase.createUiResource(new CreateUiResourceCommand(
                systemCode, dto.parentId(), dto.type(), dto.code(),
                dto.frontendName(), dto.labelZh(), dto.frontendPath(), dto.descriptionZh())));
    }

    /**
     * 更新现有 UI 权限树节点的父节点、类型或展示属性。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/ui-resources/{resourceId}")
    public AdminEnvelope<UiResourceCatalogItem> updateUiResource(
            @PathVariable long resourceId,
            @Valid @RequestBody UpdateUiResourceDto dto) {
        return AdminEnvelope.of(governanceUseCase.updateUiResource(new UpdateUiResourceCommand(
                resourceId, dto.parentId(), dto.type(), dto.frontendName(),
                dto.labelZh(), dto.frontendPath(), dto.descriptionZh(), dto.version())));
    }

    /**
     * 切换指定 UI 权限树节点的启用或停用状态。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/ui-resources/{resourceId}/status")
    public AdminEnvelope<UiResourceCatalogItem> changeUiResourceStatus(
            @PathVariable long resourceId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(governanceUseCase.enableUiResource(resourceId, dto.version()));
            case DISABLED -> AdminEnvelope.of(governanceUseCase.disableUiResource(resourceId, dto.version()));
        };
    }

    /**
     * 物理删除已停用且无子节点与引用的非核心 UI 权限节点。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @DeleteMapping("/ui-resources/{resourceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteUiResource(@PathVariable long resourceId) {
        governanceUseCase.deleteUiResource(resourceId);
    }

    /**
     * 整组替换单个可授权 UI 节点关联的同系统受保护 API 操作集合。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/ui-resources/{resourceId}/api-mappings")
    public AdminEnvelope<UiResourceCatalogItem> replaceUiResourceApiMappings(
            @PathVariable long resourceId,
            @Valid @RequestBody ReplaceUiApiMappingsDto dto) {
        return AdminEnvelope.of(governanceUseCase.replaceUiResourceApiMappings(resourceId, dto.apiOperationIds()));
    }

    /**
     * 在同一流程内登记后端 API 操作并绑定同系统可授权界面节点。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/systems/{systemCode}/api-operations")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<ApiOperationCatalogItem> createApiOperation(
            @PathVariable String systemCode,
            @Valid @RequestBody CreateApiOperationDto dto) {
        ApiInitialState state = dto.status() == TargetEnableStatus.DISABLED
                ? ApiInitialState.DISABLED
                : ApiInitialState.ENABLED;
        return AdminEnvelope.of(governanceUseCase.createApiOperation(new CreateApiOperationCommand(
                systemCode, dto.operationId(), dto.method(), dto.pathTemplate(),
                dto.accessPolicy(), state, dto.boundUiResourceIds())));
    }

    /**
     * 在同一流程内更新后端 API 操作属性及关联的界面权限节点集合。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/api-operations/{apiId}")
    public AdminEnvelope<ApiOperationCatalogItem> updateApiOperation(
            @PathVariable long apiId,
            @Valid @RequestBody UpdateApiOperationDto dto) {
        return AdminEnvelope.of(governanceUseCase.updateApiOperation(new UpdateApiOperationCommand(
                apiId, dto.method(), dto.pathTemplate(), dto.accessPolicy(),
                dto.boundUiResourceIds(), dto.version())));
    }

    /**
     * 切换后端 API 操作的启用或停用状态。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/api-operations/{apiId}/status")
    public AdminEnvelope<ApiOperationCatalogItem> changeApiOperationStatus(
            @PathVariable long apiId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(governanceUseCase.enableApiOperation(apiId, dto.version()));
            case DISABLED -> AdminEnvelope.of(governanceUseCase.disableApiOperation(apiId, dto.version()));
        };
    }

    /**
     * 物理删除已停用且非核心保护的后端 API 操作登记。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @DeleteMapping("/api-operations/{apiId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteApiOperation(@PathVariable long apiId) {
        governanceUseCase.deleteApiOperation(apiId);
    }

    /**
     * 只读预览系统资源与接口清单导入的增改差异与冲突条目。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/systems/{systemCode}/manifest/preview")
    public AdminEnvelope<ManifestPreviewResult> previewSystemManifest(
            @PathVariable String systemCode,
            @Valid @RequestBody SystemManifestDto dto) {
        return AdminEnvelope.of(governanceUseCase.previewSystemManifest(
                new SystemManifestCommand(systemCode, dto.uiResources(), dto.apiOperations())));
    }

    /**
     * 单事务原子同步系统资源与接口清单。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/systems/{systemCode}/manifest/sync")
    public AdminEnvelope<SystemResourceCatalogResult> syncSystemManifest(
            @PathVariable String systemCode,
            @Valid @RequestBody SystemManifestDto dto) {
        return AdminEnvelope.of(governanceUseCase.syncSystemManifest(
                new SystemManifestCommand(systemCode, dto.uiResources(), dto.apiOperations())));
    }

    /**
     * 查询单根组织部门树与各部门准入角色白名单。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/departments/tree")
    public AdminEnvelope<List<DepartmentTreeNodeItem>> getDepartmentTree() {
        return AdminEnvelope.of(governanceUseCase.getDepartmentTree());
    }

    /**
     * 在管辖范围内启用父部门下新建子部门。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/departments")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<DepartmentTreeNodeItem> createDepartment(@Valid @RequestBody CreateDepartmentDto dto) {
        CreateDepartmentCommand cmd = CloneFactory.copy(new CreateDepartmentCommand(0L, "", ""), dto);
        return AdminEnvelope.of(governanceUseCase.createDepartment(cmd));
    }

    /**
     * 修改管辖范围内指定部门的名称。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/departments/{departmentId}")
    public AdminEnvelope<DepartmentTreeNodeItem> updateDepartment(
            @PathVariable long departmentId,
            @Valid @RequestBody UpdateDepartmentDto dto) {
        return AdminEnvelope.of(governanceUseCase.updateDepartment(
                new UpdateDepartmentCommand(departmentId, dto.name(), dto.version())));
    }

    /**
     * 切换管辖范围内叶部门的启用或停用状态。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/departments/{departmentId}/status")
    public AdminEnvelope<DepartmentTreeNodeItem> changeDepartmentStatus(
            @PathVariable long departmentId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(governanceUseCase.enableDepartment(departmentId, dto.version()));
            case DISABLED -> AdminEnvelope.of(governanceUseCase.disableDepartment(departmentId, dto.version()));
        };
    }

    /**
     * 物理删除已停用空叶部门。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @DeleteMapping("/departments/{departmentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDepartment(@PathVariable long departmentId) {
        governanceUseCase.deleteDepartment(departmentId);
    }

    /**
     * 只读预览部门准入角色白名单变更将影响的本部门成员角色回收明细。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/departments/{departmentId}/allowed-roles/preview")
    public AdminEnvelope<DepartmentAllowedRolesPreviewResult> previewDepartmentAllowedRoles(
            @PathVariable long departmentId,
            @Valid @RequestBody RoleIdSetDto dto) {
        return AdminEnvelope.of(governanceUseCase.previewDepartmentAllowedRoles(departmentId, dto.roleIds()));
    }

    /**
     * 整组替换部门准入角色白名单并联动回收移除角色的直接指派。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/departments/{departmentId}/allowed-roles")
    public AdminEnvelope<DepartmentTreeNodeItem> replaceDepartmentAllowedRoles(
            @PathVariable long departmentId,
            @Valid @RequestBody RoleIdSetDto dto) {
        return AdminEnvelope.of(governanceUseCase.replaceDepartmentAllowedRoles(departmentId, dto.roleIds()));
    }

    /**
     * 在管辖部门子树内分页检索用户列表。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/users")
    public AdminEnvelope<UserPageResult> searchUsers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(defaultValue = "true") boolean includeSubtree,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        DepartmentScopeMode mode = includeSubtree ? DepartmentScopeMode.INCLUDE_SUBTREE : DepartmentScopeMode.EXACT_DEPARTMENT;
        return AdminEnvelope.of(governanceUseCase.searchUsers(
                new UserSearchQuery(keyword, departmentId, mode, status, page, pageSize)));
    }

    /**
     * 查询管辖范围内单个用户的详细档案与角色信息。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/users/{userId}")
    public AdminEnvelope<UserAdminItem> getUserDetail(@PathVariable long userId) {
        return AdminEnvelope.of(governanceUseCase.getUserDetail(userId));
    }

    /**
     * 在管辖范围内启用部门下新建加密签名用户账号。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<UserAdminItem> createUser(@Valid @RequestBody CreateUserDto dto) {
        PasswordChangePolicy policy = Boolean.FALSE.equals(dto.mustChangePassword())
                ? PasswordChangePolicy.NO_FORCED_CHANGE
                : PasswordChangePolicy.MUST_CHANGE_ON_NEXT_LOGIN;
        return AdminEnvelope.of(governanceUseCase.createUser(new CreateUserCommand(
                dto.username(), dto.initialPassword(), dto.name(), dto.no(), dto.phone(), dto.departmentId(), policy)));
    }

    /**
     * 编辑管辖范围内用户的加密资料及可选重置密码。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/users/{userId}")
    public AdminEnvelope<UserAdminItem> updateUser(
            @PathVariable long userId,
            @Valid @RequestBody UpdateUserDto dto) {
        PasswordChangePolicy policy = dto.mustChangePassword() == null
                ? null
                : (dto.mustChangePassword() ? PasswordChangePolicy.MUST_CHANGE_ON_NEXT_LOGIN : PasswordChangePolicy.NO_FORCED_CHANGE);
        return AdminEnvelope.of(governanceUseCase.updateUser(new UpdateUserCommand(
                userId, dto.name(), dto.no(), dto.phone(), dto.resetPassword(), policy, dto.version())));
    }

    /**
     * 切换用户账号的活跃（启用/解锁）或停用状态。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/users/{userId}/status")
    public AdminEnvelope<UserAdminItem> changeUserStatus(
            @PathVariable long userId,
            @Valid @RequestBody ChangeUserStatusDto dto) {
        return switch (dto.status()) {
            case ACTIVE -> AdminEnvelope.of(governanceUseCase.enableUser(userId, dto.version()));
            case DISABLED -> AdminEnvelope.of(governanceUseCase.disableUser(userId, dto.version()));
        };
    }

    /**
     * 逻辑删除用户账号并清空直接角色与活跃会话。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @DeleteMapping("/users/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteUser(@PathVariable long userId) {
        governanceUseCase.deleteUser(userId);
    }

    /**
     * 跨部门调动用户并清理原部门直接角色与旧会话。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/users/{userId}/department")
    public AdminEnvelope<UserAdminItem> moveUserDepartment(
            @PathVariable long userId,
            @Valid @RequestBody MoveUserDepartmentDto dto) {
        return AdminEnvelope.of(governanceUseCase.moveUserDepartment(userId, dto.targetDepartmentId(), dto.version()));
    }

    /**
     * 单条新增用户直接角色指派。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/users/{userId}/roles")
    public AdminEnvelope<UserAdminItem> assignUserDirectRole(
            @PathVariable long userId,
            @Valid @RequestBody SingleRoleAssignDto dto) {
        return AdminEnvelope.of(governanceUseCase.assignUserDirectRole(userId, dto.roleId()));
    }

    /**
     * 单条撤销用户直接角色指派。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @DeleteMapping("/users/{userId}/roles/{roleId}")
    public AdminEnvelope<UserAdminItem> revokeUserDirectRole(
            @PathVariable long userId,
            @PathVariable long roleId) {
        return AdminEnvelope.of(governanceUseCase.revokeUserDirectRole(userId, roleId));
    }

    /**
     * 成套原子替换用户的全部直接角色集合。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/users/{userId}/roles")
    public AdminEnvelope<UserAdminItem> replaceUserDirectRoles(
            @PathVariable long userId,
            @Valid @RequestBody RoleIdSetDto dto) {
        return AdminEnvelope.of(governanceUseCase.replaceUserDirectRoles(userId, dto.roleIds()));
    }

    /**
     * 查询指定用户在目标业务系统的多路径有效权限与推导接口（{@code ROLE-05}）。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/users/{userId}/effective-permissions/{systemCode}")
    public AdminEnvelope<UserEffectivePermissionsResult> getUserEffectivePermissions(
            @PathVariable long userId,
            @PathVariable String systemCode) {
        return AdminEnvelope.of(governanceUseCase.getUserEffectivePermissions(userId, systemCode));
    }

    /**
     * 查询指定角色在目标业务系统的全部有效路径、断路路径与关联 API 溯源详情。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @GetMapping("/roles/{roleId}/provenance/{systemCode}")
    public AdminEnvelope<RoleProvenanceDetailsResult> getRoleProvenanceDetails(
            @PathVariable long roleId,
            @PathVariable String systemCode) {
        return AdminEnvelope.of(governanceUseCase.getRoleProvenanceDetails(roleId, systemCode));
    }

    /**
     * 新建全局跨系统角色。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<RoleNodeItem> createRole(@Valid @RequestBody CreateRoleDto dto) {
        CreateRoleCommand cmd = CloneFactory.copy(new CreateRoleCommand("", "", null), dto);
        return AdminEnvelope.of(governanceUseCase.createRole(cmd));
    }

    /**
     * 修改全局角色名称与职责说明。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/roles/{roleId}")
    public AdminEnvelope<RoleNodeItem> updateRole(
            @PathVariable long roleId,
            @Valid @RequestBody UpdateRoleDto dto) {
        return AdminEnvelope.of(governanceUseCase.updateRole(
                new UpdateRoleCommand(roleId, dto.name(), dto.description(), dto.version())));
    }

    /**
     * 切换全局角色的启用或停用状态。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/roles/{roleId}/status")
    public AdminEnvelope<RoleNodeItem> changeRoleStatus(
            @PathVariable long roleId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(governanceUseCase.enableRole(roleId, dto.version()));
            case DISABLED -> AdminEnvelope.of(governanceUseCase.disableRole(roleId, dto.version()));
        };
    }

    /**
     * 物理删除已停用且全库零引用的非内置角色。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @DeleteMapping("/roles/{roleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRole(@PathVariable long roleId) {
        governanceUseCase.deleteRole(roleId);
    }

    /**
     * 编辑现有 RBAC2 约束规则定义（{@code CON-02}）。
     *
     * <p>GRASP：控制器（Controller）。
     */
    @PutMapping("/constraints/{constraintId}")
    public AdminEnvelope<ConstraintRuleSpec> updateConstraintRule(
            @PathVariable long constraintId,
            @Valid @RequestBody UpdateConstraintDto dto) {
        return AdminEnvelope.of(governanceUseCase.updateConstraintRule(new UpdateConstraintCommand(
                constraintId,
                dto.name(),
                dto.description(),
                dto.dimension(),
                dto.kind(),
                dto.scope(),
                dto.minCount(),
                dto.maxCount(),
                dto.targetRoleId(),
                dto.memberRoleIds(),
                dto.antecedentRoleId(),
                dto.consequentRoleIds(),
                dto.targetUiResourceId(),
                dto.memberUiResourceIds(),
                dto.antecedentUiResourceId(),
                dto.consequentUiResourceIds(),
                dto.version())));
    }
}
