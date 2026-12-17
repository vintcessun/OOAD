package com.xmu.rbac3.service.governance.port;

import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ApiOperationCatalogItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestApiItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestUiItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemResourceCatalogResult;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemSummaryItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UiResourceCatalogItem;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 接入业务系统登记、UI 资源树、后端受控 API 与清单同步窄持久化端口（100% 纯 JDK 契约，零布尔控制耦合）。
 */
public interface SystemResourcePersistencePort {

    /**
     * 业务系统核心持久化快照。
     */
    record SystemRecord(long id, String code, String name, String status, long systemGrantVersion, long version) {
    }

    /**
     * UI 资源节点持久化快照。
     */
    record UiResourceRecord(
            long id,
            long systemId,
            Long parentId,
            String type,
            String code,
            String frontendName,
            String labelZh,
            String frontendPath,
            String descriptionZh,
            String status,
            boolean protectedCore,
            long version
    ) {
    }

    /**
     * 后端受控 API 操作持久化快照。
     */
    record ApiOperationRecord(
            long id,
            long systemId,
            String operationId,
            String method,
            String pathTemplate,
            String accessPolicy,
            boolean enabled,
            boolean protectedCore,
            long version
    ) {
    }

    /**
     * 单条 {@code UI <-> API} 绑定对。
     */
    record UiApiBindingPair(long uiResourceId, long apiOperationId) {
    }

    /**
     * 新建 UI 节点持久化规格。
     */
    record NewUiResourceSpec(
            long systemId,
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
     * 更新 UI 节点持久化规格。
     */
    record UpdatedUiResourceSpec(
            long resourceId,
            Long parentId,
            String type,
            String frontendName,
            String labelZh,
            String frontendPath,
            String descriptionZh
    ) {
    }

    /**
     * 新建已启用后端 API 操作持久化规格。
     */
    record NewApiOperationSpec(
            long systemId,
            String operationId,
            String method,
            String pathTemplate,
            String accessPolicy,
            Set<Long> boundUiResourceIds
    ) {
    }

    /**
     * 更新后端 API 操作及映射持久化规格。
     */
    record UpdatedApiOperationSpec(
            long apiId,
            long systemId,
            String method,
            String pathTemplate,
            String accessPolicy,
            Set<Long> boundUiResourceIds
    ) {
    }

    /** 获取 L3 全局协调悲观锁并推进协调序号。 */
    long acquireGlobalCoordinationLock();

    /** 加载全局静态约束合规评估快照。 */
    GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot();

    /** 加载全局角色继承有向邻接表。 */
    Map<Long, Set<Long>> loadGlobalAdjacency();

    /** 查询全部已登记业务系统摘要列表。 */
    List<SystemSummaryItem> listAllSystemSummaries();

    /** 按系统编码查找业务系统记录。 */
    Optional<SystemRecord> findSystemByCode(String code);

    /** 按系统主键查找业务系统记录。 */
    Optional<SystemRecord> findSystemById(long systemId);

    /** 新建业务系统并同事务初始化六类默认开启开关与顶层 {@code LOGIN} 根菜单，提交后淘汰系统元数据缓存。 */
    SystemSummaryItem insertNewSystemWithDefaults(String code, String name, List<String> switchCategories);

    /** 更新业务系统中文名称并返回最新摘要。 */
    SystemSummaryItem updateSystemName(long systemId, String newName);

    /** 将业务系统状态持久化为 {@code ENABLED} 并推进 {@code system_grant_version}。 */
    SystemSummaryItem markSystemEnabled(long systemId);

    /** 将业务系统状态持久化为 {@code DISABLED} 并推进 {@code system_grant_version}。 */
    SystemSummaryItem markSystemDisabled(long systemId);

    /** 组装指定系统的完整 UI 权限树与后端 API 映射目录。 */
    SystemResourceCatalogResult assembleCatalog(SystemRecord system);

    /** 查询指定系统下的全部 UI 资源记录（按主键升序）。 */
    List<UiResourceRecord> listUiResourcesBySystem(long systemId);

    /** 按系统与编码查询 UI 资源记录。 */
    Optional<UiResourceRecord> findUiResourceBySystemAndCode(long systemId, String code);

    /** 按主键查询 UI 资源记录。 */
    Optional<UiResourceRecord> findUiResourceById(long resourceId);

    /** 判断指定 UI 节点是否被角色直接授权或约束规则成员引用。 */
    boolean isUiResourceReferencedByRoleOrConstraint(long resourceId);

    /** 判断指定 UI 节点是否已被任何角色直接授权引用。 */
    boolean isUiResourceGrantedToAnyRole(long resourceId);

    /** 查询指定系统的全部 {@code UI <-> API} 绑定对。 */
    List<UiApiBindingPair> listUiApiBindingsBySystem(long systemId);

    /** 插入新 UI 权限节点并推进系统授权版本。 */
    UiResourceCatalogItem insertUiResource(SystemRecord system, NewUiResourceSpec spec);

    /** 更新现有 UI 权限节点属性并推进系统授权版本。 */
    UiResourceCatalogItem saveUpdatedUiResource(SystemRecord system, UpdatedUiResourceSpec spec);

    /** 将 UI 权限节点设为 {@code ENABLED} 并推进系统授权版本。 */
    UiResourceCatalogItem markUiResourceEnabled(SystemRecord system, long resourceId);

    /** 将 UI 权限节点设为 {@code DISABLED} 并推进系统授权版本。 */
    UiResourceCatalogItem markUiResourceDisabled(SystemRecord system, long resourceId);

    /** 物理删除指定 UI 权限节点及其接口映射并推进系统授权版本。 */
    void deleteUiResourceAndMappings(long systemId, long resourceId);

    /** 整组替换单个 UI 节点绑定的同系统后端 API 集合并推进系统授权版本。 */
    void replaceMappingsForUiResource(long systemId, long uiResourceId, Set<Long> apiOperationIds);

    /** 按系统查询全部后端 API 操作记录（按主键升序）。 */
    List<ApiOperationRecord> listApiOperationsBySystem(long systemId);

    /** 按系统与 {@code operationId} 查询后端 API 操作记录。 */
    Optional<ApiOperationRecord> findApiOperationBySystemAndOpId(long systemId, String operationId);

    /** 按主键查询后端 API 操作记录。 */
    Optional<ApiOperationRecord> findApiOperationById(long apiId);

    /** 插入处于启用态的新后端 API 操作及关联 UI 节点映射。 */
    ApiOperationCatalogItem insertEnabledApiOperation(SystemRecord system, NewApiOperationSpec spec);

    /** 插入处于停用态的新后端 API 操作及关联 UI 节点映射。 */
    ApiOperationCatalogItem insertDisabledApiOperation(SystemRecord system, NewApiOperationSpec spec);

    /** 更新后端 API 操作属性及关联 UI 节点映射并推进系统授权版本。 */
    ApiOperationCatalogItem saveUpdatedApiOperation(SystemRecord system, UpdatedApiOperationSpec spec);

    /** 将后端 API 操作设为启用态并推进系统授权版本。 */
    ApiOperationCatalogItem markApiOperationEnabled(SystemRecord system, long apiId);

    /** 将后端 API 操作设为停用态并推进系统授权版本。 */
    ApiOperationCatalogItem markApiOperationDisabled(SystemRecord system, long apiId);

    /** 物理删除已停用的后端 API 操作及其映射并推进系统授权版本。 */
    void deleteApiOperationAndMappings(long systemId, long apiId);

    /** 按已通过校验与拓扑排序的清单条目批量持久化 UI 节点、API 登记与绑定映射，推进系统授权版本并淘汰元数据缓存。 */
    void persistValidatedManifest(
            SystemRecord system,
            List<ManifestUiItem> orderedUiItems,
            List<ManifestApiItem> apiItems);
}
