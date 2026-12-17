package com.xmu.rbac3.api.governance;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.xmu.rbac3.api.common.AdminEnvelope;
import com.xmu.rbac3.api.governance.SystemResourceGovernanceController.ChangeEnableStatusDto;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.governance.RoleConstraintGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.RoleConstraintGovernanceUseCase.CreateRoleCommand;
import com.xmu.rbac3.service.port.governance.RoleConstraintGovernanceUseCase.RoleProvenanceDetailsResult;
import com.xmu.rbac3.service.port.governance.RoleConstraintGovernanceUseCase.UpdateConstraintCommand;
import com.xmu.rbac3.service.port.governance.RoleConstraintGovernanceUseCase.UpdateRoleCommand;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全局跨系统角色生命周期、多路径断路溯源与 RBAC2 约束规则在线编辑 HTTP 入口控制器。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RoleConstraintGovernanceController {

    private final RoleConstraintGovernanceUseCase roleConstraintUseCase;

    /**
     * 装配全局角色生命周期与约束编辑入站用例契约。
     *
     * <p>职责：聚焦角色增改启停删、断路溯源与约束编辑协议适配，不耦合用户或部门管理用例。
     * <p>GRASP：控制器（Controller）与高内聚（High Cohesion）。
     *
     * @param roleConstraintUseCase 角色与约束治理用例契约
     */
    public RoleConstraintGovernanceController(RoleConstraintGovernanceUseCase roleConstraintUseCase) {
        this.roleConstraintUseCase = roleConstraintUseCase;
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

    /** 查询指定角色在目标业务系统的全部有效路径、断路路径与关联 API 溯源详情。 */
    @GetMapping("/roles/{roleId}/provenance/{systemCode}")
    public AdminEnvelope<RoleProvenanceDetailsResult> getRoleProvenanceDetails(
            @PathVariable long roleId,
            @PathVariable String systemCode) {
        return AdminEnvelope.of(roleConstraintUseCase.getRoleProvenanceDetails(roleId, systemCode));
    }

    /** 新建全局跨系统角色。 */
    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<RoleNodeItem> createRole(@Valid @RequestBody CreateRoleDto dto) {
        CreateRoleCommand cmd = CloneFactory.copy(new CreateRoleCommand("", "", null), dto);
        return AdminEnvelope.of(roleConstraintUseCase.createRole(cmd));
    }

    /** 修改全局角色名称与职责说明。 */
    @PutMapping("/roles/{roleId}")
    public AdminEnvelope<RoleNodeItem> updateRole(
            @PathVariable long roleId,
            @Valid @RequestBody UpdateRoleDto dto) {
        return AdminEnvelope.of(roleConstraintUseCase.updateRole(
                new UpdateRoleCommand(roleId, dto.name(), dto.description(), dto.version())));
    }

    /** 切换全局角色的启用或停用状态。 */
    @PutMapping("/roles/{roleId}/status")
    public AdminEnvelope<RoleNodeItem> changeRoleStatus(
            @PathVariable long roleId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(roleConstraintUseCase.enableRole(roleId, dto.version()));
            case DISABLED -> AdminEnvelope.of(roleConstraintUseCase.disableRole(roleId, dto.version()));
        };
    }

    /** 物理删除已停用且全库零引用的非内置角色。 */
    @DeleteMapping("/roles/{roleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRole(@PathVariable long roleId) {
        roleConstraintUseCase.deleteRole(roleId);
    }

    /** 编辑现有 RBAC2 约束规则定义（{@code CON-02}）。 */
    @PutMapping("/constraints/{constraintId}")
    public AdminEnvelope<ConstraintRuleSpec> updateConstraintRule(
            @PathVariable long constraintId,
            @Valid @RequestBody UpdateConstraintDto dto) {
        return AdminEnvelope.of(roleConstraintUseCase.updateConstraintRule(new UpdateConstraintCommand(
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
