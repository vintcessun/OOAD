package com.xmu.rbac3.infrastructure.persistence.adapter.governance;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.AfterCommitCacheEvictionSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiApiMappingEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintUiMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiApiMappingJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.BoundApiSummaryItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ApiOperationCatalogItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestApiItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestUiItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemResourceCatalogResult;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemSummaryItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UiResourceCatalogItem;
import com.xmu.rbac3.service.shared.cache.RbacCacheNames;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 业务系统登记、UI 资源树、后端受控 API 与资源清单同步 JPA 持久化适配器（单一职责实现 {@link SystemResourcePersistencePort}，零业务策略耦合）。
 */
public class JpaSystemResourceGovernanceAdapter implements SystemResourcePersistencePort {

    private final SystemJpaRepository systemRepo;
    private final SystemConstraintSwitchJpaRepository switchRepo;
    private final UiResourceJpaRepository uiResourceRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final UiApiMappingJpaRepository uiApiMappingRepo;
    private final RoleUiResourceJpaRepository roleUiRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintUiMemberJpaRepository constraintUiMemberRepo;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final AfterCommitCacheEvictionSupport cacheEvictionSupport;

    /**
     * 装配系统资源目录与清单持久化所需的表仓储、快照加载组件与事务提交后缓存淘汰组件。
     *
     * <p>职责：聚焦系统、UI 资源树与 API 映射表的持久化读写，向 {@code service.governance} 隐藏全部 JPA 实体细节。
     * <p>GRASP：保护变化（Protected Variations）与高内聚（High Cohesion）。
     */
    public JpaSystemResourceGovernanceAdapter(
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            RbacSnapshotPersistenceLoader snapshotLoader,
            AfterCommitCacheEvictionSupport cacheEvictionSupport) {
        this.systemRepo = systemRepo;
        this.switchRepo = switchRepo;
        this.uiResourceRepo = uiResourceRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.uiApiMappingRepo = uiApiMappingRepo;
        this.roleUiRepo = roleUiRepo;
        this.constraintRepo = constraintRepo;
        this.constraintUiMemberRepo = constraintUiMemberRepo;
        this.snapshotLoader = snapshotLoader;
        this.cacheEvictionSupport = cacheEvictionSupport;
    }

    /** 获取 L3 全局协调悲观锁并推进协调版本号。 */
    @Override
    public long acquireGlobalCoordinationLock() {
        return snapshotLoader.lockAndBumpGlobalGrantVersion();
    }

    /** 加载全局静态合规评估数据快照。 */
    @Override
    public GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot() {
        return snapshotLoader.loadGlobalStaticComplianceSnapshot();
    }

    /** 加载全局角色继承有向邻接表。 */
    @Override
    public Map<Long, Set<Long>> loadGlobalAdjacency() {
        return snapshotLoader.loadGlobalAdjacency();
    }

    /** 查询按主键升序排列的全部业务系统摘要。 */
    @Override
    public List<SystemSummaryItem> listAllSystemSummaries() {
        return systemRepo.findAll().stream()
                .sorted(Comparator.comparing(SystemEntity::getId))
                .map(this::toSystemSummary)
                .toList();
    }

    /** 按唯一编码查询系统记录。 */
    @Override
    public Optional<SystemRecord> findSystemByCode(String code) {
        return systemRepo.findByCode(code).map(JpaSystemResourceGovernanceAdapter::toSystemRecord);
    }

    /** 按主键查询系统记录。 */
    @Override
    public Optional<SystemRecord> findSystemById(long systemId) {
        return systemRepo.findById(systemId).map(JpaSystemResourceGovernanceAdapter::toSystemRecord);
    }

    /** 新建业务系统并初始化六类约束开关与顶层 {@code LOGIN} 根权限节点。 */
    @Override
    public SystemSummaryItem insertNewSystemWithDefaults(String code, String name, List<String> switchCategories) {
        SystemEntity sys = new SystemEntity();
        sys.setCode(code);
        sys.setName(name);
        sys.setStatus("ENABLED");
        sys.setSystemGrantVersion(1L);
        sys = systemRepo.saveAndFlush(sys);

        switchRepo.insertOwner(sys.getId(), sys.getId());
        for (String cat : switchCategories) {
            SystemConstraintSwitchEntity sw = new SystemConstraintSwitchEntity();
            sw.setId(new SystemConstraintSwitchEntity.IdKey(sys.getId(), cat));
            sw.setEnabled(true);
            switchRepo.save(sw);
        }
        switchRepo.flush();

        UiResourceEntity loginRoot = new UiResourceEntity();
        loginRoot.setSystemId(sys.getId());
        loginRoot.setParentId(null);
        loginRoot.setType("MENU");
        loginRoot.setCode("LOGIN");
        loginRoot.setFrontendName("LOGIN");
        loginRoot.setLabelZh("登录" + name);
        loginRoot.setFrontendPath("/login");
        loginRoot.setDescriptionZh("登录" + name + "根入口权限");
        loginRoot.setStatus("ENABLED");
        loginRoot.setProtectedCore(false);
        uiResourceRepo.saveAndFlush(loginRoot);

        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.SYSTEM_META);
        return toSystemSummary(sys);
    }

    /** 更新业务系统中文名称并清理系统元数据缓存。 */
    @Override
    public SystemSummaryItem updateSystemName(long systemId, String newName) {
        SystemEntity sys = systemRepo.findById(systemId).orElseThrow();
        sys.setName(newName);
        sys = systemRepo.saveAndFlush(sys);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.SYSTEM_META);
        return toSystemSummary(sys);
    }

    /** 将系统置为启用态并递增系统授权版本号。 */
    @Override
    public SystemSummaryItem markSystemEnabled(long systemId) {
        return updateSystemStatus(systemId, "ENABLED");
    }

    /** 将系统置为停用态并递增系统授权版本号。 */
    @Override
    public SystemSummaryItem markSystemDisabled(long systemId) {
        return updateSystemStatus(systemId, "DISABLED");
    }

    /** 组装单个业务系统的完整 UI 权限树与后端 API 映射目录。 */
    @Override
    public SystemResourceCatalogResult assembleCatalog(SystemRecord system) {
        List<UiResourceEntity> uiEntities = uiResourceRepo.findBySystemIdOrderByIdAsc(system.id());
        List<ApiOperationEntity> apiEntities = apiOperationRepo.findBySystemIdOrderByIdAsc(system.id());
        List<UiApiMappingEntity> mappings = uiApiMappingRepo.findByIdSystemId(system.id());

        Map<Long, UiResourceEntity> uiById = uiEntities.stream()
                .collect(Collectors.toMap(UiResourceEntity::getId, u -> u, (a, b) -> a, LinkedHashMap::new));
        Map<Long, ApiOperationEntity> apiById = apiEntities.stream()
                .collect(Collectors.toMap(ApiOperationEntity::getId, a -> a, (a, b) -> a, LinkedHashMap::new));

        Map<Long, List<BoundApiSummaryItem>> apisByUiId = new HashMap<>();
        Map<Long, List<Long>> uiIdsByApiId = new HashMap<>();
        for (UiApiMappingEntity m : mappings) {
            ApiOperationEntity api = apiById.get(m.getId().getApiOperationId());
            UiResourceEntity ui = uiById.get(m.getId().getUiResourceId());
            if (api != null && ui != null) {
                apisByUiId.computeIfAbsent(ui.getId(), k -> new ArrayList<>()).add(toBoundApiSummary(api));
                uiIdsByApiId.computeIfAbsent(api.getId(), k -> new ArrayList<>()).add(ui.getId());
            }
        }

        List<UiResourceCatalogItem> uiItems = new ArrayList<>(uiEntities.size());
        for (UiResourceEntity ui : uiEntities) {
            uiItems.add(new UiResourceCatalogItem(
                    ui.getId(),
                    ui.getParentId(),
                    ui.getType(),
                    ui.getCode(),
                    ui.getFrontendName(),
                    ui.getLabelZh(),
                    ui.getFrontendPath(),
                    ui.getDescriptionZh(),
                    ui.getStatus(),
                    hasDisabledAncestor(ui, uiById),
                    ui.isProtectedCore(),
                    ui.getVersion(),
                    List.copyOf(apisByUiId.getOrDefault(ui.getId(), List.of()))));
        }

        List<ApiOperationCatalogItem> apiItems = new ArrayList<>(apiEntities.size());
        for (ApiOperationEntity api : apiEntities) {
            List<Long> boundIds = uiIdsByApiId.getOrDefault(api.getId(), List.of()).stream().sorted().toList();
            List<String> boundCodes = boundIds.stream()
                    .map(uiById::get)
                    .filter(Objects::nonNull)
                    .map(UiResourceEntity::getCode)
                    .toList();
            apiItems.add(new ApiOperationCatalogItem(
                    api.getId(),
                    api.getOperationId(),
                    api.getMethod(),
                    api.getPathTemplate(),
                    api.getAccessPolicy(),
                    api.isEnabled(),
                    api.isProtectedCore(),
                    api.getVersion(),
                    "PROTECTED".equals(api.getAccessPolicy()),
                    boundIds,
                    boundCodes));
        }

        return new SystemResourceCatalogResult(
                system.id(),
                system.code(),
                system.name(),
                system.status(),
                system.systemGrantVersion(),
                List.copyOf(uiItems),
                List.copyOf(apiItems));
    }

    /** 查询指定系统下的全部 UI 资源记录。 */
    @Override
    public List<UiResourceRecord> listUiResourcesBySystem(long systemId) {
        return uiResourceRepo.findBySystemIdOrderByIdAsc(systemId).stream()
                .map(JpaSystemResourceGovernanceAdapter::toUiRecord)
                .toList();
    }

    /** 按系统与编码查询单个 UI 资源记录。 */
    @Override
    public Optional<UiResourceRecord> findUiResourceBySystemAndCode(long systemId, String code) {
        return uiResourceRepo.findBySystemIdAndCode(systemId, code).map(JpaSystemResourceGovernanceAdapter::toUiRecord);
    }

    /** 按主键查询单个 UI 资源记录。 */
    @Override
    public Optional<UiResourceRecord> findUiResourceById(long resourceId) {
        return uiResourceRepo.findById(resourceId).map(JpaSystemResourceGovernanceAdapter::toUiRecord);
    }

    /** 判断 UI 节点是否被角色直接赋权或约束成员子表引用。 */
    @Override
    public boolean isUiResourceReferencedByRoleOrConstraint(long resourceId) {
        return roleUiRepo.existsByIdUiResourceId(resourceId) || constraintUiMemberRepo.existsByIdUiResourceId(resourceId);
    }

    /** 判断 UI 节点是否被任何角色直接赋权引用。 */
    @Override
    public boolean isUiResourceGrantedToAnyRole(long resourceId) {
        return roleUiRepo.existsByIdUiResourceId(resourceId);
    }

    /** 查询指定系统的全部 {@code UI <-> API} 映射对。 */
    @Override
    public List<UiApiBindingPair> listUiApiBindingsBySystem(long systemId) {
        return uiApiMappingRepo.findByIdSystemId(systemId).stream()
                .map(m -> new UiApiBindingPair(m.getId().getUiResourceId(), m.getId().getApiOperationId()))
                .toList();
    }

    /** 插入新 UI 权限节点并推进系统授权版本。 */
    @Override
    public UiResourceCatalogItem insertUiResource(SystemRecord system, NewUiResourceSpec spec) {
        UiResourceEntity entity = new UiResourceEntity();
        entity.setSystemId(spec.systemId());
        entity.setParentId(spec.parentId());
        entity.setType(spec.type());
        entity.setCode(spec.code());
        entity.setFrontendName(spec.frontendName());
        entity.setLabelZh(spec.labelZh());
        entity.setFrontendPath(spec.frontendPath());
        entity.setDescriptionZh(spec.descriptionZh());
        entity.setStatus("ENABLED");
        entity.setProtectedCore(false);
        entity = uiResourceRepo.saveAndFlush(entity);
        systemRepo.incrementSystemGrantVersion(system.id());
        return findUiCatalogItemOrThrow(system.id(), entity.getId());
    }

    /** 更新现有 UI 权限节点属性并推进系统授权版本。 */
    @Override
    public UiResourceCatalogItem saveUpdatedUiResource(SystemRecord system, UpdatedUiResourceSpec spec) {
        UiResourceEntity entity = uiResourceRepo.findById(spec.resourceId()).orElseThrow();
        entity.setParentId(spec.parentId());
        entity.setType(spec.type());
        entity.setFrontendName(spec.frontendName());
        entity.setLabelZh(spec.labelZh());
        entity.setFrontendPath(spec.frontendPath());
        entity.setDescriptionZh(spec.descriptionZh());
        uiResourceRepo.saveAndFlush(entity);
        systemRepo.incrementSystemGrantVersion(system.id());
        return findUiCatalogItemOrThrow(system.id(), entity.getId());
    }

    /** 将 UI 权限节点设为启用态并推进系统授权版本。 */
    @Override
    public UiResourceCatalogItem markUiResourceEnabled(SystemRecord system, long resourceId) {
        return updateUiResourceStatus(system.id(), resourceId, "ENABLED");
    }

    /** 将 UI 权限节点设为停用态并推进系统授权版本。 */
    @Override
    public UiResourceCatalogItem markUiResourceDisabled(SystemRecord system, long resourceId) {
        return updateUiResourceStatus(system.id(), resourceId, "DISABLED");
    }

    /** 物理删除 UI 权限节点及其接口映射并推进系统授权版本。 */
    @Override
    public void deleteUiResourceAndMappings(long systemId, long resourceId) {
        UiResourceEntity entity = uiResourceRepo.findById(resourceId).orElseThrow();
        uiApiMappingRepo.deleteBySystemIdAndUiResourceId(systemId, resourceId);
        uiResourceRepo.delete(entity);
        uiResourceRepo.flush();
        systemRepo.incrementSystemGrantVersion(systemId);
    }

    /** 整组替换单个 UI 节点关联的同系统受保护 API 操作集合。 */
    @Override
    public void replaceMappingsForUiResource(long systemId, long uiResourceId, Set<Long> apiOperationIds) {
        uiApiMappingRepo.deleteBySystemIdAndUiResourceId(systemId, uiResourceId);
        for (Long apiId : apiOperationIds) {
            uiApiMappingRepo.save(new UiApiMappingEntity(systemId, uiResourceId, apiId));
        }
        uiApiMappingRepo.flush();
        systemRepo.incrementSystemGrantVersion(systemId);
    }

    /** 查询指定系统下的全部后端 API 操作记录。 */
    @Override
    public List<ApiOperationRecord> listApiOperationsBySystem(long systemId) {
        return apiOperationRepo.findBySystemIdOrderByIdAsc(systemId).stream()
                .map(JpaSystemResourceGovernanceAdapter::toApiRecord)
                .toList();
    }

    /** 按系统与 {@code operationId} 查询后端 API 操作记录。 */
    @Override
    public Optional<ApiOperationRecord> findApiOperationBySystemAndOpId(long systemId, String operationId) {
        return apiOperationRepo.findBySystemIdAndOperationId(systemId, operationId)
                .map(JpaSystemResourceGovernanceAdapter::toApiRecord);
    }

    /** 按主键查询后端 API 操作记录。 */
    @Override
    public Optional<ApiOperationRecord> findApiOperationById(long apiId) {
        return apiOperationRepo.findById(apiId).map(JpaSystemResourceGovernanceAdapter::toApiRecord);
    }

    /** 插入启用态后端 API 操作及关联 UI 节点映射。 */
    @Override
    public ApiOperationCatalogItem insertEnabledApiOperation(SystemRecord system, NewApiOperationSpec spec) {
        return insertApiOperationWithState(system.id(), spec, true);
    }

    /** 插入停用态后端 API 操作及关联 UI 节点映射。 */
    @Override
    public ApiOperationCatalogItem insertDisabledApiOperation(SystemRecord system, NewApiOperationSpec spec) {
        return insertApiOperationWithState(system.id(), spec, false);
    }

    /** 更新后端 API 操作属性及关联 UI 节点映射。 */
    @Override
    public ApiOperationCatalogItem saveUpdatedApiOperation(SystemRecord system, UpdatedApiOperationSpec spec) {
        ApiOperationEntity api = apiOperationRepo.findById(spec.apiId()).orElseThrow();
        api.setMethod(spec.method());
        api.setPathTemplate(spec.pathTemplate());
        api.setAccessPolicy(spec.accessPolicy());
        apiOperationRepo.saveAndFlush(api);

        uiApiMappingRepo.deleteBySystemIdAndApiOperationId(spec.systemId(), api.getId());
        for (Long uiId : spec.boundUiResourceIds()) {
            uiApiMappingRepo.save(new UiApiMappingEntity(spec.systemId(), uiId, api.getId()));
        }
        uiApiMappingRepo.flush();
        systemRepo.incrementSystemGrantVersion(spec.systemId());
        return findApiCatalogItemOrThrow(spec.systemId(), api.getId());
    }

    /** 将后端 API 操作设为启用态并推进系统授权版本。 */
    @Override
    public ApiOperationCatalogItem markApiOperationEnabled(SystemRecord system, long apiId) {
        return updateApiEnabledState(system.id(), apiId, true);
    }

    /** 将后端 API 操作设为停用态并推进系统授权版本。 */
    @Override
    public ApiOperationCatalogItem markApiOperationDisabled(SystemRecord system, long apiId) {
        return updateApiEnabledState(system.id(), apiId, false);
    }

    /** 物理删除后端 API 操作及其界面节点映射。 */
    @Override
    public void deleteApiOperationAndMappings(long systemId, long apiId) {
        ApiOperationEntity api = apiOperationRepo.findById(apiId).orElseThrow();
        uiApiMappingRepo.deleteBySystemIdAndApiOperationId(systemId, apiId);
        apiOperationRepo.delete(api);
        apiOperationRepo.flush();
        systemRepo.incrementSystemGrantVersion(systemId);
    }

    /** 批量持久化已通过校验的系统资源与接口映射清单。 */
    @Override
    public void persistValidatedManifest(
            SystemRecord system,
            List<ManifestUiItem> orderedUiItems,
            List<ManifestApiItem> apiItems) {
        Map<String, UiResourceEntity> uiByCode = uiResourceRepo.findBySystemIdOrderByIdAsc(system.id()).stream()
                .collect(Collectors.toMap(UiResourceEntity::getCode, u -> u, (a, b) -> a, LinkedHashMap::new));

        for (ManifestUiItem item : orderedUiItems) {
            String code = item.code().trim();
            UiResourceEntity entity = uiByCode.get(code);
            if (entity == null) {
                entity = new UiResourceEntity();
                entity.setSystemId(system.id());
                entity.setCode(code);
                entity.setProtectedCore(false);
            }
            Long parentId = (item.parentCode() == null || item.parentCode().isBlank())
                    ? null
                    : uiByCode.get(item.parentCode().trim()).getId();
            String type = item.type().trim().toUpperCase(Locale.ROOT);
            String labelZh = item.labelZh().trim();
            String status = (item.status() == null || item.status().isBlank())
                    ? "ENABLED"
                    : item.status().trim().toUpperCase(Locale.ROOT);
            if (entity.isProtectedCore() && "DISABLED".equals(status)) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "清单不能停用核心自举节点: " + code);
            }
            entity.setParentId(parentId);
            entity.setType(type);
            entity.setLabelZh(labelZh);
            entity.setFrontendName((item.frontendName() == null || item.frontendName().isBlank()) ? code : item.frontendName().trim());
            entity.setFrontendPath((item.frontendPath() == null || item.frontendPath().isBlank()) ? null : item.frontendPath().trim());
            entity.setDescriptionZh((item.descriptionZh() == null || item.descriptionZh().isBlank()) ? labelZh : item.descriptionZh().trim());
            entity.setStatus(status);
            entity = uiResourceRepo.saveAndFlush(entity);
            uiByCode.put(code, entity);
        }

        Map<String, ApiOperationEntity> apiByOpId = apiOperationRepo.findBySystemIdOrderByIdAsc(system.id()).stream()
                .collect(Collectors.toMap(ApiOperationEntity::getOperationId, a -> a, (a, b) -> a, LinkedHashMap::new));

        for (ManifestApiItem item : apiItems) {
            String opId = item.operationId().trim();
            ApiOperationEntity api = apiByOpId.get(opId);
            if (api == null) {
                api = new ApiOperationEntity();
                api.setSystemId(system.id());
                api.setOperationId(opId);
                api.setProtectedCore(false);
            }
            boolean enabled = item.status() == null || item.status().isBlank()
                    || "ENABLED".equalsIgnoreCase(item.status().trim());
            if (api.isProtectedCore() && !enabled) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "清单不能停用核心自举接口: " + opId);
            }
            api.setMethod(item.method().trim().toUpperCase(Locale.ROOT));
            api.setPathTemplate(normalizePath(item.pathTemplate()));
            api.setAccessPolicy(item.accessPolicy().trim().toUpperCase(Locale.ROOT));
            api.setEnabled(enabled);
            api = apiOperationRepo.saveAndFlush(api);
            apiByOpId.put(opId, api);

            uiApiMappingRepo.deleteBySystemIdAndApiOperationId(system.id(), api.getId());
            if (item.boundUiCodes() != null) {
                Set<String> distinctCodes = item.boundUiCodes().stream()
                        .filter(c -> c != null && !c.isBlank())
                        .map(String::trim)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                for (String uiCode : distinctCodes) {
                    UiResourceEntity boundUi = uiByCode.get(uiCode);
                    uiApiMappingRepo.save(new UiApiMappingEntity(system.id(), boundUi.getId(), api.getId()));
                }
            }
            uiApiMappingRepo.flush();
        }
        systemRepo.incrementSystemGrantVersion(system.id());
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.SYSTEM_META);
    }

    /** 更新业务系统状态字面值并推进系统授权版本与缓存失效。 */
    private SystemSummaryItem updateSystemStatus(long systemId, String statusLiteral) {
        SystemEntity sys = systemRepo.findById(systemId).orElseThrow();
        sys.setStatus(statusLiteral);
        sys.setSystemGrantVersion(sys.getSystemGrantVersion() + 1);
        sys = systemRepo.saveAndFlush(sys);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.SYSTEM_META);
        return toSystemSummary(sys);
    }

    /** 更新 UI 资源状态字面值并推进系统授权版本。 */
    private UiResourceCatalogItem updateUiResourceStatus(long systemId, long resourceId, String statusLiteral) {
        UiResourceEntity entity = uiResourceRepo.findById(resourceId).orElseThrow();
        entity.setStatus(statusLiteral);
        uiResourceRepo.saveAndFlush(entity);
        systemRepo.incrementSystemGrantVersion(systemId);
        return findUiCatalogItemOrThrow(systemId, resourceId);
    }

    /** 插入指定启用状态的后端 API 操作并写入界面映射。 */
    private ApiOperationCatalogItem insertApiOperationWithState(long systemId, NewApiOperationSpec spec, boolean enabledState) {
        ApiOperationEntity api = new ApiOperationEntity();
        api.setSystemId(spec.systemId());
        api.setOperationId(spec.operationId());
        api.setMethod(spec.method());
        api.setPathTemplate(spec.pathTemplate());
        api.setAccessPolicy(spec.accessPolicy());
        api.setEnabled(enabledState);
        api.setProtectedCore(false);
        api = apiOperationRepo.saveAndFlush(api);

        for (Long uiId : spec.boundUiResourceIds()) {
            uiApiMappingRepo.save(new UiApiMappingEntity(systemId, uiId, api.getId()));
        }
        uiApiMappingRepo.flush();
        systemRepo.incrementSystemGrantVersion(systemId);
        return findApiCatalogItemOrThrow(systemId, api.getId());
    }

    /** 更新后端 API 启用布尔列并推进系统授权版本。 */
    private ApiOperationCatalogItem updateApiEnabledState(long systemId, long apiId, boolean enabledState) {
        ApiOperationEntity api = apiOperationRepo.findById(apiId).orElseThrow();
        api.setEnabled(enabledState);
        apiOperationRepo.saveAndFlush(api);
        systemRepo.incrementSystemGrantVersion(systemId);
        return findApiCatalogItemOrThrow(systemId, apiId);
    }

    /** 重新组装目录并按主键提取单个 UI 节点目录项。 */
    private UiResourceCatalogItem findUiCatalogItemOrThrow(long systemId, long resourceId) {
        SystemRecord sys = toSystemRecord(systemRepo.findById(systemId).orElseThrow());
        return assembleCatalog(sys).uiNodes().stream()
                .filter(n -> n.id() == resourceId)
                .findFirst()
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "UI 权限节点不存在"));
    }

    /** 重新组装目录并按主键提取单个后端 API 目录项。 */
    private ApiOperationCatalogItem findApiCatalogItemOrThrow(long systemId, long apiId) {
        SystemRecord sys = toSystemRecord(systemRepo.findById(systemId).orElseThrow());
        return assembleCatalog(sys).apiOperations().stream()
                .filter(a -> a.id() == apiId)
                .findFirst()
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "后端 API 操作不存在"));
    }

    /** 将系统实体及其资源/约束统计组装为摘要视图。 */
    private SystemSummaryItem toSystemSummary(SystemEntity sys) {
        Map<String, Boolean> switches = new LinkedHashMap<>();
        Map<String, Long> versions = new LinkedHashMap<>();
        for (SystemConstraintSwitchEntity sw : switchRepo.findByIdSystemId(sys.getId())) {
            switches.put(sw.getId().getCategory(), sw.isEnabled());
            versions.put(sw.getId().getCategory(), sw.getVersion());
        }
        return new SystemSummaryItem(
                sys.getId(),
                sys.getCode(),
                sys.getName(),
                sys.getStatus(),
                sys.getSystemGrantVersion(),
                sys.getVersion(),
                uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId()).size(),
                apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId()).size(),
                constraintRepo.findBySystemIdOrderByIdAsc(sys.getId()).size(),
                Map.copyOf(switches), Map.copyOf(versions));
    }

    /** 判断 UI 节点祖先链是否存在停用节点。 */
    private static boolean hasDisabledAncestor(UiResourceEntity node, Map<Long, UiResourceEntity> uiById) {
        Set<Long> visited = new HashSet<>();
        visited.add(node.getId());
        Long cursor = node.getParentId();
        while (cursor != null && visited.add(cursor)) {
            UiResourceEntity parent = uiById.get(cursor);
            if (parent == null || !"ENABLED".equals(parent.getStatus())) {
                return true;
            }
            cursor = parent.getParentId();
        }
        return false;
    }

    /** 规范化接口路径模板。 */
    private static String normalizePath(String raw) {
        String p = raw.trim().replaceAll("/+", "/");
        if (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /** 实体转纯系统记录。 */
    private static SystemRecord toSystemRecord(SystemEntity s) {
        return new SystemRecord(s.getId(), s.getCode(), s.getName(), s.getStatus(), s.getSystemGrantVersion(), s.getVersion());
    }

    /** 实体转纯 UI 资源记录。 */
    private static UiResourceRecord toUiRecord(UiResourceEntity u) {
        return new UiResourceRecord(
                u.getId(), u.getSystemId(), u.getParentId(), u.getType(), u.getCode(),
                u.getFrontendName(), u.getLabelZh(), u.getFrontendPath(), u.getDescriptionZh(),
                u.getStatus(), u.isProtectedCore(), u.getVersion());
    }

    /** 实体转纯 API 操作记录。 */
    private static ApiOperationRecord toApiRecord(ApiOperationEntity a) {
        return new ApiOperationRecord(
                a.getId(), a.getSystemId(), a.getOperationId(), a.getMethod(),
                a.getPathTemplate(), a.getAccessPolicy(), a.isEnabled(), a.isProtectedCore(), a.getVersion());
    }

    /** 实体转绑定 API 摘要。 */
    private static BoundApiSummaryItem toBoundApiSummary(ApiOperationEntity a) {
        return new BoundApiSummaryItem(
                a.getId(), a.getOperationId(), a.getMethod(), a.getPathTemplate(), a.getAccessPolicy(), a.isEnabled());
    }
}
