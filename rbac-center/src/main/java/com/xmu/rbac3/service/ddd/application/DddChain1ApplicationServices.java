package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.ConstraintRuleAggregate;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.DddRoleConstraintRepository;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.PrivilegeCeilingDomainPolicy;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.RoleHierarchyGraph;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.RoleSystemGrantAggregate;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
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
 * DDD 应用服务层链路一实现：只负责事务边界、通过领域仓储加载/保存聚合以及协调领域对象与领域策略（不含过程式图算法或 JPQL）。
 */
public final class DddChain1ApplicationServices {

    private DddChain1ApplicationServices() {}

    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
    public static class DddRoleHierarchyGrantApplicationService implements RoleHierarchyGrantUseCase {

        private final DddRoleConstraintRepository repository;
        private final CurrentOperatorProvider operatorProvider;
        private final PrivilegeCeilingDomainPolicy ceilingPolicy = new PrivilegeCeilingDomainPolicy();

        public DddRoleHierarchyGrantApplicationService(
                DddRoleConstraintRepository repository,
                CurrentOperatorProvider operatorProvider) {
            this.repository = repository;
            this.operatorProvider = operatorProvider;
        }

        @Override
        @Transactional(readOnly = true)
        public GlobalRoleHierarchyResult getGlobalRoleHierarchy() {
            return repository.loadGlobalGraph().toViewResult();
        }

        /**
         * 责任：编排 {@link RoleHierarchyGraph} 聚合与 {@link PrivilegeCeilingDomainPolicy} 完成全局继承加边用例。
         *
         * <p>GRASP：控制器（Controller）。先调用聚合静态方法完成零 I/O 自环校验，再申请协调锁加载聚合执行 {@code graph.addEdge}。
         */
        @Override
        @Transactional
        @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_ADDED", objectType = "ROLE_HIERARCHY", checkLastAdmin = false)
        public void addRoleInheritance(AddRoleInheritanceCommand command) {
            RoleHierarchyGraph.failFastRejectSelfLoopOnAdd(command.seniorRoleId(), command.juniorRoleId());
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            repository.acquireGlobalGraphLock();

            RoleHierarchyGraph graph = repository.loadGlobalGraph();
            RoleNodeItem senior = graph.requireRole(command.seniorRoleId());
            RoleNodeItem junior = graph.requireRole(command.juniorRoleId());
            ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, senior.builtin() || junior.builtin());

            Map<Long, Set<Long>> beforeAdj = graph.snapshotAdjacency();
            Set<Long> affectedAncestors = graph.addEdge(senior.id(), junior.id());
            Map<Long, Set<Long>> afterAdj = graph.snapshotAdjacency();

            repository.computeAddedEffectiveUiForSeniorAcrossSystems(actor, beforeAdj, afterAdj, senior.id());
            repository.assertAllSystemsStaticAndRolePermissionCompliant(
                    afterAdj, null, null, null, BusinessErrorCode.CONSTRAINT_VIOLATION);

            repository.persistAddedEdgeAndBumpAncestors(senior.id(), junior.id(), affectedAncestors);
            GrantMutationContext.record(
                    senior.id() + "->" + junior.id(),
                    "[DDD] 添加全局继承边 " + senior.code() + " -> " + junior.code(),
                    Map.of(),
                    Map.of("seniorRole", senior.code(), "juniorRole", junior.code(), "bumpedAncestors", affectedAncestors));
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_REMOVED", objectType = "ROLE_HIERARCHY", checkLastAdmin = true)
        public void removeRoleInheritance(RemoveRoleInheritanceCommand command) {
            RoleHierarchyGraph.failFastRejectSelfLoopOnRemove(command.seniorRoleId(), command.juniorRoleId());
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            repository.acquireGlobalGraphLock();

            RoleHierarchyGraph graph = repository.loadGlobalGraph();
            RoleNodeItem senior = graph.requireRole(command.seniorRoleId());
            RoleNodeItem junior = graph.requireRole(command.juniorRoleId());
            ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, senior.builtin() || junior.builtin());

            Set<Long> affectedAncestors = graph.removeEdge(senior.id(), junior.id());
            repository.assertAllSystemsStaticAndRolePermissionCompliant(
                    graph.snapshotAdjacency(), null, null, null, BusinessErrorCode.CONSTRAINT_VIOLATION);

            repository.persistRemovedEdgeAndBumpAncestors(senior.id(), junior.id(), affectedAncestors);
            GrantMutationContext.record(
                    senior.id() + "->" + junior.id(),
                    "[DDD] 移除全局继承边 " + senior.code() + " -> " + junior.code(),
                    Map.of("seniorRole", senior.code(), "juniorRole", junior.code()),
                    Map.of("bumpedAncestors", affectedAncestors));
        }

        @Override
        @Transactional(readOnly = true)
        public RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode) {
            return repository.loadRoleSystemGrantView(roleId, systemCode);
        }

        /**
         * 责任：编排 {@link RoleSystemGrantAggregate} 聚合执行 {@code If-Match} 校验、目录拦截与核心保护，再经策略校验上界与六类约束。
         */
        @Override
        @Transactional
        @GrantMutation(eventType = "ROLE_UI_GRANTS_REPLACED", objectType = "ROLE_UI_GRANT", checkLastAdmin = true)
        public RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command) {
            OperatorContext actor = operatorProvider.requireCurrentOperator();
            RoleSystemGrantAggregate aggregate = repository.loadRoleSystemGrantForUpdate(command.roleId(), command.systemCode());
            ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, aggregate.builtin());
            if (aggregate.builtin()) {
                repository.acquireGlobalGraphLock();
            }

            Set<Long> beforeUi = aggregate.directUiIds();
            Set<Long> newlyAdded = aggregate.replaceDirectGrants(command.ifMatchEtag(), command.uiResourceIds());
            ceilingPolicy.assertDeltaUiWithinOperatorCeiling(actor, aggregate.systemCode(), newlyAdded);

            RoleHierarchyGraph graph = repository.loadGlobalGraph();
            repository.assertAllSystemsStaticAndRolePermissionCompliant(
                    graph.snapshotAdjacency(),
                    aggregate.systemId(),
                    aggregate.roleId(),
                    aggregate.directUiIds(),
                    BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);

            Set<Long> affectedAncestors = com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms
                    .computeAffectedSelfAndAncestors(java.util.List.of(aggregate.roleId()), graph.snapshotAdjacency());
            RoleSystemGrantViewResult result = repository.saveReplacedRoleSystemGrants(aggregate, affectedAncestors);
            GrantMutationContext.record(
                    aggregate.roleCode() + "@" + aggregate.systemCode(),
                    "[DDD] 替换角色直接 UI 授权 " + aggregate.roleCode(),
                    Map.of("beforeUiIds", beforeUi),
                    Map.of("afterUiIds", aggregate.directUiIds(), "bumpedAncestors", affectedAncestors));
            return result;
        }
    }

    @Service
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
    public static class DddConstraintApplicationService implements ConstraintManagementUseCase {

        private final DddRoleConstraintRepository repository;
        private final ConstraintEvaluatorRegistry evaluatorRegistry;
        private final CurrentOperatorProvider operatorProvider;
        private final PrivilegeCeilingDomainPolicy ceilingPolicy = new PrivilegeCeilingDomainPolicy();

        public DddConstraintApplicationService(
                DddRoleConstraintRepository repository,
                ConstraintEvaluatorRegistry evaluatorRegistry,
                CurrentOperatorProvider operatorProvider) {
            this.repository = repository;
            this.evaluatorRegistry = evaluatorRegistry;
            this.operatorProvider = operatorProvider;
        }

        @Override
        @Transactional(readOnly = true)
        public SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter) {
            return repository.loadSystemConstraintsView(systemCode, dimensionFilter);
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "CONSTRAINT_RULE_CREATED", objectType = "CONSTRAINT_RULE", checkLastAdmin = true)
        public ConstraintRuleSpec createConstraint(CreateConstraintCommand cmd) {
            ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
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
            evaluatorRegistry.validateRuleDefinition(draft);
            repository.acquireGlobalGraphLock();
            ConstraintRuleSpec saved = repository.persistNewConstraint(draft);
            if (evaluatorRegistry.getRequired(saved.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
                BusinessErrorCode err = dim == ConstraintDimension.ROLE_PERMISSION
                        ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                        : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
                repository.assertAllSystemsStaticAndRolePermissionCompliant(
                        repository.loadGlobalGraph().snapshotAdjacency(), null, null, null, err);
            }
            GrantMutationContext.record(
                    String.valueOf(saved.id()), "[DDD] 创建约束规则 " + saved.code(),
                    Map.of(), Map.of("code", saved.code(), "scope", saved.scope()));
            return saved;
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "CONSTRAINT_RULE_ENABLED", objectType = "CONSTRAINT_RULE", checkLastAdmin = true)
        public ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command) {
            ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
            repository.acquireGlobalGraphLock();
            ConstraintRuleAggregate agg = repository.loadConstraintAggregate(command.constraintId());
            agg.assertVersionMatches(command.expectedVersion());
            ConstraintRuleSpec updated = repository.updateConstraintEnabledState(command.constraintId(), true);
            if (evaluatorRegistry.getRequired(updated.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
                BusinessErrorCode err = updated.dimension() == ConstraintDimension.ROLE_PERMISSION
                        ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                        : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
                repository.assertAllSystemsStaticAndRolePermissionCompliant(
                        repository.loadGlobalGraph().snapshotAdjacency(), null, null, null, err);
            }
            GrantMutationContext.record(String.valueOf(updated.id()), "[DDD] 启用约束 " + updated.code(),
                    Map.of("status", "DISABLED"), Map.of("status", "ENABLED"));
            return updated;
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "CONSTRAINT_RULE_DISABLED", objectType = "CONSTRAINT_RULE", checkLastAdmin = false)
        public ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command) {
            ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
            ConstraintRuleAggregate agg = repository.loadConstraintAggregate(command.constraintId());
            agg.assertVersionMatches(command.expectedVersion());
            ConstraintRuleSpec updated = repository.updateConstraintEnabledState(command.constraintId(), false);
            GrantMutationContext.record(String.valueOf(updated.id()), "[DDD] 停用约束 " + updated.code(),
                    Map.of("status", "ENABLED"), Map.of("status", "DISABLED"));
            return updated;
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "CONSTRAINT_RULE_DELETED", objectType = "CONSTRAINT_RULE", checkLastAdmin = false)
        public void deleteDisabledConstraint(long constraintId) {
            ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
            ConstraintRuleAggregate agg = repository.loadConstraintAggregate(constraintId);
            agg.assertDeletable();
            repository.removeDisabledConstraint(constraintId);
            GrantMutationContext.record(String.valueOf(constraintId), "[DDD] 删除停用约束 " + agg.spec().code(),
                    Map.of("code", agg.spec().code()), Map.of("deleted", true));
        }

        @Override
        @Transactional
        @GrantMutation(eventType = "SYSTEM_CONSTRAINT_SWITCH_TOGGLED", objectType = "SYSTEM_SWITCH", checkLastAdmin = true)
        public Map<String, Boolean> toggleSystemConstraintSwitch(ToggleSystemSwitchCommand command) {
            ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
            repository.acquireGlobalGraphLock();
            Map<String, Boolean> updated = repository.updateSystemSwitch(
                    command.systemId(), command.category(), command.enabled(), command.expectedVersion());
            if (command.enabled()) {
                BusinessErrorCode err = command.category().startsWith("ROLE_PERMISSION")
                        ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                        : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
                repository.assertAllSystemsStaticAndRolePermissionCompliant(
                        repository.loadGlobalGraph().snapshotAdjacency(), null, null, null, err);
            }
            GrantMutationContext.record(command.systemId() + ":" + command.category(), "[DDD] 切换系统约束开关",
                    Map.of(), Map.of("category", command.category(), "enabled", command.enabled()));
            return updated;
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
}
