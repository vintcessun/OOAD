package com.xmu.rbac3.service.governance;

import com.xmu.rbac3.service.shared.constraint.ConstraintOwnership;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.ApiOperationRecord;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.NewApiOperationSpec;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.NewUiResourceSpec;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.SystemRecord;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UiApiBindingPair;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UiResourceRecord;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UpdatedApiOperationSpec;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UpdatedUiResourceSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Transactional;

/**
 * 接入业务系统生命周期、单根有向无环 UI 资源树、后端受控 API 绑定与资源清单原子同步应用服务（零基础设施直接依赖）。
 */
public class SystemResourceGovernanceService implements SystemResourceGovernanceUseCase {

    private static final List<String> SIX_SWITCH_CATEGORIES = List.of(
            "USER_ROLE_CARDINALITY",
            "USER_ROLE_MUTUAL_EXCLUSION",
            "USER_ROLE_CO_OCCURRENCE",
            "ROLE_PERMISSION_CARDINALITY",
            "ROLE_PERMISSION_MUTUAL_EXCLUSION",
            "ROLE_PERMISSION_CO_OCCURRENCE");

    private static final Set<String> ALLOWED_UI_TYPES = Set.of("DIRECTORY", "MENU", "BUTTON");
    private static final Set<String> ALLOWED_HTTP_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> ALLOWED_ACCESS_POLICIES = Set.of("PUBLIC", "AUTHENTICATED", "PROTECTED");

    private final SystemResourcePersistencePort persistencePort;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配系统资源窄持久化端口、根部门资格策略、静态合规策略、当前操作者提供方与显式审计登记端口。
     *
     * <p>职责：聚焦系统登记、UI 权限目录树、受控接口映射与清单同步，不依赖组织部门或用户密码学组件。
     * <p>GRASP：高内聚（High Cohesion）与低耦合（Low Coupling）。
     *
     * @param persistencePort  系统资源持久化窄端口
     * @param ceilingPolicy    根部门管理资格保护策略
     * @param compliancePolicy 全局静态与角色-权限约束合规策略
     * @param operatorProvider 当前请求操作者提供方
     * @param auditRecorder    同事务业务变更审计登记端口
     */
    public SystemResourceGovernanceService(
            SystemResourcePersistencePort persistencePort,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.persistencePort = persistencePort;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 查询全部已登记业务系统及其六类约束开关状态与资源统计摘要。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public List<SystemSummaryItem> listSystems() {
        return persistencePort.listAllSystemSummaries();
    }

    /**
     * 新建接入业务系统并同事务初始化六类默认开启的 RBAC2 约束开关与顶层 {@code LOGIN} 根权限节点（{@code ID-01}）。
     *
     * <p>GRASP：创建者（Creator）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SYSTEM_CREATED", objectType = "SYSTEM")
    public SystemSummaryItem createSystem(CreateSystemCommand command) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        String code = requireNonBlank(command.code(), "系统编码不能为空");
        String name = requireNonBlank(command.name(), "系统中文名称不能为空");
        if (ConstraintOwnership.GLOBAL.equalsIgnoreCase(code)) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "系统编码 _global 保留给全局约束");
        }
        if (persistencePort.findSystemByCode(code).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "业务系统编码已存在: " + code);
        }
        SystemSummaryItem created = persistencePort.insertNewSystemWithDefaults(code, name, SIX_SWITCH_CATEGORIES);
        auditRecorder.recordMutation(
                String.valueOf(created.id()),
                "新建业务系统 " + code + "（" + name + "）",
                Map.of(),
                Map.of("code", code, "name", name, "status", "ENABLED"));
        return created;
    }

    /**
     * 修改已登记业务系统的中文名称并核对乐观锁版本号。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SYSTEM_UPDATED", objectType = "SYSTEM")
    public SystemSummaryItem updateSystem(UpdateSystemCommand command) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        String name = requireNonBlank(command.name(), "系统中文名称不能为空");
        SystemRecord sys = persistencePort.findSystemById(command.systemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        assertExpectedVersion(sys.version(), command.expectedVersion(), "业务系统版本已过期，请刷新后重试");
        SystemSummaryItem updated = persistencePort.updateSystemName(sys.id(), name);
        auditRecorder.recordMutation(
                String.valueOf(sys.id()),
                "更新业务系统名称 " + sys.code(),
                Map.of("name", sys.name()),
                Map.of("name", name));
        return updated;
    }

    /**
     * 启用已停用的业务系统并在提交前复核全系统静态约束合规性。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SYSTEM_ENABLED", objectType = "SYSTEM")
    public SystemSummaryItem enableSystem(long systemId, long expectedVersion) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        persistencePort.acquireGlobalCoordinationLock();
        SystemRecord sys = persistencePort.findSystemById(systemId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        assertExpectedVersion(sys.version(), expectedVersion, "业务系统版本已过期，请刷新后重试");
        SystemSummaryItem updated = persistencePort.markSystemEnabled(sys.id());
        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                persistencePort.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION);
        auditRecorder.recordMutation(
                String.valueOf(sys.id()),
                "启用业务系统 " + sys.code(),
                Map.of("status", sys.status()),
                Map.of("status", "ENABLED"));
        return updated;
    }

    /**
     * 停用非核心业务系统（守护 {@code rbac-center} 底座不可停用与最后可操作超级管理员）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "SYSTEM_DISABLED", objectType = "SYSTEM")
    public SystemSummaryItem disableSystem(long systemId, long expectedVersion) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        SystemRecord sys = persistencePort.findSystemById(systemId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        if ("rbac-center".equals(sys.code())) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心（rbac-center）为核心底座系统，禁止停用");
        }
        assertExpectedVersion(sys.version(), expectedVersion, "业务系统版本已过期，请刷新后重试");
        SystemSummaryItem updated = persistencePort.markSystemDisabled(sys.id());
        auditRecorder.recordMutation(
                String.valueOf(sys.id()),
                "停用业务系统 " + sys.code(),
                Map.of("status", sys.status()),
                Map.of("status", "DISABLED"));
        return updated;
    }

    /**
     * 查询指定业务系统的完整 UI 权限目录树与后端 API 关联目录。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public SystemResourceCatalogResult getSystemResourceCatalog(String systemCode) {
        return persistencePort.assembleCatalog(requireSystemByCode(systemCode));
    }

    /**
     * 在指定业务系统下新建目录、菜单或按钮节点，守住唯一 {@code LOGIN} 根与无环树不变式。
     *
     * <p>GRASP：创建者（Creator）与信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "UI_RESOURCE_CREATED", objectType = "UI_RESOURCE")
    public UiResourceCatalogItem createUiResource(CreateUiResourceCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootDepartmentOperator(actor);
        SystemRecord sys = requireSystemByCode(command.systemCode());
        String type = normalizeEnumValue(command.type(), ALLOWED_UI_TYPES, "UI 节点类型必须为 DIRECTORY、MENU 或 BUTTON");
        String code = requireNonBlank(command.code(), "UI 权限编码不能为空");
        String labelZh = requireNonBlank(command.labelZh(), "UI 中文名称不能为空");
        if (persistencePort.findUiResourceBySystemAndCode(sys.id(), code).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "同系统下 UI 权限编码已存在: " + code);
        }
        List<UiResourceRecord> existingNodes = persistencePort.listUiResourcesBySystem(sys.id());
        validateParentForUiNode(sys.id(), null, command.parentId(), type, code, existingNodes);

        UiResourceCatalogItem created = persistencePort.insertUiResource(sys, new NewUiResourceSpec(
                sys.id(),
                command.parentId(),
                type,
                code,
                blankToDefault(command.frontendName(), code),
                labelZh,
                trimToNull(command.frontendPath()),
                blankToDefault(command.descriptionZh(), labelZh)));
        auditRecorder.recordMutation(
                String.valueOf(created.id()),
                "新建 UI 权限节点 " + sys.code() + ":" + code,
                Map.of(),
                Map.of("systemCode", sys.code(), "code", code, "type", type, "labelZh", labelZh));
        return created;
    }

    /**
     * 更新现有 UI 权限树节点，阻断树环路及已赋权/已绑接口节点被降级为不可授权 {@code DIRECTORY}。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "UI_RESOURCE_UPDATED", objectType = "UI_RESOURCE")
    public UiResourceCatalogItem updateUiResource(UpdateUiResourceCommand command) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        persistencePort.acquireGlobalCoordinationLock();
        UiResourceRecord entity = persistencePort.findUiResourceById(command.resourceId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        assertExpectedVersion(entity.version(), command.expectedVersion(), "UI 权限节点已被并发修改，请刷新重试");
        SystemRecord sys = persistencePort.findSystemById(entity.systemId()).orElseThrow();

        String type = normalizeEnumValue(command.type(), ALLOWED_UI_TYPES, "UI 节点类型必须为 DIRECTORY、MENU 或 BUTTON");
        String labelZh = requireNonBlank(command.labelZh(), "UI 中文名称不能为空");
        if ("LOGIN".equals(entity.code()) && (command.parentId() != null || !"MENU".equals(type))) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "顶层 LOGIN 根节点必须保持无父节点的 MENU 类型");
        }
        if (entity.protectedCore() && !type.equals(entity.type())) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                    "权限中心核心自举界面节点禁止变更节点类型: " + entity.code());
        }
        if ("DIRECTORY".equals(type) && !"DIRECTORY".equals(entity.type())) {
            if (persistencePort.isUiResourceReferencedByRoleOrConstraint(entity.id())) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "该节点已被角色授权或约束规则引用，不能改为仅作分组的 DIRECTORY");
            }
            boolean hasApi = persistencePort.listUiApiBindingsBySystem(sys.id()).stream()
                    .anyMatch(m -> m.uiResourceId() == entity.id());
            if (hasApi) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "该节点已绑定后端 API 操作，不能改为不可授权的 DIRECTORY");
            }
        }
        List<UiResourceRecord> existingNodes = persistencePort.listUiResourcesBySystem(sys.id());
        if ("BUTTON".equals(type)) {
            boolean hasChildren = existingNodes.stream().anyMatch(n -> Objects.equals(n.parentId(), entity.id()));
            if (hasChildren) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "存在下级子节点的资源不能改为叶级 BUTTON 类型");
            }
        }
        validateParentForUiNode(sys.id(), entity.id(), command.parentId(), type, entity.code(), existingNodes);

        UiResourceCatalogItem updated = persistencePort.saveUpdatedUiResource(sys, new UpdatedUiResourceSpec(
                entity.id(),
                command.parentId(),
                type,
                blankToDefault(command.frontendName(), entity.code()),
                labelZh,
                trimToNull(command.frontendPath()),
                blankToDefault(command.descriptionZh(), labelZh)));
        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(), persistencePort.loadGlobalAdjacency(),
                null, null, null, BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION);
        auditRecorder.recordMutation(
                String.valueOf(entity.id()),
                "更新 UI 权限节点 " + sys.code() + ":" + entity.code(),
                Map.of("labelZh", entity.labelZh()),
                Map.of("labelZh", labelZh, "type", type));
        return updated;
    }

    /**
     * 启用已停用的 UI 权限节点并在提交前复核静态角色-权限约束合规性。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "UI_RESOURCE_ENABLED", objectType = "UI_RESOURCE")
    public UiResourceCatalogItem enableUiResource(long resourceId, long expectedVersion) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        persistencePort.acquireGlobalCoordinationLock();
        UiResourceRecord entity = persistencePort.findUiResourceById(resourceId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        assertExpectedVersion(entity.version(), expectedVersion, "UI 权限节点版本已过期，请刷新重试");
        SystemRecord sys = persistencePort.findSystemById(entity.systemId()).orElseThrow();

        UiResourceCatalogItem updated = persistencePort.markUiResourceEnabled(sys, entity.id());
        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                persistencePort.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION);
        auditRecorder.recordMutation(
                String.valueOf(entity.id()),
                "启用 UI 权限节点 " + sys.code() + ":" + entity.code(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED"));
        return updated;
    }

    /**
     * 停用现有 UI 权限节点，守护核心自举节点与最后可操作超级管理员底线。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "UI_RESOURCE_DISABLED", objectType = "UI_RESOURCE")
    public UiResourceCatalogItem disableUiResource(long resourceId, long expectedVersion) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        persistencePort.acquireGlobalCoordinationLock();
        UiResourceRecord entity = persistencePort.findUiResourceById(resourceId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        if (entity.protectedCore()) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心核心自举界面节点禁止停用: " + entity.code());
        }
        assertExpectedVersion(entity.version(), expectedVersion, "UI 权限节点版本已过期，请刷新重试");
        SystemRecord sys = persistencePort.findSystemById(entity.systemId()).orElseThrow();

        UiResourceCatalogItem updated = persistencePort.markUiResourceDisabled(sys, entity.id());
        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                persistencePort.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);
        auditRecorder.recordMutation(
                String.valueOf(entity.id()),
                "停用 UI 权限节点 " + sys.code() + ":" + entity.code(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED"));
        return updated;
    }

    /**
     * 物理删除已停用、无子节点、无角色/约束引用且不会使任何启用受保护接口悬空的 UI 节点。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "UI_RESOURCE_DELETED", objectType = "UI_RESOURCE")
    public void deleteUiResource(long resourceId) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        UiResourceRecord entity = persistencePort.findUiResourceById(resourceId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        if (entity.protectedCore() || "LOGIN".equals(entity.code())) {
            throw new BusinessException(BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "核心或 LOGIN 根权限节点禁止删除");
        }
        if (!"DISABLED".equals(entity.status())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "请先停用该 UI 权限节点后再执行删除");
        }
        boolean hasChildren = persistencePort.listUiResourcesBySystem(entity.systemId()).stream()
                .anyMatch(n -> Objects.equals(n.parentId(), entity.id()));
        if (hasChildren) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该节点下仍存在下级子节点，无法直接删除");
        }
        if (persistencePort.isUiResourceReferencedByRoleOrConstraint(resourceId)) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该节点仍被角色授权或约束规则引用，禁止物理删除");
        }
        persistencePort.deleteUiResourceAndMappings(entity.systemId(), resourceId);
        assertAllEnabledProtectedApisHaveGrantableBinding(entity.systemId());
        auditRecorder.recordMutation(
                String.valueOf(resourceId),
                "删除已停用 UI 权限节点 " + entity.code(),
                Map.of("code", entity.code(), "labelZh", entity.labelZh()),
                Map.of());
    }

    /**
     * 整组替换单个可授权界面节点（{@code MENU}/{@code BUTTON}）绑定的同系统受保护 API 操作集合。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "UI_API_MAPPINGS_REPLACED", objectType = "UI_API_MAPPING")
    public UiResourceCatalogItem replaceUiResourceApiMappings(long resourceId, Set<Long> apiOperationIds) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        UiResourceRecord ui = persistencePort.findUiResourceById(resourceId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        if ("DIRECTORY".equals(ui.type())) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "DIRECTORY 目录节点不可授权，不能绑定受保护后端接口");
        }
        SystemRecord sys = persistencePort.findSystemById(ui.systemId()).orElseThrow();
        Map<Long, ApiOperationRecord> systemApis = persistencePort.listApiOperationsBySystem(sys.id()).stream()
                .collect(Collectors.toMap(ApiOperationRecord::id, a -> a));

        Set<Long> targetApiIds = apiOperationIds == null ? Set.of() : new TreeSet<>(apiOperationIds);
        for (Long apiId : targetApiIds) {
            ApiOperationRecord api = systemApis.get(apiId);
            if (api == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "后端 API 不存在或不属于同一业务系统: " + apiId);
            }
            if (!"PROTECTED".equals(api.accessPolicy())) {
                throw new BusinessException(
                        BusinessErrorCode.INVALID_ARGUMENT,
                        "公开或仅需登录（" + api.accessPolicy() + "）的接口不适用界面权限映射: " + api.operationId());
            }
        }
        persistencePort.replaceMappingsForUiResource(sys.id(), ui.id(), targetApiIds);
        assertAllEnabledProtectedApisHaveGrantableBinding(sys.id());
        auditRecorder.recordMutation(
                String.valueOf(ui.id()),
                "更新界面节点接口绑定 " + sys.code() + ":" + ui.code(),
                Map.of(),
                Map.of("uiCode", ui.code(), "boundApiCount", targetApiIds.size()));
        return persistencePort.assembleCatalog(sys).uiNodes().stream()
                .filter(n -> n.id() == ui.id())
                .findFirst()
                .orElseThrow();
    }

    /**
     * 在同一事务内登记后端 API 操作并完成与同系统界面权限节点的关联校验与绑定（{@code RES-02}）。
     *
     * <p>GRASP：创建者（Creator）与信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "API_OPERATION_CREATED", objectType = "API_OPERATION")
    public ApiOperationCatalogItem createApiOperation(CreateApiOperationCommand command) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        SystemRecord sys = requireSystemByCode(command.systemCode());
        String operationId = requireNonBlank(command.operationId(), "接口 operationId 不能为空");
        String method = normalizeEnumValue(command.method(), ALLOWED_HTTP_METHODS, "HTTP 方法必须为 GET/POST/PUT/PATCH/DELETE");
        String pathTemplate = normalizePathTemplate(command.pathTemplate());
        String policy = normalizeEnumValue(
                command.accessPolicy(), ALLOWED_ACCESS_POLICIES, "访问策略必须为 PUBLIC、AUTHENTICATED 或 PROTECTED");
        boolean initialEnabled = command.initialState() == null || command.initialState() == ApiInitialState.ENABLED;

        if (persistencePort.findApiOperationBySystemAndOpId(sys.id(), operationId).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "同系统下 operationId 已存在: " + operationId);
        }
        assertUniqueMethodAndPathInSystem(sys.id(), null, method, pathTemplate);
        Set<Long> uiIds = command.boundUiResourceIds() == null ? Set.of() : new TreeSet<>(command.boundUiResourceIds());
        validateApiUiBindings(sys.id(), policy, initialEnabled, uiIds);

        NewApiOperationSpec spec = new NewApiOperationSpec(sys.id(), operationId, method, pathTemplate, policy, uiIds);
        ApiOperationCatalogItem created = initialEnabled
                ? persistencePort.insertEnabledApiOperation(sys, spec)
                : persistencePort.insertDisabledApiOperation(sys, spec);
        auditRecorder.recordMutation(
                String.valueOf(created.id()),
                "登记后端接口 " + sys.code() + ":" + operationId,
                Map.of(),
                Map.of("operationId", operationId, "method", method, "pathTemplate", pathTemplate, "accessPolicy", policy));
        return created;
    }

    /**
     * 在同一事务内更新后端 API 操作的方法、路径模板、访问策略及关联的界面权限节点集合。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "API_OPERATION_UPDATED", objectType = "API_OPERATION")
    public ApiOperationCatalogItem updateApiOperation(UpdateApiOperationCommand command) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        ApiOperationRecord api = persistencePort.findApiOperationById(command.apiId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标后端 API 操作不存在"));
        assertExpectedVersion(api.version(), command.expectedVersion(), "后端 API 版本已过期，请刷新重试");
        SystemRecord sys = persistencePort.findSystemById(api.systemId()).orElseThrow();

        String method = normalizeEnumValue(command.method(), ALLOWED_HTTP_METHODS, "HTTP 方法必须为 GET/POST/PUT/PATCH/DELETE");
        String pathTemplate = normalizePathTemplate(command.pathTemplate());
        String policy = normalizeEnumValue(
                command.accessPolicy(), ALLOWED_ACCESS_POLICIES, "访问策略必须为 PUBLIC、AUTHENTICATED 或 PROTECTED");
        Set<Long> uiIds = command.boundUiResourceIds() == null ? Set.of() : new TreeSet<>(command.boundUiResourceIds());
        if (api.protectedCore()) {
            if (!method.equals(api.method()) || !pathTemplate.equals(api.pathTemplate()) || !policy.equals(api.accessPolicy())) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                        "权限中心核心自举接口禁止修改方法、路由模板或访问策略: " + api.operationId());
            }
            if ("PROTECTED".equals(policy) && uiIds.isEmpty()) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                        "权限中心核心自举接口禁止清空全部界面权限映射: " + api.operationId());
            }
        }
        assertUniqueMethodAndPathInSystem(sys.id(), api.id(), method, pathTemplate);
        validateApiUiBindings(sys.id(), policy, api.enabled(), uiIds);

        ApiOperationCatalogItem updated = persistencePort.saveUpdatedApiOperation(
                sys, new UpdatedApiOperationSpec(api.id(), sys.id(), method, pathTemplate, policy, uiIds));
        auditRecorder.recordMutation(
                String.valueOf(api.id()),
                "更新后端接口与节点绑定 " + sys.code() + ":" + api.operationId(),
                Map.of(),
                Map.of("operationId", api.operationId(), "accessPolicy", policy, "boundUiCount", uiIds.size()));
        return updated;
    }

    /**
     * 启用已停用的后端 API 操作；若访问策略为 {@code PROTECTED}，要求已绑定至少一个同系统可授权界面节点。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "API_OPERATION_ENABLED", objectType = "API_OPERATION")
    public ApiOperationCatalogItem enableApiOperation(long apiId, long expectedVersion) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        ApiOperationRecord api = persistencePort.findApiOperationById(apiId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标后端 API 操作不存在"));
        assertExpectedVersion(api.version(), expectedVersion, "后端 API 版本已过期，请刷新重试");
        SystemRecord sys = persistencePort.findSystemById(api.systemId()).orElseThrow();

        Set<Long> boundUiIds = persistencePort.listUiApiBindingsBySystem(sys.id()).stream()
                .filter(m -> m.apiOperationId() == api.id())
                .map(UiApiBindingPair::uiResourceId)
                .collect(Collectors.toCollection(TreeSet::new));
        validateApiUiBindings(sys.id(), api.accessPolicy(), true, boundUiIds);

        ApiOperationCatalogItem updated = persistencePort.markApiOperationEnabled(sys, api.id());
        auditRecorder.recordMutation(
                String.valueOf(api.id()),
                "启用后端接口 " + sys.code() + ":" + api.operationId(),
                Map.of("enabled", false),
                Map.of("enabled", true));
        return updated;
    }

    /**
     * 停用后端 API 操作（守护核心自举接口与最后可操作超级管理员）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "API_OPERATION_DISABLED", objectType = "API_OPERATION")
    public ApiOperationCatalogItem disableApiOperation(long apiId, long expectedVersion) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        ApiOperationRecord api = persistencePort.findApiOperationById(apiId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标后端 API 操作不存在"));
        if (api.protectedCore()) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心核心自举接口禁止停用: " + api.operationId());
        }
        assertExpectedVersion(api.version(), expectedVersion, "后端 API 版本已过期，请刷新重试");
        SystemRecord sys = persistencePort.findSystemById(api.systemId()).orElseThrow();

        ApiOperationCatalogItem updated = persistencePort.markApiOperationDisabled(sys, api.id());
        auditRecorder.recordMutation(
                String.valueOf(api.id()),
                "停用后端接口 " + sys.code() + ":" + api.operationId(),
                Map.of("enabled", true),
                Map.of("enabled", false));
        return updated;
    }

    /**
     * 物理删除已停用且非核心保护的后端 API 操作登记及其映射记录。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "API_OPERATION_DELETED", objectType = "API_OPERATION")
    public void deleteApiOperation(long apiId) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        ApiOperationRecord api = persistencePort.findApiOperationById(apiId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标后端 API 操作不存在"));
        if (api.protectedCore()) {
            throw new BusinessException(BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心核心自举接口禁止删除");
        }
        if (api.enabled()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "请先停用该后端接口后再执行删除");
        }
        persistencePort.deleteApiOperationAndMappings(api.systemId(), api.id());
        auditRecorder.recordMutation(
                String.valueOf(apiId),
                "删除已停用后端接口 " + api.operationId(),
                Map.of("operationId", api.operationId()),
                Map.of());
    }

    /**
     * 只读预演系统资源与接口映射清单导入，输出增改差异与逐条冲突诊断。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public ManifestPreviewResult previewSystemManifest(SystemManifestCommand command) {
        SystemRecord sys = requireSystemByCode(command.systemCode());
        return evaluateManifestPlan(sys, command);
    }

    /**
     * 在单事务内原子同步业务系统资源与接口清单；任一条目冲突时整笔回滚并指明具体错误条目。
     *
     * <p>GRASP：控制器/用例协调者（Controller）与信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "SYSTEM_MANIFEST_SYNCED", objectType = "SYSTEM_MANIFEST")
    public SystemResourceCatalogResult syncSystemManifest(SystemManifestCommand command) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        persistencePort.acquireGlobalCoordinationLock();
        SystemRecord sys = requireSystemByCode(command.systemCode());
        assertManifestDoesNotTamperProtectedCoreApis(sys.id(), command.apiOperations());
        ManifestPreviewResult preview = evaluateManifestPlan(sys, command);
        if (!preview.valid()) {
            ManifestValidationIssue first = preview.issues().get(0);
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "清单校验未通过 [" + first.itemType() + " " + first.identifier() + "]: " + first.reasonZh(),
                    Map.of("issues", preview.issues()));
        }

        List<ManifestUiItem> uiList = command.uiResources() == null ? List.of() : command.uiResources();
        List<ManifestApiItem> apiList = command.apiOperations() == null ? List.of() : command.apiOperations();
        Set<String> existingCodes = persistencePort.listUiResourcesBySystem(sys.id()).stream()
                .map(UiResourceRecord::code)
                .collect(Collectors.toSet());
        List<ManifestUiItem> orderedUi = topologicalOrderManifestUi(uiList, existingCodes);

        persistencePort.persistValidatedManifest(sys, orderedUi, apiList);
        assertAllEnabledProtectedApisHaveGrantableBinding(sys.id());
        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                persistencePort.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION);

        auditRecorder.recordMutation(
                sys.code(),
                "原子同步业务系统资源清单 " + sys.code(),
                Map.of(),
                Map.of(
                        "addedUi", preview.addedUiCodes().size(),
                        "updatedUi", preview.updatedUiCodes().size(),
                        "addedApi", preview.addedApiOperationIds().size(),
                        "updatedApi", preview.updatedApiOperationIds().size()));
        return persistencePort.assembleCatalog(persistencePort.findSystemById(sys.id()).orElseThrow());
    }

    /** 按编码获取业务系统记录，不存在时抛出 {@code SYSTEM_NOT_FOUND}。 */
    private SystemRecord requireSystemByCode(String systemCode) {
        String code = requireNonBlank(systemCode, "业务系统编码不能为空");
        return persistencePort.findSystemByCode(code)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + code));
    }

    /** 校验新建或编辑 UI 节点时的父节点合法性：唯一 {@code LOGIN} 根、非 {@code BUTTON} 父节点与零环路。 */
    private static void validateParentForUiNode(
            long systemId,
            Long selfId,
            Long parentId,
            String type,
            String code,
            List<UiResourceRecord> existingNodes) {
        Map<Long, UiResourceRecord> byId = existingNodes.stream()
                .collect(Collectors.toMap(UiResourceRecord::id, n -> n));
        if (parentId == null) {
            if (!"LOGIN".equals(code) || !"MENU".equals(type)) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "仅系统唯一根入口 LOGIN（MENU）允许无父节点");
            }
            boolean otherRootExists = existingNodes.stream()
                    .anyMatch(n -> n.parentId() == null && !Objects.equals(n.id(), selfId));
            if (otherRootExists) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "当前系统已存在顶层根权限节点");
            }
            return;
        }
        UiResourceRecord parent = byId.get(parentId);
        if (parent == null || parent.systemId() != systemId) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "指定的上级父权限节点不存在或不属于当前业务系统");
        }
        if ("BUTTON".equals(parent.type())) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "按钮（BUTTON）为叶级操作节点，禁止在其下挂载子节点");
        }
        if (selfId != null) {
            Long cursor = parentId;
            Set<Long> seen = new HashSet<>();
            while (cursor != null && seen.add(cursor)) {
                if (Objects.equals(cursor, selfId)) {
                    throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "不能将节点或其下级后代设为自身父节点");
                }
                UiResourceRecord p = byId.get(cursor);
                cursor = p == null ? null : p.parentId();
            }
        }
    }

    /** 核验后端 API 与同系统可授权界面节点绑定完备性。 */
    private void validateApiUiBindings(long systemId, String accessPolicy, boolean enabled, Set<Long> boundUiIds) {
        if (!"PROTECTED".equals(accessPolicy)) {
            if (!boundUiIds.isEmpty()) {
                throw new BusinessException(
                        BusinessErrorCode.INVALID_ARGUMENT,
                        "访问策略为 " + accessPolicy + " 的公开或仅需认证接口不适用界面权限映射，请清空绑定节点");
            }
            return;
        }
        if (enabled && boundUiIds.isEmpty()) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT, "处于启用状态的受保护（PROTECTED）接口必须至少绑定一个同系统菜单或按钮节点");
        }
        Map<Long, UiResourceRecord> systemUi = persistencePort.listUiResourcesBySystem(systemId).stream()
                .collect(Collectors.toMap(UiResourceRecord::id, u -> u));
        for (Long uiId : boundUiIds) {
            UiResourceRecord node = systemUi.get(uiId);
            if (node == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "绑定的 UI 权限节点不存在或不属于同一业务系统: " + uiId);
            }
            if ("DIRECTORY".equals(node.type())) {
                throw new BusinessException(
                        BusinessErrorCode.INVALID_ARGUMENT, "目录（DIRECTORY）节点不可授权，不能作为接口的权限推导来源: " + node.code());
            }
        }
    }

    /** 反向复核系统内全部启用态 {@code PROTECTED} 接口均仍保有至少一个可授权界面节点绑定，优先守护 {@code protected_core} 核心自举接口。 */
    private void assertAllEnabledProtectedApisHaveGrantableBinding(long systemId) {
        Map<Long, UiResourceRecord> uiById = persistencePort.listUiResourcesBySystem(systemId).stream()
                .collect(Collectors.toMap(UiResourceRecord::id, u -> u));
        Map<Long, Set<Long>> grantableUiByApi = new HashMap<>();
        for (UiApiBindingPair m : persistencePort.listUiApiBindingsBySystem(systemId)) {
            UiResourceRecord ui = uiById.get(m.uiResourceId());
            if (ui != null && !"DIRECTORY".equals(ui.type())) {
                grantableUiByApi.computeIfAbsent(m.apiOperationId(), k -> new HashSet<>()).add(ui.id());
            }
        }
        List<ApiOperationRecord> systemApis = persistencePort.listApiOperationsBySystem(systemId);
        for (ApiOperationRecord api : systemApis) {
            if (api.protectedCore() && api.enabled() && "PROTECTED".equals(api.accessPolicy())
                    && grantableUiByApi.getOrDefault(api.id(), Set.of()).isEmpty()) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                        "操作将剥夺权限中心核心自举接口「" + api.operationId() + "」的全部可授权界面权限映射");
            }
        }
        for (ApiOperationRecord api : systemApis) {
            if (api.enabled() && "PROTECTED".equals(api.accessPolicy())
                    && grantableUiByApi.getOrDefault(api.id(), Set.of()).isEmpty()) {
                throw new BusinessException(
                        BusinessErrorCode.CONFLICT,
                        "操作将使启用中的受保护接口「" + api.operationId() + "」失去全部可授权菜单/按钮绑定，请先停用该接口或为其保留其他绑定");
            }
        }
    }

    /**
     * 拦截资源清单同步对现有核心自举接口（{@code protected_core = true}）的停用、路由/策略篡改或清空全部映射操作。
     *
     * <p>职责：确保通过批量清单同步剥夺核心自举 API 映射时精确返回 {@code 409 PROTECTED_CORE_MODIFICATION_FORBIDDEN}（{@code RES-02}）。
     * <p>GRASP：信息专家（Information Expert）。依据系统现有 {@link ApiOperationRecord#protectedCore()} 元数据前置拦截高危核心接口变更。
     */
    private void assertManifestDoesNotTamperProtectedCoreApis(long systemId, List<ManifestApiItem> apiList) {
        if (apiList == null || apiList.isEmpty()) {
            return;
        }
        Map<String, ApiOperationRecord> existingByOpId = persistencePort.listApiOperationsBySystem(systemId).stream()
                .collect(Collectors.toMap(ApiOperationRecord::operationId, a -> a, (a, b) -> a, LinkedHashMap::new));
        for (ManifestApiItem item : apiList) {
            if (item == null || item.operationId() == null || item.operationId().isBlank()) {
                continue;
            }
            ApiOperationRecord old = existingByOpId.get(item.operationId().trim());
            if (old == null || !old.protectedCore()) {
                continue;
            }
            boolean enabled = item.status() == null || item.status().isBlank()
                    || "ENABLED".equalsIgnoreCase(item.status().trim());
            if (!enabled) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                        "清单不能停用权限中心核心自举接口: " + old.operationId());
            }
            String method = item.method() == null ? "" : item.method().trim().toUpperCase(Locale.ROOT);
            String rawPath = item.pathTemplate() == null ? "" : item.pathTemplate().trim().replaceAll("/+", "/");
            String normPath = (rawPath.length() > 1 && rawPath.endsWith("/"))
                    ? rawPath.substring(0, rawPath.length() - 1)
                    : rawPath;
            String policy = item.accessPolicy() == null ? "" : item.accessPolicy().trim().toUpperCase(Locale.ROOT);
            if (!method.equalsIgnoreCase(old.method())
                    || !normPath.equals(old.pathTemplate())
                    || !policy.equalsIgnoreCase(old.accessPolicy())) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                        "清单不能修改权限中心核心自举接口的方法、路由模板或访问策略: " + old.operationId());
            }
            boolean hasAnyBoundUi = item.boundUiCodes() != null
                    && item.boundUiCodes().stream().anyMatch(c -> c != null && !c.isBlank());
            if ("PROTECTED".equals(old.accessPolicy()) && !hasAnyBoundUi) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                        "清单不能清空权限中心核心自举接口的全部界面权限映射: " + old.operationId());
            }
        }
    }

    /** 校验同系统内 {@code (method, pathTemplate)} 唯一性。 */
    private void assertUniqueMethodAndPathInSystem(long systemId, Long excludeApiId, String method, String pathTemplate) {
        for (ApiOperationRecord existing : persistencePort.listApiOperationsBySystem(systemId)) {
            if (excludeApiId != null && Objects.equals(existing.id(), excludeApiId)) {
                continue;
            }
            if (existing.method().equalsIgnoreCase(method) && existing.pathTemplate().equals(pathTemplate)) {
                throw new BusinessException(
                        BusinessErrorCode.CONFLICT, "同系统下已存在相同 HTTP 方法与路径模板的接口: " + method + " " + pathTemplate);
            }
        }
    }

    /** 零写库副作用生成系统资源清单差异与逐条校验冲突报告。 */
    private ManifestPreviewResult evaluateManifestPlan(SystemRecord sys, SystemManifestCommand command) {
        List<ManifestUiItem> uiList = command.uiResources() == null ? List.of() : command.uiResources();
        List<ManifestApiItem> apiList = command.apiOperations() == null ? List.of() : command.apiOperations();
        List<ManifestValidationIssue> issues = new ArrayList<>();

        Map<String, UiResourceRecord> existingUi = persistencePort.listUiResourcesBySystem(sys.id()).stream()
                .collect(Collectors.toMap(UiResourceRecord::code, u -> u, (a, b) -> a, LinkedHashMap::new));
        Map<String, ApiOperationRecord> existingApi = persistencePort.listApiOperationsBySystem(sys.id()).stream()
                .collect(Collectors.toMap(ApiOperationRecord::operationId, a -> a, (a, b) -> a, LinkedHashMap::new));

        Map<String, ManifestUiItem> declaredUiByCode = new LinkedHashMap<>();
        List<String> addedUi = new ArrayList<>();
        List<String> updatedUi = new ArrayList<>();
        List<String> unchangedUi = new ArrayList<>();

        for (ManifestUiItem item : uiList) {
            String code = item.code() == null ? "" : item.code().trim();
            if (code.isEmpty()) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", "(空编码)", "UI 节点 code 不能为空"));
                continue;
            }
            if (declaredUiByCode.putIfAbsent(code, item) != null) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "清单中存在重复的 UI 节点编码"));
                continue;
            }
            String type = item.type() == null ? "" : item.type().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_UI_TYPES.contains(type)) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "type 必须为 DIRECTORY、MENU 或 BUTTON"));
            }
            if (item.labelZh() == null || item.labelZh().isBlank()) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "labelZh 中文名称不能为空"));
            }
            String st = (item.status() == null || item.status().isBlank()) ? "ENABLED" : item.status().trim().toUpperCase(Locale.ROOT);
            if (!"ENABLED".equals(st) && !"DISABLED".equals(st)) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "status 必须为 ENABLED 或 DISABLED"));
            }
            UiResourceRecord old = existingUi.get(code);
            if (old == null) {
                addedUi.add(code);
            } else {
                if (old.protectedCore() && "DISABLED".equals(st)) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "核心保护节点禁止通过清单停用"));
                }
                if ("DIRECTORY".equals(type) && !"DIRECTORY".equals(old.type())
                        && persistencePort.isUiResourceGrantedToAnyRole(old.id())) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "该节点已存在角色直接授权，不能改为 DIRECTORY"));
                }
                boolean same = Objects.equals(old.type(), type)
                        && Objects.equals(old.labelZh(), item.labelZh() == null ? "" : item.labelZh().trim())
                        && Objects.equals(old.status(), st)
                        && Objects.equals(old.frontendPath(), trimToNull(item.frontendPath()));
                if (same) {
                    unchangedUi.add(code);
                } else {
                    updatedUi.add(code);
                }
            }
        }

        Map<String, String> effectiveTypeByCode = new HashMap<>();
        Map<String, String> parentByCode = new HashMap<>();
        existingUi.forEach((c, u) -> {
            effectiveTypeByCode.put(c, u.type());
            if (u.parentId() != null) {
                existingUi.values().stream()
                        .filter(p -> Objects.equals(p.id(), u.parentId()))
                        .findFirst()
                        .ifPresent(p -> parentByCode.put(c, p.code()));
            }
        });
        declaredUiByCode.forEach((c, item) -> {
            if (item.type() != null) {
                effectiveTypeByCode.put(c, item.type().trim().toUpperCase(Locale.ROOT));
            }
            String pCode = item.parentCode() == null ? "" : item.parentCode().trim();
            if (pCode.isEmpty()) {
                parentByCode.remove(c);
            } else {
                parentByCode.put(c, pCode);
            }
        });

        if (!effectiveTypeByCode.containsKey("LOGIN")) {
            issues.add(new ManifestValidationIssue("UI_RESOURCE", "LOGIN", "系统必须包含顶层 LOGIN 根权限节点"));
        }
        for (Map.Entry<String, ManifestUiItem> entry : declaredUiByCode.entrySet()) {
            String c = entry.getKey();
            String pCode = parentByCode.get(c);
            if (pCode == null) {
                if (!"LOGIN".equals(c)) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "非 LOGIN 节点必须指定上级 parentCode"));
                }
            } else if ("LOGIN".equals(c)) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "顶层 LOGIN 根节点不能设置 parentCode"));
            } else if (!effectiveTypeByCode.containsKey(pCode)) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "引用的上级父节点不存在: " + pCode));
            } else if ("BUTTON".equals(effectiveTypeByCode.get(pCode))) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "上级父节点 " + pCode + " 为 BUTTON，不能挂载子节点"));
            }
        }
        for (String c : declaredUiByCode.keySet()) {
            Set<String> seen = new HashSet<>();
            String cur = c;
            while (cur != null) {
                if (!seen.add(cur)) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "父子引用关系形成环路"));
                    break;
                }
                cur = parentByCode.get(cur);
            }
        }

        List<String> untouchedExistingUi = existingUi.keySet().stream()
                .filter(c -> !declaredUiByCode.containsKey(c))
                .toList();

        Set<String> seenOpIds = new HashSet<>();
        Set<String> seenRoutes = new HashSet<>();
        List<String> addedApi = new ArrayList<>();
        List<String> updatedApi = new ArrayList<>();
        int totalMappings = 0;

        for (ManifestApiItem api : apiList) {
            String opId = api.operationId() == null ? "" : api.operationId().trim();
            if (opId.isEmpty()) {
                issues.add(new ManifestValidationIssue("API_OPERATION", "(空operationId)", "operationId 不能为空"));
                continue;
            }
            if (!seenOpIds.add(opId)) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "清单中存在重复的 operationId"));
                continue;
            }
            String method = api.method() == null ? "" : api.method().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_HTTP_METHODS.contains(method)) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "HTTP 方法必须为 GET/POST/PUT/PATCH/DELETE"));
            }
            String path = api.pathTemplate() == null ? "" : api.pathTemplate().trim();
            if (path.isEmpty() || !path.startsWith("/")) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "pathTemplate 必须以 / 开头"));
            }
            if (!seenRoutes.add(method + " " + path)) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "清单内存在重复的 HTTP 方法与路径模板: " + method + " " + path));
            }
            String policy = api.accessPolicy() == null ? "" : api.accessPolicy().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_ACCESS_POLICIES.contains(policy)) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "accessPolicy 必须为 PUBLIC、AUTHENTICATED 或 PROTECTED"));
            }
            boolean enabled = api.status() == null || api.status().isBlank() || "ENABLED".equalsIgnoreCase(api.status().trim());
            List<String> uiCodes = api.boundUiCodes() == null ? List.of() : api.boundUiCodes().stream()
                    .filter(c -> c != null && !c.isBlank())
                    .map(String::trim)
                    .distinct()
                    .toList();
            totalMappings += uiCodes.size();

            if (!"PROTECTED".equals(policy) && !uiCodes.isEmpty()) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, policy + " 接口不适用界面节点映射，boundUiCodes 须为空"));
            }
            if ("PROTECTED".equals(policy) && enabled && uiCodes.isEmpty()) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "启用态 PROTECTED 接口必须至少关联一个 MENU 或 BUTTON 节点"));
            }
            for (String uc : uiCodes) {
                String t = effectiveTypeByCode.get(uc);
                if (t == null) {
                    issues.add(new ManifestValidationIssue("API_OPERATION", opId, "关联的 UI 权限编码不存在: " + uc));
                } else if ("DIRECTORY".equals(t)) {
                    issues.add(new ManifestValidationIssue("API_OPERATION", opId, "关联的 UI 节点 " + uc + " 为 DIRECTORY，不可作为授权来源"));
                }
            }
            ApiOperationRecord oldApi = existingApi.get(opId);
            if (oldApi != null) {
                if (oldApi.protectedCore()) {
                    if (!enabled) {
                        issues.add(new ManifestValidationIssue("API_OPERATION", opId, "核心自举接口禁止通过清单停用"));
                    }
                    if (!method.equalsIgnoreCase(oldApi.method())
                            || !path.equals(oldApi.pathTemplate())
                            || !policy.equalsIgnoreCase(oldApi.accessPolicy())) {
                        issues.add(new ManifestValidationIssue("API_OPERATION", opId, "核心自举接口禁止通过清单修改方法、路由模板或访问策略"));
                    }
                    if ("PROTECTED".equals(oldApi.accessPolicy()) && uiCodes.isEmpty()) {
                        issues.add(new ManifestValidationIssue("API_OPERATION", opId, "核心自举接口禁止通过清单清空界面权限映射"));
                    }
                }
                updatedApi.add(opId);
            } else {
                addedApi.add(opId);
            }
        }

        return new ManifestPreviewResult(
                sys.code(),
                issues.isEmpty(),
                List.copyOf(addedUi),
                List.copyOf(updatedUi),
                List.copyOf(unchangedUi),
                List.copyOf(untouchedExistingUi),
                List.copyOf(addedApi),
                List.copyOf(updatedApi),
                totalMappings,
                List.copyOf(issues));
    }

    /** 按父节点先于子节点的拓扑顺序排列清单中的 UI 资源声明项。 */
    private static List<ManifestUiItem> topologicalOrderManifestUi(
            List<ManifestUiItem> items,
            Set<String> preExistingCodes) {
        List<ManifestUiItem> ordered = new ArrayList<>(items.size());
        Set<String> resolved = new HashSet<>(preExistingCodes);
        Deque<ManifestUiItem> queue = new ArrayDeque<>(items);
        int guard = items.size() * items.size() + 10;
        while (!queue.isEmpty() && guard-- > 0) {
            ManifestUiItem cur = queue.pollFirst();
            String p = cur.parentCode() == null ? "" : cur.parentCode().trim();
            if (p.isEmpty() || resolved.contains(p)) {
                ordered.add(cur);
                resolved.add(cur.code().trim());
            } else {
                queue.addLast(cur);
            }
        }
        ordered.addAll(queue);
        return ordered;
    }

    /** 校验非空白字符串并返回修剪后的结果。 */
    private static String requireNonBlank(String val, String errZh) {
        if (val == null || val.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, errZh);
        }
        return val.trim();
    }

    /** 将空白字符串规范化为 {@code null}。 */
    private static String trimToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }

    /** 字符串为空白时返回回退默认值。 */
    private static String blankToDefault(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    /** 校验并规范化有限枚举取值字符串。 */
    private static String normalizeEnumValue(String raw, Set<String> allowed, String errZh) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, errZh);
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(up)) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, errZh);
        }
        return up;
    }

    /** 规范化后端接口路径模板并确保以 {@code /} 开头。 */
    private static String normalizePathTemplate(String raw) {
        String p = requireNonBlank(raw, "接口路径模板 pathTemplate 不能为空").replaceAll("/+", "/");
        if (!p.startsWith("/")) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "接口路径模板必须以 / 开头");
        }
        if (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /** 核对实体当前乐观锁版本与预期版本一致。 */
    private static void assertExpectedVersion(long actual, long expected, String errZh) {
        if (actual != expected) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, errZh);
        }
    }
}
