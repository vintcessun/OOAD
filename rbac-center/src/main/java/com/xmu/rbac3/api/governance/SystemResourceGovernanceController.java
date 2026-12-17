package com.xmu.rbac3.api.governance;

import cn.edu.xmu.clonefactory.CopyTo;
import cn.edu.xmu.clonefactory.util.CloneFactory;
import com.xmu.rbac3.api.common.AdminEnvelope;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ApiInitialState;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ApiOperationCatalogItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.CreateApiOperationCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.CreateSystemCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.CreateUiResourceCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestApiItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestPreviewResult;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestUiItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemManifestCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemResourceCatalogResult;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemSummaryItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UiResourceCatalogItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UpdateApiOperationCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UpdateSystemCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UpdateUiResourceCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接入业务系统登记、UI 权限树目录、后端受控 API 绑定与资源清单同步 HTTP 入口控制器。
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SystemResourceGovernanceController {

    private final SystemResourceGovernanceUseCase systemResourceUseCase;

    /**
     * 装配系统与权限资源目录治理入站用例契约。
     *
     * <p>职责：接收系统、UI 资源树与后端接口管理 REST 请求，零感知底层持久化与组织用户模块。
     * <p>GRASP：控制器（Controller）与高内聚（High Cohesion）。
     *
     * @param systemResourceUseCase 系统与权限资源治理用例契约
     */
    public SystemResourceGovernanceController(SystemResourceGovernanceUseCase systemResourceUseCase) {
        this.systemResourceUseCase = systemResourceUseCase;
    }

    /** 通用资源启用/停用目标状态强类型枚举。 */
    public enum TargetEnableStatus {
        ENABLED,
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

    /** 查询全部已登记业务系统列表及其资源与约束开关摘要。 */
    @GetMapping("/systems")
    public AdminEnvelope<List<SystemSummaryItem>> listSystems() {
        return AdminEnvelope.of(systemResourceUseCase.listSystems());
    }

    /** 新建接入业务系统并初始化顶层 {@code LOGIN} 入口与六类约束总开关。 */
    @PostMapping("/systems")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<SystemSummaryItem> createSystem(@Valid @RequestBody CreateSystemDto dto) {
        CreateSystemCommand cmd = CloneFactory.copy(new CreateSystemCommand("", ""), dto);
        return AdminEnvelope.of(systemResourceUseCase.createSystem(cmd));
    }

    /** 修改指定业务系统的中文名称。 */
    @PutMapping("/systems/{systemId}")
    public AdminEnvelope<SystemSummaryItem> updateSystem(
            @PathVariable long systemId,
            @Valid @RequestBody UpdateSystemDto dto) {
        return AdminEnvelope.of(systemResourceUseCase.updateSystem(new UpdateSystemCommand(systemId, dto.name(), dto.version())));
    }

    /** 切换指定业务系统的启用或停用状态。 */
    @PutMapping("/systems/{systemId}/status")
    public AdminEnvelope<SystemSummaryItem> changeSystemStatus(
            @PathVariable long systemId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(systemResourceUseCase.enableSystem(systemId, dto.version()));
            case DISABLED -> AdminEnvelope.of(systemResourceUseCase.disableSystem(systemId, dto.version()));
        };
    }

    /** 查询指定业务系统的完整 UI 权限目录树与后端 API 关联目录。 */
    @GetMapping("/systems/{systemCode}/resource-catalog")
    public AdminEnvelope<SystemResourceCatalogResult> getSystemResourceCatalog(@PathVariable String systemCode) {
        return AdminEnvelope.of(systemResourceUseCase.getSystemResourceCatalog(systemCode));
    }

    /** 在指定业务系统下新建目录、菜单或按钮节点。 */
    @PostMapping("/systems/{systemCode}/ui-resources")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<UiResourceCatalogItem> createUiResource(
            @PathVariable String systemCode,
            @Valid @RequestBody CreateUiResourceDto dto) {
        return AdminEnvelope.of(systemResourceUseCase.createUiResource(new CreateUiResourceCommand(
                systemCode, dto.parentId(), dto.type(), dto.code(),
                dto.frontendName(), dto.labelZh(), dto.frontendPath(), dto.descriptionZh())));
    }

    /** 更新现有 UI 权限树节点的父节点、类型或展示属性。 */
    @PutMapping("/ui-resources/{resourceId}")
    public AdminEnvelope<UiResourceCatalogItem> updateUiResource(
            @PathVariable long resourceId,
            @Valid @RequestBody UpdateUiResourceDto dto) {
        return AdminEnvelope.of(systemResourceUseCase.updateUiResource(new UpdateUiResourceCommand(
                resourceId, dto.parentId(), dto.type(), dto.frontendName(),
                dto.labelZh(), dto.frontendPath(), dto.descriptionZh(), dto.version())));
    }

    /** 切换指定 UI 权限树节点的启用或停用状态。 */
    @PutMapping("/ui-resources/{resourceId}/status")
    public AdminEnvelope<UiResourceCatalogItem> changeUiResourceStatus(
            @PathVariable long resourceId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(systemResourceUseCase.enableUiResource(resourceId, dto.version()));
            case DISABLED -> AdminEnvelope.of(systemResourceUseCase.disableUiResource(resourceId, dto.version()));
        };
    }

    /** 物理删除已停用且无子节点与引用的非核心 UI 权限节点。 */
    @DeleteMapping("/ui-resources/{resourceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteUiResource(@PathVariable long resourceId) {
        systemResourceUseCase.deleteUiResource(resourceId);
    }

    /** 整组替换单个可授权 UI 节点关联的同系统受保护 API 操作集合。 */
    @PutMapping("/ui-resources/{resourceId}/api-mappings")
    public AdminEnvelope<UiResourceCatalogItem> replaceUiResourceApiMappings(
            @PathVariable long resourceId,
            @Valid @RequestBody ReplaceUiApiMappingsDto dto) {
        return AdminEnvelope.of(systemResourceUseCase.replaceUiResourceApiMappings(resourceId, dto.apiOperationIds()));
    }

    /** 在同一流程内登记后端 API 操作并绑定同系统可授权界面节点。 */
    @PostMapping("/systems/{systemCode}/api-operations")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminEnvelope<ApiOperationCatalogItem> createApiOperation(
            @PathVariable String systemCode,
            @Valid @RequestBody CreateApiOperationDto dto) {
        ApiInitialState state = dto.status() == TargetEnableStatus.DISABLED
                ? ApiInitialState.DISABLED
                : ApiInitialState.ENABLED;
        return AdminEnvelope.of(systemResourceUseCase.createApiOperation(new CreateApiOperationCommand(
                systemCode, dto.operationId(), dto.method(), dto.pathTemplate(),
                dto.accessPolicy(), state, dto.boundUiResourceIds())));
    }

    /** 在同一流程内更新后端 API 操作属性及关联的界面权限节点集合。 */
    @PutMapping("/api-operations/{apiId}")
    public AdminEnvelope<ApiOperationCatalogItem> updateApiOperation(
            @PathVariable long apiId,
            @Valid @RequestBody UpdateApiOperationDto dto) {
        return AdminEnvelope.of(systemResourceUseCase.updateApiOperation(new UpdateApiOperationCommand(
                apiId, dto.method(), dto.pathTemplate(), dto.accessPolicy(),
                dto.boundUiResourceIds(), dto.version())));
    }

    /** 切换后端 API 操作的启用或停用状态。 */
    @PutMapping("/api-operations/{apiId}/status")
    public AdminEnvelope<ApiOperationCatalogItem> changeApiOperationStatus(
            @PathVariable long apiId,
            @Valid @RequestBody ChangeEnableStatusDto dto) {
        return switch (dto.status()) {
            case ENABLED -> AdminEnvelope.of(systemResourceUseCase.enableApiOperation(apiId, dto.version()));
            case DISABLED -> AdminEnvelope.of(systemResourceUseCase.disableApiOperation(apiId, dto.version()));
        };
    }

    /** 物理删除已停用且非核心保护的后端 API 操作登记。 */
    @DeleteMapping("/api-operations/{apiId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteApiOperation(@PathVariable long apiId) {
        systemResourceUseCase.deleteApiOperation(apiId);
    }

    /** 只读预览系统资源与接口清单导入的增改差异与冲突条目。 */
    @PostMapping("/systems/{systemCode}/manifest/preview")
    public AdminEnvelope<ManifestPreviewResult> previewSystemManifest(
            @PathVariable String systemCode,
            @Valid @RequestBody SystemManifestDto dto) {
        return AdminEnvelope.of(systemResourceUseCase.previewSystemManifest(
                new SystemManifestCommand(systemCode, dto.uiResources(), dto.apiOperations())));
    }

    /** 单事务原子同步系统资源与接口清单。 */
    @PostMapping("/systems/{systemCode}/manifest/sync")
    public AdminEnvelope<SystemResourceCatalogResult> syncSystemManifest(
            @PathVariable String systemCode,
            @Valid @RequestBody SystemManifestDto dto) {
        return AdminEnvelope.of(systemResourceUseCase.syncSystemManifest(
                new SystemManifestCommand(systemCode, dto.uiResources(), dto.apiOperations())));
    }
}
