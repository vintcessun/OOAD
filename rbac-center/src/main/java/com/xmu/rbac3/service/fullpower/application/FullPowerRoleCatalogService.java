package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerComplianceGateway;
import com.xmu.rbac3.service.fullpower.domain.FullPowerConstraintRule;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRole;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleCatalogLoader;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleHierarchy;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort.FullPowerRoleSystemGrantSnapshot;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort.FullPowerSystemConstraintsSnapshot;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.GlobalRoleHierarchyResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.HierarchyEdgeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.UiGrantNodeView;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * FullPower 角色、继承图与约束规则集合目录服务（遵循 {@code fullpower-pattern.md}：尚无单个领域实例时的集合加载、新建、协作者重附加与公共视图转换中心）。
 */
public class FullPowerRoleCatalogService {

    private final FullPowerRoleCatalogLoader loader;
    private final FullPowerRolePersistencePort persistencePort;
    private final FullPowerComplianceGateway complianceGateway;
    private final CurrentOperatorProvider operatorProvider;
    private final FullPowerRoleCollaborators collaborators;

    /**
     * 装配目录加载器、角色持久化端口、业务合规网关与当前操作者提供者，并封装不含隐式线程上下文的 {@link FullPowerRoleCollaborators}。
     *
     * <p>职责：确保每次从数据库或缓存恢复满血角色、继承图或约束对象时统一附加纯净的 {@code transient} 协作者，并提取显式 {@link OperatorContext}。
     * <p>GRASP：创建者（Creator）与纯虚构（Pure Fabrication）。
     *
     * @param loader            满血角色与约束对象加载器
     * @param persistencePort   FullPower 角色与约束持久化端口
     * @param complianceGateway FullPower 业务合规与上界网关
     * @param operatorProvider  当前请求操作者提供者
     */
    public FullPowerRoleCatalogService(
            FullPowerRoleCatalogLoader loader,
            FullPowerRolePersistencePort persistencePort,
            FullPowerComplianceGateway complianceGateway,
            CurrentOperatorProvider operatorProvider) {
        this.loader = loader;
        this.persistencePort = persistencePort;
        this.complianceGateway = complianceGateway;
        this.operatorProvider = operatorProvider;
        this.collaborators = new FullPowerRoleCollaborators(persistencePort, complianceGateway);
    }

    /**
     * 返回供满血角色、继承图与约束对象重附加的协作者集合（只读访问器，供序列化恢复测试与目录装配复用）。
     *
     * <p>职责：暴露不含线程上下文提供者的纯协作者集合。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 满血角色与约束协作者集合
     */
    public FullPowerRoleCollaborators collaborators() {
        return collaborators;
    }

    /**
     * 从当前请求安全上下文显式提取已认证操作者，供应用层以方法参数传入满血领域行为。
     *
     * <p>职责：将线程上下文读取收敛在应用边界，避免满血领域对象隐式访问线程上下文。
     * <p>GRASP：低耦合（Low Coupling）。
     *
     * @return 当前已认证操作者上下文
     */
    public OperatorContext requireCurrentOperator() {
        return operatorProvider.requireCurrentOperator();
    }

    /**
     * 只读加载全局满血角色继承图并挂载协作者。
     *
     * <p>职责：从加载器还原 {@link FullPowerRoleHierarchy} 并执行 {@code reattachCollaborators}。
     * <p>GRASP：创建者（Creator）。
     *
     * @return 已附加协作者的满血角色继承图对象
     */
    public FullPowerRoleHierarchy loadHierarchy() {
        return loader.loadHierarchy().reattachCollaborators(collaborators);
    }

    /**
     * 核验传入操作者的根部门写资格并获取 L3 全局图协调锁后，加载已附加协作者的满血角色继承图对象。
     *
     * <p>职责：保证并发继承图变更前已获得事务协调悲观锁。
     * <p>GRASP：创建者（Creator）与保护变化（Protected Variations）。
     *
     * @param actor 当前已认证操作者上下文
     * @return 已锁定并附加协作者的满血角色继承图对象
     */
    public FullPowerRoleHierarchy loadLockedHierarchy(OperatorContext actor) {
        complianceGateway.assertRootOperatorAndSuperAdminProtection(actor, false);
        persistencePort.lockGlobalGraph();
        return loader.loadHierarchy().reattachCollaborators(collaborators);
    }

    /**
     * 加悲观行锁按角色主键加载满血角色对象并挂载协作者。
     *
     * <p>职责：为角色系统赋权替换提供已锁定的满血角色实例。
     * <p>GRASP：创建者（Creator）。
     *
     * @param roleId 角色主键 ID
     * @return 已附加协作者的满血角色对象
     */
    public FullPowerRole loadRoleForUpdate(long roleId) {
        return loader.loadRoleForUpdate(roleId).reattachCollaborators(collaborators);
    }

    /**
     * 将满血角色继承图领域对象投影为公共入站用例视图 {@link GlobalRoleHierarchyResult}。
     *
     * <p>职责：在应用层完成满血领域图节点/有向边到公共用例结果的转换。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param hierarchy 满血角色继承图领域对象
     * @return 全局角色继承 DAG 公共视图
     */
    public GlobalRoleHierarchyResult toHierarchyResult(FullPowerRoleHierarchy hierarchy) {
        List<RoleNodeItem> nodes = hierarchy.roleNodes().stream()
                .map(n -> new RoleNodeItem(
                        n.id(), n.code(), n.name(), n.description(),
                        n.status().name(), n.builtin(), n.closureVersion(), n.version()))
                .toList();
        List<HierarchyEdgeItem> edges = hierarchy.edges().stream()
                .map(e -> new HierarchyEdgeItem(e.seniorRoleId(), e.juniorRoleId(), e.effective()))
                .toList();
        return new GlobalRoleHierarchyResult(nodes, edges);
    }

    /**
     * 查询角色在指定业务系统的只读赋权与溯源快照并转换为公共入站用例视图。
     *
     * <p>职责：隔离 {@link FullPowerRoleSystemGrantSnapshot} 与 {@link RoleSystemGrantViewResult}。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统编码
     * @return 角色系统赋权与溯源视图
     */
    public RoleHierarchyGrantUseCase.RoleSystemGrantViewResult viewRoleSystemGrants(long roleId, String systemCode) {
        return toGrantViewResult(persistencePort.buildRoleSystemGrantSnapshot(roleId, systemCode));
    }

    /**
     * 将 FullPower 领域角色系统赋权快照映射为公共入站用例视图结果。
     *
     * <p>职责：统一角色赋权只读查询与整组替换返回值的 DTO 转换逻辑。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param snap FullPower 领域角色系统赋权快照
     * @return 角色系统赋权公共视图结果
     */
    public RoleSystemGrantViewResult toGrantViewResult(FullPowerRoleSystemGrantSnapshot snap) {
        List<UiGrantNodeView> tree = snap.uiTree().stream()
                .map(n -> new UiGrantNodeView(
                        n.id(), n.parentId(), n.type(), n.code(), n.labelZh(),
                        n.status(), n.protectedCore(), n.directGranted(), n.effective(), n.provenancePaths()))
                .toList();
        return new RoleSystemGrantViewResult(
                snap.roleId(),
                snap.roleCode(),
                snap.roleName(),
                snap.systemCode(),
                snap.strongVersionTag(),
                snap.directUiResourceIds(),
                snap.effectiveUiResourceIds(),
                snap.derivedApiOperationIds(),
                tree);
    }

    /**
     * 查询业务系统的约束总开关与规则列表快照并映射为公共入站用例视图。
     *
     * <p>职责：隔离 {@link FullPowerSystemConstraintsSnapshot} 与公共视图 DTO。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param systemCode      业务系统编码
     * @param dimensionFilter 可选的维度过滤参数
     * @return 系统约束总览视图
     */
    public ConstraintManagementUseCase.SystemConstraintsViewResult viewSystemConstraints(
            String systemCode, String dimensionFilter) {
        FullPowerSystemConstraintsSnapshot snap =
                persistencePort.querySystemConstraintsSnapshot(systemCode, dimensionFilter);
        return new ConstraintManagementUseCase.SystemConstraintsViewResult(
                snap.systemId(), snap.systemCode(), snap.systemName(), snap.switches(), snap.rules());
    }

    /**
     * 按主键加载满血约束规则对象并挂载协作者。
     *
     * <p>职责：还原 {@link FullPowerConstraintRule} 实例并绑定协作者。
     * <p>GRASP：创建者（Creator）。
     *
     * @param constraintId 约束规则主键 ID
     * @return 已附加协作者的满血约束规则对象
     */
    public FullPowerConstraintRule loadConstraint(long constraintId) {
        return loader.loadConstraint(constraintId).reattachCollaborators(collaborators);
    }

    /**
     * 协调尚不存在单个实例时的约束规则创建、落库与存量静态合规复核。
     *
     * <p>职责：校验根部门资格与规则结构定义，申请 L3 协调锁落库规则，并在静态变更期规则场景委托合规网关复核现存数据。
     * <p>GRASP：创建者（Creator）。尚无现有规则实例时由集合级目录服务承接创建行为。
     *
     * @param cmd 创建约束规则命令
     * @return 已落库的约束规则规约
     */
    public ConstraintRuleSpec createNewConstraint(ConstraintManagementUseCase.CreateConstraintCommand cmd) {
        OperatorContext actor = requireCurrentOperator();
        complianceGateway.assertRootOperatorAndSuperAdminProtection(actor, false);
        ConstraintDimension dim = parseDim(cmd.dimension());
        ConstraintKind kind = parseKind(cmd.kind());
        ConstraintRuleSpec draft = new ConstraintRuleSpec(
                null, 0L, cmd.systemCode(), cmd.code().trim(), cmd.name().trim(), cmd.description(),
                dim, kind, cmd.scope().trim(), cmd.minCount(), cmd.maxCount(), true, 0L,
                cmd.targetRoleId(),
                cmd.memberRoleIds() == null ? Set.of() : Set.copyOf(cmd.memberRoleIds()),
                cmd.antecedentRoleId(),
                cmd.consequentRoleIds() == null ? Set.of() : Set.copyOf(cmd.consequentRoleIds()),
                cmd.targetUiResourceId(),
                cmd.memberUiResourceIds() == null ? Set.of() : Set.copyOf(cmd.memberUiResourceIds()),
                cmd.antecedentUiResourceId(),
                cmd.consequentUiResourceIds() == null ? Set.of() : Set.copyOf(cmd.consequentUiResourceIds()));
        complianceGateway.validateConstraintDefinition(draft);
        persistencePort.lockGlobalGraph();
        ConstraintRuleSpec saved = persistencePort.insertNewConstraint(draft);
        if (complianceGateway.isStaticMutationRule(saved)) {
            BusinessErrorCode err = dim == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            complianceGateway.assertAllSystemsStaticAndRolePermCompliant(
                    persistencePort.loadGlobalAdjacency(), null, null, null, err);
        }
        return saved;
    }

    /**
     * 切换业务系统的单类约束总开关目标状态，并在开启开关时复核现存静态合规。
     *
     * <p>职责：校验根部门资格、申请 L3 协调锁更新系统开关并执行存量静态检查。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。
     *
     * @param command 切换系统约束类别开关命令
     * @return 更新后该系统的全部 6 类约束开关状态映射
     */
    public Map<String, Boolean> toggleSwitch(ConstraintManagementUseCase.ToggleSystemSwitchCommand command) {
        complianceGateway.assertRootOperatorAndSuperAdminProtection(requireCurrentOperator(), false);
        persistencePort.lockGlobalGraph();
        Map<String, Boolean> switches = persistencePort.toggleSystemSwitch(
                command.systemId(), command.category(), command.enabled(), command.expectedVersion());
        if (command.enabled()) {
            BusinessErrorCode err = command.category().startsWith("ROLE_PERMISSION")
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            complianceGateway.assertAllSystemsStaticAndRolePermCompliant(
                    persistencePort.loadGlobalAdjacency(), null, null, null, err);
        }
        return switches;
    }

    /**
     * 解析约束维度枚举，非法输入快速失败返回 {@code INVALID_CONSTRAINT_DEFINITION}。
     *
     * @param val 维度字符串
     * @return 约束维度枚举
     */
    private static ConstraintDimension parseDim(String val) {
        try {
            return ConstraintDimension.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束维度: " + val);
        }
    }

    /**
     * 解析约束类别枚举，非法输入快速失败返回 {@code INVALID_CONSTRAINT_DEFINITION}。
     *
     * @param val 类别字符串
     * @return 约束类别枚举
     */
    private static ConstraintKind parseKind(String val) {
        try {
            return ConstraintKind.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束类别: " + val);
        }
    }
}
