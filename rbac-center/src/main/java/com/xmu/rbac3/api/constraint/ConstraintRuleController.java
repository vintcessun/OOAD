package com.xmu.rbac3.api.constraint;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.xmu.rbac3.api.common.ApiResponsesAndExceptionAdvice.AdminEnvelope;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase.ChangeConstraintStatusCommand;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase.CreateConstraintCommand;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase.SystemConstraintsViewResult;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase.ToggleSystemSwitchCommand;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.Map;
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
 * 链路一共享 HTTP 入口：系统级六类约束开关与 RBAC2 双维度 11 种 scope 约束管理 Controller。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ConstraintRuleController {

    private final ConstraintManagementUseCase constraintUseCase;

    public ConstraintRuleController(ConstraintManagementUseCase constraintUseCase) {
        this.constraintUseCase = constraintUseCase;
    }

    @CopyTo(CreateConstraintCommand.class)
    public record CreateConstraintDto(
            @NotBlank String code,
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
            Set<Long> consequentUiResourceIds
    ) {
    }

    public record ConstraintStatusDto(
            @NotBlank String status,
            @PositiveOrZero long version
    ) {
    }

    public record ToggleSwitchDto(
            @NotNull Boolean enabled,
            @PositiveOrZero long version
    ) {
    }

    @GetMapping("/systems/{systemCode}/constraints")
    public AdminEnvelope<SystemConstraintsViewResult> listSystemConstraints(
            @PathVariable String systemCode,
            @RequestParam(required = false) String dimension) {
        return AdminEnvelope.of(constraintUseCase.listSystemConstraints(systemCode, dimension));
    }

    @PostMapping("/systems/{systemCode}/constraints")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<ConstraintRuleSpec> createConstraint(
            @PathVariable String systemCode,
            @Valid @RequestBody CreateConstraintDto dto) {
        // systemCode 强制来自 @PathVariable，其余字段经编译期 CloneFactory 复制
        CreateConstraintCommand base = new CreateConstraintCommand(
                systemCode, "", "", null, "", "", "", null, null,
                null, Set.of(), null, Set.of(), null, Set.of(), null, Set.of());
        CreateConstraintCommand cmd = CloneFactory.copy(base, dto);
        return AdminEnvelope.of(constraintUseCase.createConstraint(cmd));
    }

    @PutMapping("/constraints/{constraintId}/status")
    public AdminEnvelope<ConstraintRuleSpec> changeStatus(
            @PathVariable long constraintId,
            @Valid @RequestBody ConstraintStatusDto dto) {
        ChangeConstraintStatusCommand cmd = new ChangeConstraintStatusCommand(constraintId, dto.version());
        if ("ENABLED".equalsIgnoreCase(dto.status())) {
            return AdminEnvelope.of(constraintUseCase.enableConstraint(cmd));
        }
        if ("DISABLED".equalsIgnoreCase(dto.status())) {
            return AdminEnvelope.of(constraintUseCase.disableConstraint(cmd));
        }
        throw new com.xmu.rbac3.service.port.error.BusinessException(
                com.xmu.rbac3.service.port.error.BusinessErrorCode.INVALID_ARGUMENT, "状态仅允许 ENABLED 或 DISABLED");
    }

    @DeleteMapping("/constraints/{constraintId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDisabledConstraint(@PathVariable long constraintId) {
        constraintUseCase.deleteDisabledConstraint(constraintId);
    }

    @PutMapping("/systems/{systemId}/constraint-switches/{category}")
    public AdminEnvelope<Map<String, Boolean>> toggleSwitch(
            @PathVariable long systemId,
            @PathVariable String category,
            @Valid @RequestBody ToggleSwitchDto dto) {
        return AdminEnvelope.of(constraintUseCase.toggleSystemConstraintSwitch(
                new ToggleSystemSwitchCommand(systemId, category, dto.enabled(), dto.version())));
    }
}
