package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerComplianceGateway;
import com.xmu.rbac3.service.fullpower.domain.FullPowerConstraintRule;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRole;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleCatalogLoader;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleHierarchy;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;

/**
 * FullPower 角色、继承图与约束规则集合目录服务（遵循 {@code fullpower-pattern.md}：尚无单个领域实例时的集合加载、新建与协作者重附加中心）。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerRoleCatalogService {

    private final FullPowerRoleCatalogLoader loader;
    private final FullPowerRolePersistencePort persistencePort;
    private final FullPowerComplianceGateway complianceGateway;
    private final CurrentOperatorProvider operatorProvider;
    private final FullPowerRoleCollaborators collaborators;

    /**
     * 装配目录加载器、角色持久化端口、业务合规网关与当前操作者提供者，并封装可复用的 {@link FullPowerRoleCollaborators}。
     *
     * <p>职责：确保每次从数据库或缓存恢复满血角色、继承图或约束对象时统一附加完整的 {@code transient} 协作者。
     * <p>GRASP：创建者（Creator）与纯虚构（Pure Fabrication）。负责集合级对象实例化、恢复与协作者绑定闭环。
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
        this.collaborators = new FullPowerRoleCollaborators(persistencePort, complianceGateway, operatorProvider);
    }

    /**
     * 返回供满血角色、继承图与约束对象重附加的协作者集合（只读访问器，供序列化恢复测试与目录装配复用）。
     *
     * @return 满血角色与约束协作者集合
     */
    public FullPowerRoleCollaborators collaborators() {
        return collaborators;
    }

    /**
     * 只读加载全局满血角色继承图并挂载协作者。
     *
     * <p>职责：从加载器还原 {@link FullPowerRoleHierarchy} 并执行 {@code reattachCollaborators}。
     *
     * @return 已附加协作者的满血角色继承图对象
     */
    public FullPowerRoleHierarchy loadHierarchy() {
        return loader.loadHierarchy().reattachCollaborators(collaborators);
    }

    /**
     * 核验根部门写资格并获取 L3 全局图协调锁后，加载已附加协作者的满血角色继承图对象。
     *
     * <p>职责：保证并发继承图变更前已获得事务协调悲观锁。
     *
     * @return 已锁定并附加协作者的满血角色继承图对象
     */
    public FullPowerRoleHierarchy loadLockedHierarchy() {
        complianceGateway.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        persistencePort.lockGlobalGraph();
        return loader.loadHierarchy().reattachCollaborators(collaborators);
    }

    /**
     * 加悲观行锁按角色主键加载满血角色对象并挂载协作者。
     *
     * @param roleId 角色主键 ID
     * @return 已附加协作者的满血角色对象
     */
    public FullPowerRole loadRoleForUpdate(long roleId) {
        return loader.loadRoleForUpdate(roleId).reattachCollaborators(collaborators);
    }

    /**
     * 查询角色在指定业务系统的只读赋权与溯源视图。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统编码
     * @return 角色系统赋权与溯源视图
     */
    public RoleHierarchyGrantUseCase.RoleSystemGrantViewResult viewRoleSystemGrants(long roleId, String systemCode) {
        return persistencePort.buildRoleSystemGrantView(roleId, systemCode);
    }

    /**
     * 查询业务系统的约束总开关与规则列表只读视图。
     *
     * @param systemCode      业务系统编码
     * @param dimensionFilter 可选的维度过滤参数
     * @return 系统约束总览视图
     */
    public ConstraintManagementUseCase.SystemConstraintsViewResult viewSystemConstraints(
            String systemCode, String dimensionFilter) {
        return persistencePort.querySystemConstraintsView(systemCode, dimensionFilter);
    }

    /**
     * 按主键加载满血约束规则对象并挂载协作者。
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
        OperatorContext actor = operatorProvider.requireCurrentOperator();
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
     *
     * @param command 切换系统约束类别开关命令
     * @return 更新后该系统的全部 6 类约束开关状态映射
     */
    public Map<String, Boolean> toggleSwitch(ConstraintManagementUseCase.ToggleSystemSwitchCommand command) {
        complianceGateway.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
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
     * 解析约束维度枚举，非法输入快速失败返回 {@code 400 INVALID_CONSTRAINT_DEFINITION}。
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
     * 解析约束类别枚举，非法输入快速失败返回 {@code 400 INVALID_CONSTRAINT_DEFINITION}。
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
