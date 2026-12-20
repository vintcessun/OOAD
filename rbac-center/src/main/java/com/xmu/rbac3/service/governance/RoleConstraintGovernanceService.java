package com.xmu.rbac3.service.governance;

import com.xmu.rbac3.service.shared.constraint.ConstraintOwnership;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ProvenanceSystemSnapshot;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.RoleSummaryRecord;
import com.xmu.rbac3.service.governance.port.RoleConstraintGovernancePersistencePort;
import com.xmu.rbac3.service.governance.port.RoleConstraintGovernancePersistencePort.ConstraintHeaderRecord;
import com.xmu.rbac3.service.governance.port.RoleConstraintGovernancePersistencePort.RoleDetailRecord;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.NodeProvenanceDetailItem;
import com.xmu.rbac3.service.port.governance.RoleConstraintGovernanceUseCase;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.constraint.ConstraintEnumParsers;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.annotation.Transactional;

/**
 * 全局跨系统角色生命周期、角色多路径断路溯源与 RBAC2 约束规则定义在线编辑应用服务（零基础设施直接依赖）。
 */
public class RoleConstraintGovernanceService implements RoleConstraintGovernanceUseCase {

    private final RoleConstraintGovernancePersistencePort persistencePort;
    private final ConstraintRuleEngine constraintRuleEngine;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配角色约束治理窄持久化端口、多态约束评估引擎、上界与静态合规策略、当前操作者提供方与审计登记端口。
     *
     * <p>职责：聚焦全局角色增改启停删、断路路径溯源与约束规则编辑，与用户 PII 密码学及部门目录彻底解耦。
     * <p>GRASP：高内聚（High Cohesion）、低耦合（Low Coupling）与多态（Polymorphism）。
     *
     * @param persistencePort      角色与约束治理窄持久化端口
     * @param constraintRuleEngine 多态 RBAC2 约束评估引擎契约
     * @param ceilingPolicy        根部门与操作者委派上界策略
     * @param compliancePolicy     全局静态与角色-权限约束合规策略
     * @param operatorProvider     当前请求操作者提供方
     * @param auditRecorder        同事务变更审计登记端口
     */
    public RoleConstraintGovernanceService(
            RoleConstraintGovernancePersistencePort persistencePort,
            ConstraintRuleEngine constraintRuleEngine,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.persistencePort = persistencePort;
        this.constraintRuleEngine = constraintRuleEngine;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 查询指定角色在目标业务系统的全部有效继承路径、因中间角色停用断开的路径及各节点的关联 API 摘要。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public RoleProvenanceDetailsResult getRoleProvenanceDetails(long roleId, String systemCode) {
        RoleDetailRecord role = persistencePort.findRoleById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        String cleanSys = requireNonBlank(systemCode, "业务系统编码不能为空");
        ProvenanceSystemSnapshot sysSnap = persistencePort.loadProvenanceSystemSnapshot(cleanSys)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + cleanSys));

        Map<Long, RoleSummaryRecord> rolesById = persistencePort.loadAllRolesMap();
        Set<Long> enabledRoleIds = persistencePort.loadEnabledRoleIds();
        Map<Long, Set<Long>> adj = persistencePort.loadGlobalAdjacency();

        List<NodeProvenanceDetailItem> nodes = ProvenanceAssemblerSupport.computeProvenanceNodes(
                sysSnap, List.of(role.id()), true, rolesById, enabledRoleIds, adj);
        return new RoleProvenanceDetailsResult(role.id(), role.code(), role.name(), sysSnap.systemCode(), nodes);
    }

    /**
     * 新建全局跨系统角色（初始 {@code ENABLED}、{@code closure_version = 1}，{@code ROLE-01}）。
     *
     * <p>GRASP：创建者（Creator）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_CREATED", objectType = "ROLE")
    public RoleNodeItem createRole(CreateRoleCommand command) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        String code = requireNonBlank(command.code(), "角色编码不能为空");
        String name = requireNonBlank(command.name(), "角色中文名称不能为空");
        if (persistencePort.findRoleByCode(code).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "全局角色编码已存在: " + code);
        }
        RoleNodeItem created = persistencePort.insertNewRole(code, name, trimToNull(command.description()));
        auditRecorder.recordMutation(
                String.valueOf(created.id()),
                "新建全局角色 " + code + "（" + name + "）",
                Map.of(),
                Map.of("code", code, "name", name, "status", "ENABLED"));
        return created;
    }

    /**
     * 修改全局角色的名称与职责说明（触及内置角色时仅限有效超级管理员执行）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_UPDATED", objectType = "ROLE")
    public RoleNodeItem updateRole(UpdateRoleCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        RoleDetailRecord role = persistencePort.findRoleById(command.roleId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        if (role.builtin()) {
            ceilingPolicy.assertSuperAdminForBuiltinRole(actor);
        } else {
            ceilingPolicy.assertRootDepartmentOperator(actor);
        }
        assertExpectedVersion(role.version(), command.expectedVersion(), "角色版本已过期，请刷新重试");

        String name = requireNonBlank(command.name(), "角色中文名称不能为空");
        RoleNodeItem updated = persistencePort.updateRoleNameAndDescription(
                role.id(), name, trimToNull(command.description()));
        auditRecorder.recordMutation(
                String.valueOf(role.id()),
                "更新全局角色 " + role.code(),
                Map.of("name", role.name()),
                Map.of("name", name));
        return updated;
    }

    /**
     * 恢复已停用的全局角色为启用态，复核操作者委派上界与全系统静态约束，并递增自身及上级祖先角色的 {@code closure_version}（{@code ROLE-01}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_ENABLED", objectType = "ROLE")
    public RoleNodeItem enableRole(long roleId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootDepartmentOperator(actor);
        persistencePort.acquireGlobalCoordinationLock();
        RoleDetailRecord role = persistencePort.findRoleById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        assertExpectedVersion(role.version(), expectedVersion, "角色版本已过期，请刷新重试");

        persistencePort.markRoleEnabled(roleId);
        assertRoleWithinOperatorCeiling(actor, roleId);

        Map<Long, Set<Long>> adj = persistencePort.loadGlobalAdjacency();
        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                adj,
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);
        Set<Long> affected = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(List.of(roleId), adj);
        RoleNodeItem refreshed = persistencePort.bumpClosureVersionsAndReload(affected, roleId);

        auditRecorder.recordMutation(
                String.valueOf(roleId),
                "启用全局角色 " + refreshed.code(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED", "closureVersion", refreshed.closureVersion()));
        return refreshed;
    }

    /**
     * 停用非内置全局角色，自动截断经过该角色的继承传导，复核静态共现/人数下限与超管底线并递增受影响祖先闭包版本（{@code ROLE-01}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_DISABLED", objectType = "ROLE")
    public RoleNodeItem disableRole(long roleId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootDepartmentOperator(actor);
        persistencePort.acquireGlobalCoordinationLock();
        RoleDetailRecord role = persistencePort.findRoleById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        if (role.builtin() || "SUPER_ADMIN".equals(role.code())) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "内置 SUPER_ADMIN 角色禁止停用");
        }
        assertExpectedVersion(role.version(), expectedVersion, "角色版本已过期，请刷新重试");

        Map<Long, Set<Long>> adj = persistencePort.loadGlobalAdjacency();
        Set<Long> affected = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(List.of(roleId), adj);
        persistencePort.markRoleDisabled(roleId);

        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                adj,
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);
        RoleNodeItem refreshed = persistencePort.bumpClosureVersionsAndReload(affected, roleId);

        auditRecorder.recordMutation(
                String.valueOf(roleId),
                "停用全局角色 " + refreshed.code(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED", "bumpedAncestorRoleIds", affected));
        return refreshed;
    }

    /**
     * 物理删除已停用且在全库六处关联表中均无引用的非内置角色（{@code ROLE-04}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_DELETED", objectType = "ROLE")
    public void deleteRole(long roleId) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        RoleDetailRecord role = persistencePort.findRoleById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        if (role.builtin() || "SUPER_ADMIN".equals(role.code())) {
            throw new BusinessException(BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "内置角色禁止删除");
        }
        if (!"DISABLED".equals(role.status())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "请先停用该角色并确认无引用后再执行删除");
        }
        if (persistencePort.isRoleReferencedAnywhere(roleId)) {
            throw new BusinessException(
                    BusinessErrorCode.CONFLICT, "该角色仍在继承图、用户授权、系统赋权、部门准入、约束或历史会话中存在引用，禁止删除");
        }
        persistencePort.deleteRoleById(roleId);
        auditRecorder.recordMutation(
                String.valueOf(roleId),
                "物理删除已停用无引用角色 " + role.code(),
                Map.of("code", role.code(), "name", role.name()),
                Map.of());
    }

    /**
     * 编辑现有 RBAC2 约束规则的名称、作用域、阈值与关联成员集合，并在启用态下同步复核静态合规性（{@code CON-02}）。
     *
     * <p>GRASP：信息专家（Information Expert）与多态（Polymorphism，委托 {@link ConstraintRuleEngine} 校验定义）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_UPDATED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec updateConstraintRule(UpdateConstraintCommand command) {
        ceilingPolicy.assertRootDepartmentOperator(operatorProvider.requireCurrentOperator());
        ConstraintDimension dim = ConstraintEnumParsers.parseDimension(command.dimension());
        ConstraintKind kind = ConstraintEnumParsers.parseKind(command.kind());
        String name = requireNonBlank(command.name(), "约束规则名称不能为空");
        String scope = requireNonBlank(command.scope(), "约束子作用域 scope 不能为空");

        persistencePort.acquireGlobalCoordinationLock();
        ConstraintHeaderRecord header = persistencePort.findConstraintHeaderById(command.constraintId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.CONSTRAINT_NOT_FOUND, "目标约束规则不存在"));
        assertExpectedVersion(header.version(), command.expectedVersion(), "约束规则版本已过期，请刷新重试");

        ConstraintRuleSpec draft = new ConstraintRuleSpec(
                header.id(),
                header.systemId(),
                header.systemCode(),
                header.code(),
                name,
                trimToNull(command.description()),
                dim,
                kind,
                scope,
                command.minCount(),
                command.maxCount(),
                "ENABLED".equals(header.status()),
                header.version(),
                command.targetRoleId(),
                command.memberRoleIds() == null ? Set.of() : Set.copyOf(command.memberRoleIds()),
                command.antecedentRoleId(),
                command.consequentRoleIds() == null ? Set.of() : Set.copyOf(command.consequentRoleIds()),
                command.targetUiResourceId(),
                command.memberUiResourceIds() == null ? Set.of() : Set.copyOf(command.memberUiResourceIds()),
                command.antecedentUiResourceId(),
                command.consequentUiResourceIds() == null ? Set.of() : Set.copyOf(command.consequentUiResourceIds()));

        constraintRuleEngine.validateRuleDefinition(draft);
        ConstraintOwnership.requireScope(header.systemId(), draft.scope());
        validateConstraintReferencedMembers(header.systemId(), draft);

        persistencePort.saveUpdatedConstraintAndMembers(header.id(), header.systemId(), draft);

        if (draft.enabled() && constraintRuleEngine.getRequired(draft.key()).requiresComplianceCheck()) {
            BusinessErrorCode err = dim == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            compliancePolicy.assertAllEnabledSystemsCompliant(
                    persistencePort.loadGlobalStaticComplianceSnapshot(),
                    persistencePort.loadGlobalAdjacency(),
                    null,
                    null,
                    null,
                    err);
        }

        ConstraintRuleSpec updatedSpec = persistencePort.reloadConstraintSpec(header.id(), header.systemCode());
        auditRecorder.recordMutation(
                String.valueOf(header.id()),
                "编辑约束规则 " + header.code() + " (" + scope + ")",
                Map.of(),
                Map.of("code", header.code(), "name", name, "scope", scope, "status", header.status()));
        return updatedSpec;
    }

    /** 校验约束规则引用的角色 ID 与同系统非 {@code DIRECTORY} UI 资源 ID 真实存在（角色仅做主键窄查询，消除印记耦合）。 */
    private void validateConstraintReferencedMembers(long systemId, ConstraintRuleSpec spec) {
        Set<Long> referencedRoles = new LinkedHashSet<>();
        if (spec.targetRoleId() != null) {
            referencedRoles.add(spec.targetRoleId());
        }
        if (spec.antecedentRoleId() != null) {
            referencedRoles.add(spec.antecedentRoleId());
        }
        referencedRoles.addAll(spec.memberRoleIds());
        referencedRoles.addAll(spec.consequentRoleIds());
        if (!referencedRoles.isEmpty()) {
            Set<Long> existingRoleIds = persistencePort.findExistingRoleIds(referencedRoles);
            for (Long rid : referencedRoles) {
                if (!existingRoleIds.contains(rid)) {
                    throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "约束引用的角色不存在: " + rid);
                }
            }
        }

        Map<Long, UiNodeSpec> uiNodes = persistencePort.loadSystemUiNodes(systemId);
        Set<Long> referencedUis = new LinkedHashSet<>();
        if (spec.targetUiResourceId() != null) {
            referencedUis.add(spec.targetUiResourceId());
        }
        if (spec.antecedentUiResourceId() != null) {
            referencedUis.add(spec.antecedentUiResourceId());
        }
        referencedUis.addAll(spec.memberUiResourceIds());
        referencedUis.addAll(spec.consequentUiResourceIds());
        for (Long uid : referencedUis) {
            UiNodeSpec node = uiNodes.get(uid);
            if (node == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "约束引用的 UI 节点不属于目标系统: " + uid);
            }
            if ("DIRECTORY".equals(node.type())) {
                throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "约束成员不能引用 DIRECTORY 目录节点");
            }
        }
    }

    /** 核验启用后的目标角色在全部启用系统的有效 UI 权限未超过非超管操作者的委派上界。 */
    private void assertRoleWithinOperatorCeiling(OperatorContext actor, long targetRoleId) {
        if (actor.isEffectiveSuperAdmin()) {
            return;
        }
        Set<Long> enabledRoleIds = new LinkedHashSet<>(persistencePort.loadEnabledRoleIds());
        enabledRoleIds.add(targetRoleId);
        Map<Long, Set<Long>> adj = persistencePort.loadGlobalAdjacency();
        Set<Long> roleClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                List.of(targetRoleId), enabledRoleIds, adj);
        for (SystemUiGrantSnapshot sys : persistencePort.loadEnabledSystemUiGrantSnapshots()) {
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long rid : roleClosure) {
                rawUi.addAll(sys.directGrantsByRole().getOrDefault(rid, Set.of()));
            }
            Set<Long> effectiveUi = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, sys.uiNodes());
            ceilingPolicy.assertDeltaUiWithinOperatorCeiling(actor, sys.systemCode(), effectiveUi);
        }
    }

    /** 校验非空白字符串并返回修剪结果。 */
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

    /** 校验当前版本与预期乐观锁版本号一致。 */
    private static void assertExpectedVersion(long actual, long expected, String errZh) {
        if (actual != expected) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, errZh);
        }
    }
}
