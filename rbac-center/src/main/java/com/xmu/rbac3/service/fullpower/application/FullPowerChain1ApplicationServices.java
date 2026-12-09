package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleConstraintDomain.FullPowerComplianceGateway;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleConstraintDomain.FullPowerConstraintRule;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleConstraintDomain.FullPowerRole;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleConstraintDomain.FullPowerRoleCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleConstraintDomain.FullPowerRoleHierarchy;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleConstraintDomain.FullPowerRolePersistencePort;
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
import org.springframework.transaction.annotation.Transactional;

/**
 * 满血模型（{@code fullpower}）链路一应用层：严格拆分为集合级 {@code CatalogService} 与**仅保留事务边界与一行转发的薄 {@code Service}**。
 */
public final class FullPowerChain1ApplicationServices {

    private FullPowerChain1ApplicationServices() {}

    /**
     * 集合级目录服务（遵循 {@code fullpower-pattern.md}：尚无单个领域实例时的集合加载、新建与协作端口附加协调者）。
     */
    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
    public static class FullPowerRoleConstraintCatalogService {

        public interface FullPowerCatalogLoader {
            FullPowerRoleHierarchy loadHierarchy();
            FullPowerRole loadRoleForUpdate(long roleId);
            FullPowerConstraintRule loadConstraint(long constraintId);
        }

        private final FullPowerCatalogLoader loader;
        private final FullPowerRolePersistencePort persistencePort;
        private final FullPowerComplianceGateway complianceGateway;
        private final CurrentOperatorProvider operatorProvider;
        private final FullPowerRoleCollaborators collaborators;

        public FullPowerRoleConstraintCatalogService(
                FullPowerCatalogLoader loader,
                FullPowerRolePersistencePort persistencePort,
                FullPowerComplianceGateway complianceGateway,
                CurrentOperatorProvider operatorProvider) {
            this.loader = loader;
            this.persistencePort = persistencePort;
            this.complianceGateway = complianceGateway;
            this.operatorProvider = operatorProvider;
            this.collaborators = new FullPowerRoleCollaborators(persistencePort, complianceGateway, operatorProvider);
        }

        public FullPowerRoleCollaborators collaborators() {
            return collaborators;
        }

        public FullPowerRoleHierarchy loadHierarchy() {
            return loader.loadHierarchy().reattachCollaborators(collaborators);
        }

        public FullPowerRoleHierarchy loadLockedHierarchy() {
            if ( !operatorProvider.requireCurrentOperator().isRootDepartmentMember()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "全局继承图仅限根部门管理用户修改");
            }
            persistencePort.lockGlobalGraph();
            return loader.loadHierarchy().reattachCollaborators(collaborators);
        }

        public FullPowerRole loadRoleForUpdate(long roleId) {
            return loader.loadRoleForUpdate(roleId).reattachCollaborators(collaborators);
        }

        public RoleHierarchyGrantUseCase.RoleSystemGrantViewResult viewRoleSystemGrants(long roleId, String systemCode) {
            return persistencePort.buildRoleSystemGrantView(roleId, systemCode);
        }

        public ConstraintManagementUseCase.SystemConstraintsViewResult viewSystemConstraints(
                String systemCode, String dimensionFilter) {
            return persistencePort.querySystemConstraintsView(systemCode, dimensionFilter);
        }

        public FullPowerConstraintRule loadConstraint(long constraintId) {
            return loader.loadConstraint(constraintId).reattachCollaborators(collaborators);
        }

        public ConstraintRuleSpec createNewConstraint(ConstraintManagementUseCase.CreateConstraintCommand cmd) {
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            if (!actor.isRootDepartmentMember()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "约束规则配置仅限根部门管理用户执行");
            }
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

        public Map<String, Boolean> toggleSwitch(ConstraintManagementUseCase.ToggleSystemSwitchCommand command) {
            if (!operatorProvider.requireCurrentOperator().isRootDepartmentMember()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "约束开关仅限根部门管理用户切换");
            }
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

        private static ConstraintDimension parseDim(String val) {
            try {
                return ConstraintDimension.valueOf(val.trim().toUpperCase());
            } catch (Exception ex) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束维度: " + val);
            }
        }

        private static ConstraintKind parseKind(String val) {
            try {
                return ConstraintKind.valueOf(val.trim().toUpperCase());
            } catch (Exception ex) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束类别: " + val);
            }
        }
    }

    /**
     * 极薄 FullPower 用例 Service 一：仅保留 {@code @Transactional} 事务边界、{@code @GrantMutation} 切面边界与向满血对象的转发！
     */
    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
    public static class FullPowerRoleHierarchyGrantService implements RoleHierarchyGrantUseCase {

        private final FullPowerRoleConstraintCatalogService catalog;

        public FullPowerRoleHierarchyGrantService(FullPowerRoleConstraintCatalogService catalog) {
            this.catalog = catalog;
        }

        @Override
        @Transactional(readOnly = true)
        public GlobalRoleHierarchyResult getGlobalRoleHierarchy() {
            return catalog.loadHierarchy().toViewResult();
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_ADDED", objectType = "ROLE_HIERARCHY", checkLastAdmin = false)
        public void addRoleInheritance(AddRoleInheritanceCommand command) {
            if (command.seniorRoleId() == command.juniorRoleId()) {
                throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
            }
            catalog.loadLockedHierarchy().addInheritanceEdge(command.seniorRoleId(), command.juniorRoleId());
            GrantMutationContext.record(
                    command.seniorRoleId() + "->" + command.juniorRoleId(),
                    "[FullPower] 添加全局继承边",
                    Map.of(),
                    Map.of("seniorRoleId", command.seniorRoleId(), "juniorRoleId", command.juniorRoleId()));
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_REMOVED", objectType = "ROLE_HIERARCHY", checkLastAdmin = true)
        public void removeRoleInheritance(RemoveRoleInheritanceCommand command) {
            if (command.seniorRoleId() == command.juniorRoleId()) {
                throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
            }
            Set<Long> bumped = catalog.loadLockedHierarchy()
                    .removeInheritanceEdge(command.seniorRoleId(), command.juniorRoleId());
            GrantMutationContext.record(
                    command.seniorRoleId() + "->" + command.juniorRoleId(),
                    "[FullPower] 移除全局继承边",
                    Map.of("seniorRoleId", command.seniorRoleId(), "juniorRoleId", command.juniorRoleId()),
                    Map.of("bumpedAncestors", bumped));
        }

        @Override
        @Transactional(readOnly = true)
        public RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode) {
            return catalog.viewRoleSystemGrants(roleId, systemCode);
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "ROLE_UI_GRANTS_REPLACED", objectType = "ROLE_UI_GRANT", checkLastAdmin = true)
        public RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command) {
            RoleSystemGrantViewResult res = catalog.loadRoleForUpdate(command.roleId())
                    .replaceSystemUiGrants(command.systemCode(), command.ifMatchEtag(), command.uiResourceIds());
            GrantMutationContext.record(
                    res.roleCode() + "@" + res.systemCode(),
                    "[FullPower] 满血角色自主更新直接 UI 授权",
                    Map.of(),
                    Map.of("afterDirectUiIds", res.directUiResourceIds()));
            return res;
        }
    }

    /**
     * 极薄 FullPower 用例 Service 二：仅保留事务与切面边界，转发至 {@link FullPowerConstraintRule} 满血对象。
     */
    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
    public static class FullPowerConstraintManagementService implements ConstraintManagementUseCase {

        private final FullPowerRoleConstraintCatalogService catalog;

        public FullPowerConstraintManagementService(FullPowerRoleConstraintCatalogService catalog) {
            this.catalog = catalog;
        }

        @Override
        @Transactional(readOnly = true)
        public SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter) {
            return catalog.viewSystemConstraints(systemCode, dimensionFilter);
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "CONSTRAINT_RULE_CREATED", objectType = "CONSTRAINT_RULE", checkLastAdmin = true)
        public ConstraintRuleSpec createConstraint(CreateConstraintCommand command) {
            ConstraintRuleSpec saved = catalog.createNewConstraint(command);
            GrantMutationContext.record(String.valueOf(saved.id()), "[FullPower] 创建约束 " + saved.code(),
                    Map.of(), Map.of("code", saved.code(), "scope", saved.scope()));
            return saved;
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "CONSTRAINT_RULE_ENABLED", objectType = "CONSTRAINT_RULE", checkLastAdmin = true)
        public ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command) {
            ConstraintRuleSpec saved = catalog.loadConstraint(command.constraintId()).enableSelf(command.expectedVersion());
            GrantMutationContext.record(String.valueOf(saved.id()), "[FullPower] 启用约束 " + saved.code(),
                    Map.of("status", "DISABLED"), Map.of("status", "ENABLED"));
            return saved;
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "CONSTRAINT_RULE_DISABLED", objectType = "CONSTRAINT_RULE", checkLastAdmin = false)
        public ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command) {
            ConstraintRuleSpec saved = catalog.loadConstraint(command.constraintId()).disableSelf(command.expectedVersion());
            GrantMutationContext.record(String.valueOf(saved.id()), "[FullPower] 停用约束 " + saved.code(),
                    Map.of("status", "ENABLED"), Map.of("status", "DISABLED"));
            return saved;
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "CONSTRAINT_RULE_DELETED", objectType = "CONSTRAINT_RULE", checkLastAdmin = false)
        public void deleteDisabledConstraint(long constraintId) {
            FullPowerConstraintRule rule = catalog.loadConstraint(constraintId);
            rule.deleteSelf();
            GrantMutationContext.record(String.valueOf(constraintId), "[FullPower] 删除停用约束 " + rule.spec().code(),
                    Map.of("code", rule.spec().code()), Map.of("deleted", true));
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "SYSTEM_CONSTRAINT_SWITCH_TOGGLED", objectType = "SYSTEM_SWITCH", checkLastAdmin = true)
        public Map<String, Boolean> toggleSystemConstraintSwitch(ToggleSystemSwitchCommand command) {
            Map<String, Boolean> switches = catalog.toggleSwitch(command);
            GrantMutationContext.record(command.systemId() + ":" + command.category(), "[FullPower] 切换系统约束开关",
                    Map.of(), Map.of("category", command.category(), "enabled", command.enabled()));
            return switches;
        }
    }
}
