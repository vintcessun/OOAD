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
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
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
 * 共享 HTTP 入口：系统级六类约束开关与 RBAC2 双维度约束管理 Controller。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ConstraintRuleController {

    private final ConstraintManagementUseCase constraintUseCase;

    /**
     * 装配跨三套后端范式共享的约束管理入站用例接口。
     *
     * <p>职责：仅依赖稳定公共接口 {@link ConstraintManagementUseCase}，不感知当前激活的后端设计风格。
     * <p>GRASP：控制器（Controller）与多态（Polymorphism）。将 HTTP 入参绑定并委托给当前装配的用例实现。
     *
     * @param constraintUseCase 约束管理入站用例契约
     */
    public ConstraintRuleController(ConstraintManagementUseCase constraintUseCase) {
        this.constraintUseCase = constraintUseCase;
    }

    /**
     * 创建约束规则 HTTP 请求体 DTO（经编译期 {@code @CopyTo} 生成向 {@link CreateConstraintCommand} 的字段拷贝代码）。
     */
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

    /**
     * 修改约束规则启用/停用状态的 HTTP 请求体 DTO。
     */
    public record ConstraintStatusDto(
            @NotBlank String status,
            @PositiveOrZero long version
    ) {
    }

    /**
     * 切换业务系统约束类别总开关的 HTTP 请求体 DTO。
     */
    public record ToggleSwitchDto(
            @NotNull Boolean enabled,
            @PositiveOrZero long version
    ) {
    }

    /**
     * 查询指定业务系统的 6 类约束类别开关与按可选维度过滤后的约束规则列表。
     *
     * <p>职责：绑定路径 {@code systemCode} 与查询参数 {@code dimension}，委托用例服务返回统一管理信封。
     * <p>GRASP：控制器（Controller）。
     *
     * @param systemCode 业务系统唯一编码
     * @param dimension  可选的约束维度过滤词
     * @return 系统约束总开关与规则列表信封
     */
    @GetMapping("/systems/{systemCode}/constraints")
    public AdminEnvelope<SystemConstraintsViewResult> listSystemConstraints(
            @PathVariable String systemCode,
            @RequestParam(required = false) String dimension) {
        return AdminEnvelope.of(constraintUseCase.listSystemConstraints(systemCode, dimension));
    }

    /**
     * 在目标业务系统下创建并立即启用一条新的 RBAC2 约束规则。
     *
     * <p>职责：强制从路径提取 {@code systemCode}，经编译期 {@link CloneFactory} 将 DTO 拷贝为不可变命令后转交用例服务。
     * <p>GRASP：控制器（Controller）。在 HTTP 入口隔离传输 DTO 与业务命令模型。
     *
     * @param systemCode 目标业务系统编码
     * @param dto        创建约束规则请求体
     * @return 201 Created 及新建的约束规则规约信封
     */
    @PostMapping("/systems/{systemCode}/constraints")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<ConstraintRuleSpec> createConstraint(
            @PathVariable String systemCode,
            @Valid @RequestBody CreateConstraintDto dto) {
        CreateConstraintCommand base = new CreateConstraintCommand(
                systemCode, "", "", null, "", "", "", null, null,
                null, Set.of(), null, Set.of(), null, Set.of(), null, Set.of());
        CreateConstraintCommand cmd = CloneFactory.copy(base, dto);
        return AdminEnvelope.of(constraintUseCase.createConstraint(cmd));
    }

    /**
     * 变更指定约束规则的启用或停用状态（在入口拆分为对 {@code enableConstraint} 或 {@code disableConstraint} 的明确调用）。
     *
     * <p>职责：将 REST 资源状态目标映射为两个语义独立的业务方法调用，避免向业务层传递布尔动作标志。
     * <p>GRASP：控制器（Controller）。
     *
     * @param constraintId 约束规则主键 ID
     * @param dto          目标状态与预期乐观锁版本号
     * @return 状态更新后的约束规则规约信封
     */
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
        throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "状态仅允许 ENABLED 或 DISABLED");
    }

    /**
     * 物理删除一条已处于停用态的约束规则。
     *
     * <p>职责：绑定路径 {@code constraintId} 并转交 {@link ConstraintManagementUseCase#deleteDisabledConstraint}。
     * <p>GRASP：控制器（Controller）。
     *
     * @param constraintId 待删除约束规则主键 ID
     */
    @DeleteMapping("/constraints/{constraintId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDisabledConstraint(@PathVariable long constraintId) {
        constraintUseCase.deleteDisabledConstraint(constraintId);
    }

    /**
     * 切换业务系统的单类约束总开关目标状态。
     *
     * <p>职责：绑定路径 {@code systemId}、{@code category} 与请求体乐观锁版本号，委托用例执行开关切换。
     * <p>GRASP：控制器（Controller）。
     *
     * @param systemId 业务系统主键 ID
     * @param category 约束开关类别编码
     * @param dto      目标启用状态与预期乐观锁版本号
     * @return 该系统全部 6 类约束开关最新状态信封
     */
    @PutMapping("/systems/{systemId}/constraint-switches/{category}")
    public AdminEnvelope<Map<String, Boolean>> toggleSwitch(
            @PathVariable long systemId,
            @PathVariable String category,
            @Valid @RequestBody ToggleSwitchDto dto) {
        return AdminEnvelope.of(constraintUseCase.toggleSystemConstraintSwitch(
                new ToggleSystemSwitchCommand(systemId, category, dto.enabled(), dto.version())));
    }
}
