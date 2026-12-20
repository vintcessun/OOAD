package com.xmu.rbac3.service.port.governance;

import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.BoundApiSummaryItem;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 接入业务系统登记、UI 权限树目录、后端受控 API 绑定及资源清单原子同步入站用例契约（{@code ID-01}、{@code RES-01}、{@code RES-02}）。
 *
 * <p>严格遵守接口隔离原则（ISP）、红线 1（零控制耦合布尔参数）与红线 6（100% 纯 JDK 契约）。
 */
public interface SystemResourceGovernanceUseCase {

    /**
     * 登记后端 API 操作时的初始启用状态枚举。
     */
    enum ApiInitialState {
        ENABLED,
        DISABLED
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
            Map<String, Boolean> switches,
            Map<String, Long> switchVersions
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
}
