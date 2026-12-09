package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.PreserveOperableSuperAdmin;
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
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.port.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 结构化设计（{@code structured}）RBAC2 双维度六类约束管理服务（{@code CON-01}、{@code CON-02}）。
 *
 * <p>通过 {@link ConstraintEvaluatorRegistry} 多态分派，不含任何按 {@code scope} 的分支判断，支持新增自定义 {@code scope} 评估器。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured")
public class StructuredConstraintManagementService implements ConstraintManagementUseCase {

    private final SystemJpaRepository systemRepo;
    private final SystemConstraintSwitchJpaRepository switchRepo;
    private final RoleJpaRepository roleRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintRoleMemberJpaRepository constraintRoleMemberRepo;
    private final ConstraintUiMemberJpaRepository constraintUiMemberRepo;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final ConstraintEvaluatorRegistry evaluatorRegistry;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配结构化约束管理事务脚本所需的系统/约束表仓储、快照加载器、多态评估器注册表、业务策略与审计端口。
     *
     * <p>职责：聚焦本用例涉及的约束规则与系统开关表仓储及纯业务策略，不再通过大而全的共享持久化支持类暴露全部 20 个仓储。
     * <p>GRASP：控制器（Controller）与多态（Polymorphism）。在事务脚本内组织数据读写，同时将规则定义校验和静态存量校验委托给多态注册表与策略层。
     *
     * @param systemRepo               业务系统表仓储
     * @param switchRepo               系统约束类别开关表仓储
     * @param roleRepo                 角色表仓储
     * @param constraintRepo           约束规则主表仓储
     * @param constraintRoleMemberRepo 约束角色成员表仓储
     * @param constraintUiMemberRepo   约束 UI 成员表仓储
     * @param snapshotLoader           快照加载器
     * @param evaluatorRegistry        多态约束评估器注册表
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
            ConstraintEvaluatorRegistry evaluatorRegistry,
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
        this.evaluatorRegistry = evaluatorRegistry;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 查询指定业务系统的 6 类约束类别总开关状态及按可选维度过滤后的约束规则列表。
     *
     * <p>职责：读取目标系统的开关表与完整规则规约列表并按 {@code USER_ROLE} / {@code ROLE_PERMISSION} 过滤返回。
     * <p>GRASP：信息专家（Information Expert）。直接组装系统约束管理界面的只读总览数据。
     *
     * @param systemCode      目标业务系统编码
     * @param dimensionFilter 可选的维度过滤字符串（为空时返回全部维度）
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
     * <p>职责：先执行零 I/O 多态规则结构校验与成员存在性核验，再获取 L3 协调锁落库规则与成员、推进系统授权版本号，
     * 对静态规则委托 {@link StaticConstraintCompliancePolicy} 核验存量数据，最后登记审计。
     * <p>GRASP：控制器（Controller）与多态（Polymorphism）。新建动态约束可能锁死管理员会话，故显式标注 {@link PreserveOperableSuperAdmin}。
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

        evaluatorRegistry.validateRuleDefinition(draft);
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

        EnforcementPhase phase = evaluatorRegistry.getRequired(draft.key()).phase();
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
     * <p>职责：核验根部门资格与乐观锁版本号，更新状态为 {@code ENABLED} 并推进系统授权版本号，违规时回滚整笔事务。
     * <p>GRASP：控制器（Controller）。启用约束属于收紧限制操作，叠加 {@link PreserveOperableSuperAdmin} 守护超管可登录性。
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
        if (evaluatorRegistry.getRequired(spec.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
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
     * <p>职责：核对乐观锁版本号后将规则切换为 {@code DISABLED}，使处于动态冲突的会话可在下次快照刷新时自动解除限制。
     * <p>GRASP：控制器（Controller）。停用约束属于放宽限制操作，无需触发最后超管全表校验。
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
     * 物理删除一条已处于 {@code DISABLED} 停用态的约束规则及其关联成员记录，释放同系统规则编码复用。
     *
     * <p>职责：强制拦截对 {@code ENABLED} 启用态规则的直接删除请求（返回 {@code 409 CONSTRAINT_ACTIVE_DELETE_FORBIDDEN}）。
     * <p>GRASP：控制器（Controller）。保障“先停用、后删除”的两阶段安全状态机。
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
     * 切换业务系统的单类 RBAC2 约束总开关状态（带乐观锁版本号核对，开启开关时复核存量静态合规与超管可登录底线）。
     *
     * <p>职责：更新 {@code sys_system_constraint_switch} 并推进 {@code system_grant_version}，当开启开关导致现存数据违规时原子回滚。
     * <p>GRASP：控制器（Controller）。挂载 {@link PreserveOperableSuperAdmin} 阻止开启权限中心冲突开关导致最后一位超管无法登录。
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
     *
     * <p>职责：在写入成员子表前完成引用完整性与节点可分配性检查。
     *
     * @param systemId 目标业务系统主键 ID
     * @param draft    待持久化的约束规则草稿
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

    /**
     * 校验单个被引用的 UI 资源属于当前系统且类型为可分配的 {@code MENU} 或 {@code BUTTON}。
     *
     * <p>职责：拒绝跨系统 UI 引用或对导航目录建约束。
     *
     * @param uiNodes 当前系统的 UI 节点映射
     * @param uiId    待校验的 UI 资源 ID
     */
    private static void requireAssignableUiNode(Map<Long, UiNodeSpec> uiNodes, Long uiId) {
        UiNodeSpec node = uiNodes.get(uiId);
        if (node == null || "DIRECTORY".equals(node.type())) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION,
                    "角色-权限约束仅可引用当前系统内的 MENU 或 BUTTON 节点，非法节点: " + uiId);
        }
    }

    /**
     * 按约束维度将规则草稿的角色成员或 UI 成员持久化至对应成员关系子表。
     *
     * <p>职责：保存 {@code TARGET} / {@code MEMBER} / {@code ANTECEDENT} / {@code CONSEQUENT} 成员行并刷入当前事务。
     *
     * @param constraintId 已生成的主表约束 ID
     * @param systemId     所属业务系统 ID
     * @param draft        约束规则草稿
     */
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

    /**
     * 重新加载指定单条约束规则及其成员记录并转换为 {@link ConstraintRuleSpec}。
     *
     * <p>职责：保证返回给前端的规则规约携带最新数据库乐观锁版本号。
     *
     * @param system       所属业务系统实体
     * @param constraintId 约束规则主键 ID
     * @return 最新约束规则规约
     */
    private ConstraintRuleSpec reloadSingleSpec(SystemEntity system, long constraintId) {
        ConstraintRuleEntity entity = requireConstraint(constraintId);
        return snapshotLoader.toRuleSpec(
                system.getCode(),
                entity,
                constraintRoleMemberRepo.findByIdConstraintId(constraintId),
                constraintUiMemberRepo.findByIdConstraintId(constraintId));
    }

    /**
     * 读取指定业务系统的 6 类约束总开关映射（{@code category -> enabled}）。
     *
     * <p>职责：组装开关状态只读映射。
     *
     * @param systemId 业务系统主键 ID
     * @return 不可变的开关状态映射
     */
    private Map<String, Boolean> loadSwitchMap(long systemId) {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (SystemConstraintSwitchEntity sw : switchRepo.findByIdSystemId(systemId)) {
            map.put(sw.getId().getCategory(), sw.isEnabled());
        }
        return Map.copyOf(map);
    }

    /**
     * 按业务系统编码查询系统实体，不存在时抛出 {@code 404 SYSTEM_NOT_FOUND}。
     *
     * <p>职责：封装系统存在性查询。
     *
     * @param code 业务系统编码
     * @return 已持久化的业务系统实体
     */
    private SystemEntity requireSystem(String code) {
        return systemRepo.findByCode(code)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + code));
    }

    /**
     * 按约束规则主键查询规则实体，不存在时抛出 {@code 404 CONSTRAINT_NOT_FOUND}。
     *
     * <p>职责：封装约束规则存在性查询。
     *
     * @param id 约束规则主键 ID
     * @return 已持久化的约束规则实体
     */
    private ConstraintRuleEntity requireConstraint(long id) {
        return constraintRepo.findById(id)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.CONSTRAINT_NOT_FOUND, "约束规则不存在: " + id));
    }

    /**
     * 解析并校验约束维度枚举字符串（{@code USER_ROLE} / {@code ROLE_PERMISSION}）。
     *
     * <p>职责：将非法维度参数快速转化为 {@code 400 INVALID_CONSTRAINT_DEFINITION}。
     *
     * @param val 请求传入的维度文本
     * @return 解析后的约束维度枚举
     */
    private static ConstraintDimension parseDimension(String val) {
        try {
            return ConstraintDimension.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束维度: " + val);
        }
    }

    /**
     * 解析并校验约束类别枚举字符串（{@code CARDINALITY} / {@code MUTUAL_EXCLUSION} / {@code CO_OCCURRENCE}）。
     *
     * <p>职责：将非法类别参数快速转化为 {@code 400 INVALID_CONSTRAINT_DEFINITION}。
     *
     * @param val 请求传入的类别文本
     * @return 解析后的约束类别枚举
     */
    private static ConstraintKind parseKind(String val) {
        try {
            return ConstraintKind.valueOf(val.trim().toUpperCase());
        } catch (Exception ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束类别: " + val);
        }
    }
}
