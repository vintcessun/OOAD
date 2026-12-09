package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.ddd.domain.DddRoleHierarchyRepository;
import com.xmu.rbac3.service.ddd.domain.RoleHierarchyGraph;
import com.xmu.rbac3.service.ddd.domain.RoleSystemGrantAggregate;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.port.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：全局角色继承与跨系统 UI 赋权应用服务。
 *
 * <p>职责边界：应用服务只负责事务边界、通过领域仓储加载/保存聚合根，以及协调领域对象与纯业务策略（{@link OperatorPrivilegeCeilingPolicy}、
 * {@link StaticConstraintCompliancePolicy}），不含过程式图判环细节或任何 JPQL。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
public class DddRoleHierarchyService implements RoleHierarchyGrantUseCase {

    private final DddRoleHierarchyRepository repository;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配 DDD 角色继承领域仓储、纯业务上界与静态合规策略、当前操作者提供者与显式审计登记端口。
     *
     * <p>职责：建立应用层协调者与领域仓储、纯业务策略的依赖关系，不依赖任何 JPA Entity 或底层持久化支持类。
     * <p>GRASP：控制器（Controller）与低耦合（Low Coupling）。把数据快照获取（仓储）与业务允许/拒绝裁决（策略）彻底分离。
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
     * 读取全局角色继承 DAG 聚合根并投影为展示视图。
     *
     * <p>职责：从领域仓储重建 {@link RoleHierarchyGraph} 并委托其自身产出节点与有向边结果。
     * <p>GRASP：间接（Indirection）。应用层只管理只读事务，视图转换由图聚合内部完成。
     *
     * @return 全局角色继承 DAG 视图
     */
    @Override
    @Transactional(readOnly = true)
    public GlobalRoleHierarchyResult getGlobalRoleHierarchy() {
        return repository.loadGlobalGraph().toViewResult();
    }

    /**
     * 编排 {@link RoleHierarchyGraph} 聚合根与纯业务策略完成添加全局角色继承边用例（{@code ROLE-03}）。
     *
     * <p>职责：先调用图聚合静态方法执行零 I/O 自环快检，再获取 L3 图协调锁并重建聚合执行 {@code graph.addEdge} 维护图无环不变量，
     * 随后基于仓储返回的快照交由 {@link OperatorPrivilegeCeilingPolicy} 与 {@link StaticConstraintCompliancePolicy} 完成上界和静态约束裁决，
     * 最后保存新边、递增受影响祖先闭包版本并显式登记审计。
     * <p>GRASP：控制器（Controller）。应用层只做跨对象编排与事务收口，图无环和策略裁决各归其位。
     *
     * @param command 添加角色继承边命令
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_ADDED", objectType = "ROLE_HIERARCHY")
    public void addRoleInheritance(AddRoleInheritanceCommand command) {
        RoleHierarchyGraph.failFastRejectSelfLoopOnAdd(command.seniorRoleId(), command.juniorRoleId());
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        repository.acquireGlobalGraphLock();

        RoleHierarchyGraph graph = repository.loadGlobalGraph();
        RoleNodeItem senior = graph.requireRole(command.seniorRoleId());
        RoleNodeItem junior = graph.requireRole(command.juniorRoleId());
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, senior.builtin() || junior.builtin());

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
     * 编排 {@link RoleHierarchyGraph} 聚合根与静态合规策略完成移除全局角色继承边用例（{@code ROLE-03}）。
     *
     * <p>职责：零 I/O 自环快检后锁定并加载图聚合执行 {@code graph.removeEdge}，复核静态共现/基数下限，持久化删边并推进原祖先闭包版本。
     * <p>GRASP：控制器（Controller）。作为缩权操作叠加 {@link PreserveOperableSuperAdmin} 在提交前守护最后一位有效超级管理员。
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
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        repository.acquireGlobalGraphLock();

        RoleHierarchyGraph graph = repository.loadGlobalGraph();
        RoleNodeItem senior = graph.requireRole(command.seniorRoleId());
        RoleNodeItem junior = graph.requireRole(command.juniorRoleId());
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, senior.builtin() || junior.builtin());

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
     * 查询指定角色在目标业务系统的直接授权、有效展开、自动推导 API 与多路径溯源只读视图（{@code ROLE-02}）。
     *
     * <p>职责：在只读事务中委托领域仓储构建角色系统赋权视图。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统编码
     * @return 角色系统赋权与溯源视图
     */
    @Override
    @Transactional(readOnly = true)
    public RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode) {
        return repository.loadRoleSystemGrantView(roleId, systemCode);
    }

    /**
     * 编排 {@link RoleSystemGrantAggregate} 聚合根执行 {@code If-Match} 校验、目录拦截与核心自举保护，再经策略校验上界与六类约束后保存。
     *
     * <p>职责：加锁加载角色系统授权聚合根并调用 {@code replaceDirectGrants} 完成聚合内不变量核验，
     * 随后协调上界策略与静态合规策略，最终由仓储签名落库并增量递增祖先闭包版本。
     * <p>GRASP：控制器（Controller）。聚合负责自身状态一致性，应用服务协调跨聚合（角色授权 + 全局继承图 + 系统约束）的策略核验。
     *
     * @param command 整组替换角色系统直接 UI 授权命令
     * @return 更新后的最新赋权视图与新 {@code ETag}
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_UI_GRANTS_REPLACED", objectType = "ROLE_UI_GRANT")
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
        compliancePolicy.assertAllEnabledSystemsCompliant(
                repository.loadGlobalStaticComplianceSnapshot(),
                graph.snapshotAdjacency(),
                aggregate.systemId(),
                aggregate.roleId(),
                aggregate.directUiIds(),
                BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);

        Set<Long> affectedAncestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(
                List.of(aggregate.roleId()), graph.snapshotAdjacency());
        RoleSystemGrantViewResult result = repository.saveReplacedRoleSystemGrants(aggregate, affectedAncestors);
        auditRecorder.recordMutation(
                aggregate.roleCode() + "@" + aggregate.systemCode(),
                "[DDD] 替换角色直接 UI 授权 " + aggregate.roleCode(),
                Map.of("beforeUiIds", beforeUi),
                Map.of("afterUiIds", aggregate.directUiIds(), "bumpedAncestors", affectedAncestors));
        return result;
    }
}
