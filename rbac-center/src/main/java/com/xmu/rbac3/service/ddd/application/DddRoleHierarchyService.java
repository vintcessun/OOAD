package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.service.ddd.domain.DddRoleHierarchyRepository;
import com.xmu.rbac3.service.ddd.domain.DddRoleHierarchyRepository.DomainRoleSystemGrantSnapshot;
import com.xmu.rbac3.service.ddd.domain.RoleHierarchyGraph;
import com.xmu.rbac3.service.ddd.domain.RoleHierarchyGraph.DomainRoleNode;
import com.xmu.rbac3.service.ddd.domain.RoleSystemGrantAggregate;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：全局角色继承与跨系统 UI 赋权应用服务（负责领域对象与公共 {@code UseCase} 结果转换，零基础设施依赖）。
 */
public class DddRoleHierarchyService implements RoleHierarchyGrantUseCase {

    private final DddRoleHierarchyRepository repository;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配 DDD 角色继承领域仓储、纯领域上界与静态合规策略、当前操作者提供者与显式审计登记端口。
     *
     * @param repository       DDD 角色继承与系统赋权领域仓储
     * @param ceilingPolicy    操作者委派上界与根部门保护策略
     * @param compliancePolicy 全局静态约束与角色-权限约束合规策略
     * @param operatorProvider 当前请求操作者上下文提供方
     * @param auditRecorder    显式业务变更审计登记端口
     */
    public DddRoleHierarchyService(
            DddRoleHierarchyRepository repository,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.repository = repository;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 读取全局角色继承 DAG 聚合根并在应用层映射为公共展示视图。
     *
     * @return 全局角色继承 DAG 视图
     */
    @Override
    @Transactional(readOnly = true)
    public GlobalRoleHierarchyResult getGlobalRoleHierarchy() {
        RoleHierarchyGraph graph = repository.loadGlobalGraph();
        List<RoleNodeItem> nodes = graph.roleNodes().stream()
                .map(n -> new RoleNodeItem(
                        n.id(), n.code(), n.name(), n.description(),
                        n.status().name(), n.builtin(), n.closureVersion(), n.version()))
                .toList();
        List<HierarchyEdgeItem> edges = graph.edges().stream()
                .map(e -> new HierarchyEdgeItem(e.seniorRoleId(), e.juniorRoleId(), e.effective()))
                .toList();
        return new GlobalRoleHierarchyResult(nodes, edges);
    }

    /**
     * 编排 {@link RoleHierarchyGraph} 聚合根与纯领域策略完成添加全局角色继承边用例。
     *
     * @param command 添加角色继承边命令
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_ADDED", objectType = "ROLE_HIERARCHY")
    public void addRoleInheritance(AddRoleInheritanceCommand command) {
        RoleHierarchyGraph.failFastRejectSelfLoopOnAdd(command.seniorRoleId(), command.juniorRoleId());
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootDepartmentOperator(actor);
        repository.acquireGlobalGraphLock();

        RoleHierarchyGraph graph = repository.loadGlobalGraph();
        DomainRoleNode senior = graph.requireRole(command.seniorRoleId());
        DomainRoleNode junior = graph.requireRole(command.juniorRoleId());
        if (senior.builtin() || junior.builtin()) {
            ceilingPolicy.assertSuperAdminForBuiltinRole(actor);
        }

        Map<Long, Set<Long>> beforeAdj = graph.snapshotAdjacency();
        Set<Long> affectedAncestors = graph.addEdge(senior.id(), junior.id());
        Map<Long, Set<Long>> afterAdj = graph.snapshotAdjacency();

        ceilingPolicy.assertHierarchyDeltaWithinOperatorCeiling(
                actor,
                graph.enabledRoleIds(),
                beforeAdj,
                afterAdj,
                senior.id(),
                repository.loadEnabledSystemUiGrantSnapshots());
        compliancePolicy.assertAllEnabledSystemsCompliant(
                repository.loadGlobalStaticComplianceSnapshot(),
                afterAdj,
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        repository.persistAddedEdgeAndBumpAncestors(senior.id(), junior.id(), affectedAncestors);
        auditRecorder.recordMutation(
                senior.id() + "->" + junior.id(),
                "[DDD] 添加全局继承边 " + senior.code() + " -> " + junior.code(),
                Map.of(),
                Map.of("seniorRole", senior.code(), "juniorRole", junior.code(), "bumpedAncestors", affectedAncestors));
    }

    /**
     * 编排 {@link RoleHierarchyGraph} 聚合根与静态合规策略完成移除全局角色继承边用例。
     *
     * @param command 移除角色继承边命令
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_REMOVED", objectType = "ROLE_HIERARCHY")
    public void removeRoleInheritance(RemoveRoleInheritanceCommand command) {
        RoleHierarchyGraph.failFastRejectSelfLoopOnRemove(command.seniorRoleId(), command.juniorRoleId());
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootDepartmentOperator(actor);
        repository.acquireGlobalGraphLock();

        RoleHierarchyGraph graph = repository.loadGlobalGraph();
        DomainRoleNode senior = graph.requireRole(command.seniorRoleId());
        DomainRoleNode junior = graph.requireRole(command.juniorRoleId());
        if (senior.builtin() || junior.builtin()) {
            ceilingPolicy.assertSuperAdminForBuiltinRole(actor);
        }

        Set<Long> affectedAncestors = graph.removeEdge(senior.id(), junior.id());
        compliancePolicy.assertAllEnabledSystemsCompliant(
                repository.loadGlobalStaticComplianceSnapshot(),
                graph.snapshotAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        repository.persistRemovedEdgeAndBumpAncestors(senior.id(), junior.id(), affectedAncestors);
        auditRecorder.recordMutation(
                senior.id() + "->" + junior.id(),
                "[DDD] 移除全局继承边 " + senior.code() + " -> " + junior.code(),
                Map.of("seniorRole", senior.code(), "juniorRole", junior.code()),
                Map.of("bumpedAncestors", affectedAncestors));
    }

    /**
     * 查询指定角色在目标业务系统的直接授权、有效展开、自动推导 API 与多路径溯源只读视图。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统编码
     * @return 角色系统赋权与溯源视图
     */
    @Override
    @Transactional(readOnly = true)
    public RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode) {
        return toGrantViewResult(repository.loadRoleSystemGrantSnapshot(roleId, systemCode));
    }

    /**
     * 编排 {@link RoleSystemGrantAggregate} 聚合根执行 {@code If-Match} 校验、目录拦截与核心自举保护，再经策略校验上界与六类约束后保存。
     *
     * @param command 整组替换角色系统直接 UI 授权命令
     * @return 更新后的最新赋权视图与新版本标签
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_UI_GRANTS_REPLACED", objectType = "ROLE_UI_GRANT")
    public RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        RoleSystemGrantAggregate aggregate = repository.loadRoleSystemGrantForUpdate(command.roleId(), command.systemCode());
        if (aggregate.builtin()) {
            ceilingPolicy.assertSuperAdminForBuiltinRole(actor);
        } else {
            ceilingPolicy.assertRootDepartmentOperator(actor);
        }

        Set<Long> beforeUi = aggregate.directUiIds();
        Set<Long> newlyAdded = aggregate.replaceDirectGrants(command.ifMatchEtag(), command.uiResourceIds());
        ceilingPolicy.assertDeltaUiWithinOperatorCeiling(actor, aggregate.systemCode(), newlyAdded);

        RoleHierarchyGraph graph = repository.loadGlobalGraph();
        compliancePolicy.assertAllEnabledSystemsCompliant(
                repository.loadGlobalStaticComplianceSnapshot(),
                graph.snapshotAdjacency(),
                aggregate.systemId(),
                aggregate.roleId(),
                aggregate.directUiIds(),
                BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);

        Set<Long> affectedAncestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(
                List.of(aggregate.roleId()), graph.snapshotAdjacency());
        DomainRoleSystemGrantSnapshot saved = repository.saveReplacedRoleSystemGrants(aggregate, affectedAncestors);
        auditRecorder.recordMutation(
                aggregate.roleCode() + "@" + aggregate.systemCode(),
                "[DDD] 替换角色直接 UI 授权 " + aggregate.roleCode(),
                Map.of("beforeUiIds", beforeUi),
                Map.of("afterUiIds", aggregate.directUiIds(), "bumpedAncestors", affectedAncestors));
        return toGrantViewResult(saved);
    }

    /** 将 DDD 领域角色系统赋权快照映射为公共入站用例结果 DTO。 */
    private static RoleSystemGrantViewResult toGrantViewResult(DomainRoleSystemGrantSnapshot snap) {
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
}
