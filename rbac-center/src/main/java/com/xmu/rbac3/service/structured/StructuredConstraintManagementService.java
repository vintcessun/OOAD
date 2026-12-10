package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRoleMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintUiMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.annotation.Transactional;

/**
 * 结构化设计（{@code structured}）RBAC2 双维度六类约束管理事务脚本服务（由 {@code BackendParadigmCompositionConfig} 集中按范式装配）。
 */
public class StructuredConstraintManagementService implements ConstraintManagementUseCase {

    private final SystemJpaRepository systemRepo;
    private final SystemConstraintSwitchJpaRepository switchRepo;
    private final RoleJpaRepository roleRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintRoleMemberJpaRepository constraintRoleMemberRepo;
    private final ConstraintUiMemberJpaRepository constraintUiMemberRepo;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final ConstraintRuleEngine ruleEngine;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配结构化约束管理事务脚本所需的表仓储、快照加载器、约束评估引擎契约、纯领域策略与审计端口。
     *
     * @param systemRepo               业务系统表仓储
     * @param switchRepo               系统约束类别开关表仓储
     * @param roleRepo                 角色表仓储
     * @param constraintRepo           约束规则主表仓储
     * @param constraintRoleMemberRepo 约束角色成员表仓储
     * @param constraintUiMemberRepo   约束 UI 成员表仓储
     * @param snapshotLoader           快照加载器
     * @param ruleEngine               多态约束评估引擎契约
     * @param ceilingPolicy            根部门操作者资格策略
     * @param compliancePolicy         全局静态约束合规裁决策略
     * @param operatorProvider         当前操作者提供方
     * @param auditRecorder            显式业务变更审计登记端口
     */
    public StructuredConstraintManagementService(
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            RoleJpaRepository roleRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            RbacSnapshotPersistenceLoader snapshotLoader,
            ConstraintRuleEngine ruleEngine,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.systemRepo = systemRepo;
        this.switchRepo = switchRepo;
        this.roleRepo = roleRepo;
        this.constraintRepo = constraintRepo;
        this.constraintRoleMemberRepo = constraintRoleMemberRepo;
        this.constraintUiMemberRepo = constraintUiMemberRepo;
        this.snapshotLoader = snapshotLoader;
        this.ruleEngine = ruleEngine;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 查询指定业务系统的 6 类约束类别总开关状态及按可选维度过滤后的约束规则列表。
     *
     * @param systemCode      目标业务系统编码
     * @param dimensionFilter 可选的维度过滤字符串
     * @return 系统约束总开关与规则列表视图
     */
    @Override
    @Transactional(readOnly = true)
    public SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter) {
        SystemEntity system = requireSystem(systemCode);
        Map<String, Boolean> switches = loadSwitchMap(system.getId());
        List<ConstraintRuleSpec> rules = snapshotLoader.loadSystemConstraintSpecs(system).stream()
                .filter(r -> dimensionFilter == null || dimensionFilter.isBlank()
                        || r.dimension().name().equalsIgnoreCase(dimensionFilter.trim()))
                .toList();
        return new SystemConstraintsViewResult(system.getId(), system.getCode(), system.getName(), switches, rules);
    }

    /**
     * 创建并立即启用一条新的 RBAC2 约束规则（静态规则同步复核存量数据，动态规则守护最后可操作 {@code SUPER_ADMIN}）。
     *
     * @param cmd 创建约束规则命令
     * @return 已落库的约束规则规约
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_CREATED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec createConstraint(CreateConstraintCommand cmd) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        SystemEntity system = requireSystem(cmd.systemCode());
        ConstraintDimension dim = parseDimension(cmd.dimension());
        ConstraintKind kind = parseKind(cmd.kind());

        ConstraintRuleSpec draft = new ConstraintRuleSpec(
                null,
                system.getId(),
                system.getCode(),
                cmd.code().trim(),
                cmd.name().trim(),
                cmd.description(),
                dim,
                kind,
                cmd.scope().trim(),
                cmd.minCount(),
                cmd.maxCount(),
                true,
                0L,
                cmd.targetRoleId(),
                cmd.memberRoleIds() == null ? Set.of() : Set.copyOf(cmd.memberRoleIds()),
                cmd.antecedentRoleId(),
                cmd.consequentRoleIds() == null ? Set.of() : Set.copyOf(cmd.consequentRoleIds()),
                cmd.targetUiResourceId(),
                cmd.memberUiResourceIds() == null ? Set.of() : Set.copyOf(cmd.memberUiResourceIds()),
                cmd.antecedentUiResourceId(),
                cmd.consequentUiResourceIds() == null ? Set.of() : Set.copyOf(cmd.consequentUiResourceIds()));

        ruleEngine.validateRuleDefinition(draft);
        validateReferencedMembersExistAndNotDirectory(system.getId(), draft);

        snapshotLoader.lockAndBumpGlobalGrantVersion();
        if (constraintRepo.findBySystemIdAndCode(system.getId(), draft.code()).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "同系统约束编码已存在: " + draft.code());
        }

        ConstraintRuleEntity entity = new ConstraintRuleEntity();
        entity.setSystemId(system.getId());
        entity.setCode(draft.code());
        entity.setName(draft.name());
        entity.setDescription(draft.description());
        entity.setDimension(dim.name());
        entity.setKind(kind.name());
        entity.setScope(draft.scope());
        entity.setMinCount(draft.minCount());
        entity.setMaxCount(draft.maxCount());
        entity.setStatus("ENABLED");
        entity = constraintRepo.saveAndFlush(entity);

        persistRuleMembers(entity.getId(), system.getId(), draft);
        systemRepo.incrementSystemGrantVersion(system.getId());

        EnforcementPhase phase = ruleEngine.getRequired(draft.key()).phase();
        if (phase == EnforcementPhase.STATIC_MUTATION) {
            BusinessErrorCode err = dim == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            compliancePolicy.assertAllEnabledSystemsCompliant(
                    snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                    snapshotLoader.loadGlobalAdjacency(),
                    null,
                    null,
                    null,
                    err);
        }

        ConstraintRuleSpec savedSpec = reloadSingleSpec(system, entity.getId());
        auditRecorder.recordMutation(
                String.valueOf(entity.getId()),
                "创建约束规则 " + draft.code() + " (" + draft.scope() + ")",
                Map.of(),
                Map.of("code", draft.code(), "dimension", dim.name(), "kind", kind.name(), "scope", draft.scope()));
        return savedSpec;
    }

    /**
     * 启用一条已停用的约束规则，校验乐观锁版本号并对静态规则复核全库现存数据合规性。
     *
     * @param command 变更约束状态命令
     * @return 启用后的最新约束规则规约
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_ENABLED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        ConstraintRuleEntity entity = requireConstraint(command.constraintId());
        if (entity.getVersion() != command.expectedVersion()) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本已过期，请刷新重试");
        }
        SystemEntity system = systemRepo.findById(entity.getSystemId()).orElseThrow();
        entity.setStatus("ENABLED");
        constraintRepo.saveAndFlush(entity);
        systemRepo.incrementSystemGrantVersion(system.getId());

        ConstraintRuleSpec spec = reloadSingleSpec(system, entity.getId());
        if (ruleEngine.getRequired(spec.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
            BusinessErrorCode err = spec.dimension() == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            compliancePolicy.assertAllEnabledSystemsCompliant(
                    snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                    snapshotLoader.loadGlobalAdjacency(),
                    null,
                    null,
                    null,
                    err);
        }
        auditRecorder.recordMutation(
                String.valueOf(entity.getId()),
                "启用约束规则 " + entity.getCode(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED"));
        return spec;
    }

    /**
     * 停用一条现有约束规则并推进目标系统授权版本。
     *
     * @param command 变更约束状态命令
     * @return 停用后的最新约束规则规约
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DISABLED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ConstraintRuleEntity entity = requireConstraint(command.constraintId());
        if (entity.getVersion() != command.expectedVersion()) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本已过期，请刷新重试");
        }
        SystemEntity system = systemRepo.findById(entity.getSystemId()).orElseThrow();
        entity.setStatus("DISABLED");
        constraintRepo.saveAndFlush(entity);
        systemRepo.incrementSystemGrantVersion(system.getId());
        auditRecorder.recordMutation(
                String.valueOf(entity.getId()),
                "停用约束规则 " + entity.getCode(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED"));
        return reloadSingleSpec(system, entity.getId());
    }

    /**
     * 物理删除一条已处于停用态的约束规则及其关联成员记录。
     *
     * @param constraintId 待删除约束规则主键 ID
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DELETED", objectType = "CONSTRAINT_RULE")
    public void deleteDisabledConstraint(long constraintId) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ConstraintRuleEntity entity = requireConstraint(constraintId);
        if ("ENABLED".equals(entity.getStatus())) {
            throw new BusinessException(
                    BusinessErrorCode.CONSTRAINT_ACTIVE_DELETE_FORBIDDEN,
                    "启用态约束规则禁止直接删除，请先停用该规则后再删除");
        }
        constraintRoleMemberRepo.deleteByConstraintId(constraintId);
        constraintUiMemberRepo.deleteByConstraintId(constraintId);
        constraintRepo.delete(entity);
        constraintRepo.flush();
        auditRecorder.recordMutation(
                String.valueOf(constraintId),
                "删除已停用约束规则 " + entity.getCode(),
                Map.of("code", entity.getCode(), "status", "DISABLED"),
                Map.of("deleted", true));
    }

    /**
     * 切换业务系统的单类 RBAC2 约束总开关状态。
     *
     * @param command 切换系统约束类别开关命令
     * @return 该系统全部 6 类约束开关的最新启停映射
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "SYSTEM_CONSTRAINT_SWITCH_TOGGLED", objectType = "SYSTEM_SWITCH")
    public Map<String, Boolean> toggleSystemConstraintSwitch(ToggleSystemSwitchCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        SystemEntity system = systemRepo.findById(command.systemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在"));
        SystemConstraintSwitchEntity sw = switchRepo
                .findById(new SystemConstraintSwitchEntity.IdKey(system.getId(), command.category()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "未知约束开关类别: " + command.category()));
        if (sw.getVersion() != command.expectedVersion()) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束开关版本冲突，请刷新重试");
        }
        boolean before = sw.isEnabled();
        sw.setEnabled(command.enabled());
        switchRepo.saveAndFlush(sw);
        systemRepo.incrementSystemGrantVersion(system.getId());

        if (command.enabled()) {
            BusinessErrorCode err = command.category().startsWith("ROLE_PERMISSION")
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            compliancePolicy.assertAllEnabledSystemsCompliant(
                    snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                    snapshotLoader.loadGlobalAdjacency(),
                    null,
                    null,
                    null,
                    err);
        }
        auditRecorder.recordMutation(
                system.getCode() + ":" + command.category(),
                "切换系统 " + system.getCode() + " 约束类别开关 " + command.category(),
                Map.of("enabled", before),
                Map.of("enabled", command.enabled()));
        return loadSwitchMap(system.getId());
    }

    /**
     * 校验约束草稿引用的全部角色或同系统 UI 节点真实存在，且角色-权限约束未引用不可赋权的 {@code DIRECTORY} 目录节点。
     */
    void validateReferencedMembersExistAndNotDirectory(long systemId, ConstraintRuleSpec draft) {
        if (draft.dimension() == ConstraintDimension.USER_ROLE) {
            if (draft.targetRoleId() != null && !roleRepo.existsById(draft.targetRoleId())) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在");
            }
            for (Long rid : draft.memberRoleIds()) {
                if (!roleRepo.existsById(rid)) {
                    throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "成员角色不存在: " + rid);
                }
            }
            if (draft.antecedentRoleId() != null && !roleRepo.existsById(draft.antecedentRoleId())) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "前提角色不存在");
            }
            for (Long rid : draft.consequentRoleIds()) {
                if (!roleRepo.existsById(rid)) {
                    throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标共现角色不存在: " + rid);
                }
            }
        } else {
            Map<Long, UiNodeSpec> uiNodes = snapshotLoader.loadSystemUiNodes(systemId);
            if (draft.targetUiResourceId() != null) {
                requireAssignableUiNode(uiNodes, draft.targetUiResourceId());
            }
            for (Long uid : draft.memberUiResourceIds()) {
                requireAssignableUiNode(uiNodes, uid);
            }
            if (draft.antecedentUiResourceId() != null) {
                requireAssignableUiNode(uiNodes, draft.antecedentUiResourceId());
            }
            for (Long uid : draft.consequentUiResourceIds()) {
                requireAssignableUiNode(uiNodes, uid);
            }
        }
    }

    /** 校验单个被引用的 UI 资源属于当前系统且类型为可分配的 {@code MENU} 或 {@code BUTTON}。 */
    private static void requireAssignableUiNode(Map<Long, UiNodeSpec> uiNodes, Long uiId) {
        UiNodeSpec node = uiNodes.get(uiId);
        if (node == null || "DIRECTORY".equals(node.type())) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION,
                    "角色-权限约束仅可引用当前系统内的 MENU 或 BUTTON 节点，非法节点: " + uiId);
        }
    }

    /** 按约束维度将规则草稿的角色成员或 UI 成员持久化至对应成员关系子表。 */
    private void persistRuleMembers(long constraintId, long systemId, ConstraintRuleSpec draft) {
        if (draft.dimension() == ConstraintDimension.USER_ROLE) {
            if (draft.targetRoleId() != null) {
                constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, draft.targetRoleId(), "TARGET"));
            }
            for (Long rid : draft.memberRoleIds()) {
                constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, rid, "MEMBER"));
            }
            if (draft.antecedentRoleId() != null) {
                constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, draft.antecedentRoleId(), "ANTECEDENT"));
            }
            for (Long rid : draft.consequentRoleIds()) {
                constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, rid, "CONSEQUENT"));
            }
            constraintRoleMemberRepo.flush();
        } else {
            if (draft.targetUiResourceId() != null) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, draft.targetUiResourceId(), "TARGET"));
            }
            for (Long uid : draft.memberUiResourceIds()) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, uid, "MEMBER"));
            }
            if (draft.antecedentUiResourceId() != null) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, draft.antecedentUiResourceId(), "ANTECEDENT"));
            }
            for (Long uid : draft.consequentUiResourceIds()) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, uid, "CONSEQUENT"));
            }
            constraintUiMemberRepo.flush();
        }
    }

    /** 重新加载指定单条约束规则及其成员记录并转换为 {@link ConstraintRuleSpec}。 */
    private ConstraintRuleSpec reloadSingleSpec(SystemEntity system, long constraintId) {
        ConstraintRuleEntity entity = requireConstraint(constraintId);
        return snapshotLoader.toRuleSpec(
                system.getCode(),
                entity,
                constraintRoleMemberRepo.findByIdConstraintId(constraintId),
                constraintUiMemberRepo.findByIdConstraintId(constraintId));
    }

    /** 读取指定业务系统的 6 类约束总开关映射。 */
    private Map<String, Boolean> loadSwitchMap(long systemId) {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (SystemConstraintSwitchEntity sw : switchRepo.findByIdSystemId(systemId)) {
            map.put(sw.getId().getCategory(), sw.isEnabled());
        }
        return Map.copyOf(map);
    }

    /** 按业务系统编码查询系统实体，不存在时抛出 {@code SYSTEM_NOT_FOUND}。 */
    private SystemEntity requireSystem(String code) {
        return systemRepo.findByCode(code)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + code));
    }

    /** 按约束规则主键查询规则实体，不存在时抛出 {@code CONSTRAINT_NOT_FOUND}。 */
    private ConstraintRuleEntity requireConstraint(long id) {
        return constraintRepo.findById(id)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.CONSTRAINT_NOT_FOUND, "约束规则不存在: " + id));
    }

    /** 解析并校验约束维度枚举字符串。 */
    private static ConstraintDimension parseDimension(String val) {
        try {
            return ConstraintDimension.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束维度: " + val);
        }
    }

    /** 解析并校验约束类别枚举字符串。 */
    private static ConstraintKind parseKind(String val) {
        try {
            return ConstraintKind.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束类别: " + val);
        }
    }
}
