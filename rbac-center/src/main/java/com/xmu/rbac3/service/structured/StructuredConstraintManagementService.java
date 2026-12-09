package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.GrantMutationContext;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 结构化设计（{@code structured}）RBAC2 双维度六类（11 种 scope）约束管理服务（{@code CON-01}、{@code CON-02}）。
 *
 * <p>通过 {@code ConstraintEvaluatorRegistry} 多态分派，不含任何按 {@code scope} 的 {@code switch} 分支，完整满足开闭原则（OCP）。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured")
public class StructuredConstraintManagementService implements ConstraintManagementUseCase {

    private final SharedRbacPersistenceSupport support;
    private final CurrentOperatorProvider operatorProvider;

    public StructuredConstraintManagementService(
            SharedRbacPersistenceSupport support,
            CurrentOperatorProvider operatorProvider) {
        this.support = support;
        this.operatorProvider = operatorProvider;
    }

    @Override
    @Transactional(readOnly = true)
    public SystemConstraintsViewResult listSystemConstraints(String systemCode, String dimensionFilter) {
        SystemEntity system = requireSystem(systemCode);
        Map<String, Boolean> switches = loadSwitchMap(system.getId());
        List<ConstraintRuleSpec> rules = support.loadSystemConstraintSpecs(system).stream()
                .filter(r -> dimensionFilter == null || dimensionFilter.isBlank()
                        || r.dimension().name().equalsIgnoreCase(dimensionFilter.trim()))
                .toList();
        return new SystemConstraintsViewResult(system.getId(), system.getCode(), system.getName(), switches, rules);
    }

    /**
     * 责任：创建并启用 RBAC2 约束规则（静态规则校验存量合规；动态规则守护最后有效 SUPER_ADMIN 后允许提交）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_CREATED", objectType = "CONSTRAINT_RULE", checkLastAdmin = true)
    public ConstraintRuleSpec createConstraint(CreateConstraintCommand cmd) {
        requireRootOperator();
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

        // 零 I/O 多态定义结构校验（达成 OCP）
        support.constraintEvaluatorRegistry().validateRuleDefinition(draft);
        validateReferencedMembersExistAndNotDirectory(system.getId(), draft);

        support.lockAndBumpGlobalGrantVersion();
        if (support.constraintRepo().findBySystemIdAndCode(system.getId(), draft.code()).isPresent()) {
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
        entity = support.constraintRepo().saveAndFlush(entity);

        persistRuleMembers(entity.getId(), system.getId(), draft);
        support.systemRepo().incrementSystemGrantVersion(system.getId());

        // 若为静态或角色-权限约束且系统开关开启，立即复核存量数据，违规整次事务回滚
        EnforcementPhase phase = support.constraintEvaluatorRegistry().getRequired(draft.key()).phase();
        if (phase == EnforcementPhase.STATIC_MUTATION) {
            BusinessErrorCode err = dim == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            support.assertAllEnabledSystemsStaticAndRolePermCompliant(
                    support.loadGlobalAdjacency(), null, null, null, err);
        }

        ConstraintRuleSpec savedSpec = reloadSingleSpec(system, entity.getId());
        GrantMutationContext.record(
                String.valueOf(entity.getId()),
                "创建约束规则 " + draft.code() + " (" + draft.scope() + ")",
                Map.of(),
                Map.of("code", draft.code(), "dimension", dim.name(), "kind", kind.name(), "scope", draft.scope()));
        return savedSpec;
    }

    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_ENABLED", objectType = "CONSTRAINT_RULE", checkLastAdmin = true)
    public ConstraintRuleSpec enableConstraint(ChangeConstraintStatusCommand command) {
        requireRootOperator();
        support.lockAndBumpGlobalGrantVersion();
        ConstraintRuleEntity entity = requireConstraint(command.constraintId());
        if (entity.getVersion() != command.expectedVersion()) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本已过期，请刷新重试");
        }
        SystemEntity system = support.systemRepo().findById(entity.getSystemId()).orElseThrow();
        entity.setStatus("ENABLED");
        support.constraintRepo().saveAndFlush(entity);
        support.systemRepo().incrementSystemGrantVersion(system.getId());

        ConstraintRuleSpec spec = reloadSingleSpec(system, entity.getId());
        if (support.constraintEvaluatorRegistry().getRequired(spec.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
            BusinessErrorCode err = spec.dimension() == ConstraintDimension.ROLE_PERMISSION
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            support.assertAllEnabledSystemsStaticAndRolePermCompliant(
                    support.loadGlobalAdjacency(), null, null, null, err);
        }
        GrantMutationContext.record(
                String.valueOf(entity.getId()), "启用约束规则 " + entity.getCode(),
                Map.of("status", "DISABLED"), Map.of("status", "ENABLED"));
        return spec;
    }

    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DISABLED", objectType = "CONSTRAINT_RULE", checkLastAdmin = false)
    public ConstraintRuleSpec disableConstraint(ChangeConstraintStatusCommand command) {
        requireRootOperator();
        ConstraintRuleEntity entity = requireConstraint(command.constraintId());
        if (entity.getVersion() != command.expectedVersion()) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束规则版本已过期，请刷新重试");
        }
        SystemEntity system = support.systemRepo().findById(entity.getSystemId()).orElseThrow();
        entity.setStatus("DISABLED");
        support.constraintRepo().saveAndFlush(entity);
        support.systemRepo().incrementSystemGrantVersion(system.getId());
        GrantMutationContext.record(
                String.valueOf(entity.getId()), "停用约束规则 " + entity.getCode(),
                Map.of("status", "ENABLED"), Map.of("status", "DISABLED"));
        return reloadSingleSpec(system, entity.getId());
    }

    /**
     * 责任：物理删除已处于 {@code DISABLED} 状态的约束规则，释放同系统 {@code code} 复用；禁止直接删除启用态规则。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "CONSTRAINT_RULE_DELETED", objectType = "CONSTRAINT_RULE", checkLastAdmin = false)
    public void deleteDisabledConstraint(long constraintId) {
        requireRootOperator();
        ConstraintRuleEntity entity = requireConstraint(constraintId);
        if ("ENABLED".equals(entity.getStatus())) {
            throw new BusinessException(
                    BusinessErrorCode.CONSTRAINT_ACTIVE_DELETE_FORBIDDEN,
                    "启用态约束规则禁止直接删除，请先停用该规则后再删除");
        }
        support.constraintRoleMemberRepo().deleteByConstraintId(constraintId);
        support.constraintUiMemberRepo().deleteByConstraintId(constraintId);
        support.constraintRepo().delete(entity);
        support.constraintRepo().flush();
        GrantMutationContext.record(
                String.valueOf(constraintId), "删除已停用约束规则 " + entity.getCode(),
                Map.of("code", entity.getCode(), "status", "DISABLED"), Map.of("deleted", true));
    }

    @Override
    @Transactional
    @GrantMutation(eventType = "SYSTEM_CONSTRAINT_SWITCH_TOGGLED", objectType = "SYSTEM_SWITCH", checkLastAdmin = true)
    public Map<String, Boolean> toggleSystemConstraintSwitch(ToggleSystemSwitchCommand command) {
        requireRootOperator();
        support.lockAndBumpGlobalGrantVersion();
        SystemEntity system = support.systemRepo().findById(command.systemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在"));
        SystemConstraintSwitchEntity sw = support.switchRepo()
                .findById(new SystemConstraintSwitchEntity.IdKey(system.getId(), command.category()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "未知约束开关类别: " + command.category()));
        if (sw.getVersion() != command.expectedVersion()) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束开关版本冲突，请刷新重试");
        }
        boolean before = sw.isEnabled();
        sw.setEnabled(command.enabled());
        support.switchRepo().saveAndFlush(sw);
        support.systemRepo().incrementSystemGrantVersion(system.getId());

        if (command.enabled()) {
            BusinessErrorCode err = command.category().startsWith("ROLE_PERMISSION")
                    ? BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION
                    : BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION;
            support.assertAllEnabledSystemsStaticAndRolePermCompliant(
                    support.loadGlobalAdjacency(), null, null, null, err);
        }
        GrantMutationContext.record(
                system.getCode() + ":" + command.category(),
                "切换系统 " + system.getCode() + " 约束类别开关 " + command.category(),
                Map.of("enabled", before), Map.of("enabled", command.enabled()));
        return loadSwitchMap(system.getId());
    }

    void validateReferencedMembersExistAndNotDirectory(long systemId, ConstraintRuleSpec draft) {
        if (draft.dimension() == ConstraintDimension.USER_ROLE) {
            if (draft.targetRoleId() != null && !support.roleRepo().existsById(draft.targetRoleId())) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在");
            }
            for (Long rid : draft.memberRoleIds()) {
                if (!support.roleRepo().existsById(rid)) {
                    throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "成员角色不存在: " + rid);
                }
            }
            if (draft.antecedentRoleId() != null && !support.roleRepo().existsById(draft.antecedentRoleId())) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "前提角色不存在");
            }
            for (Long rid : draft.consequentRoleIds()) {
                if (!support.roleRepo().existsById(rid)) {
                    throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标共现角色不存在: " + rid);
                }
            }
        } else {
            Map<Long, UiNodeSpec> uiNodes = support.loadSystemUiNodes(systemId);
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

    private static void requireAssignableUiNode(Map<Long, UiNodeSpec> uiNodes, Long uiId) {
        UiNodeSpec node = uiNodes.get(uiId);
        if (node == null || "DIRECTORY".equals(node.type())) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION,
                    "角色-权限约束仅可引用当前系统内的 MENU 或 BUTTON 节点，非法节点: " + uiId);
        }
    }

    private void persistRuleMembers(long constraintId, long systemId, ConstraintRuleSpec draft) {
        if (draft.dimension() == ConstraintDimension.USER_ROLE) {
            if (draft.targetRoleId() != null) {
                support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(constraintId, draft.targetRoleId(), "TARGET"));
            }
            for (Long rid : draft.memberRoleIds()) {
                support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(constraintId, rid, "MEMBER"));
            }
            if (draft.antecedentRoleId() != null) {
                support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(constraintId, draft.antecedentRoleId(), "ANTECEDENT"));
            }
            for (Long rid : draft.consequentRoleIds()) {
                support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(constraintId, rid, "CONSEQUENT"));
            }
            support.constraintRoleMemberRepo().flush();
        } else {
            if (draft.targetUiResourceId() != null) {
                support.constraintUiMemberRepo().save(new ConstraintUiMemberEntity(constraintId, systemId, draft.targetUiResourceId(), "TARGET"));
            }
            for (Long uid : draft.memberUiResourceIds()) {
                support.constraintUiMemberRepo().save(new ConstraintUiMemberEntity(constraintId, systemId, uid, "MEMBER"));
            }
            if (draft.antecedentUiResourceId() != null) {
                support.constraintUiMemberRepo().save(new ConstraintUiMemberEntity(constraintId, systemId, draft.antecedentUiResourceId(), "ANTECEDENT"));
            }
            for (Long uid : draft.consequentUiResourceIds()) {
                support.constraintUiMemberRepo().save(new ConstraintUiMemberEntity(constraintId, systemId, uid, "CONSEQUENT"));
            }
            support.constraintUiMemberRepo().flush();
        }
    }

    private ConstraintRuleSpec reloadSingleSpec(SystemEntity system, long constraintId) {
        ConstraintRuleEntity entity = requireConstraint(constraintId);
        return support.toRuleSpec(
                system.getCode(),
                entity,
                support.constraintRoleMemberRepo().findByIdConstraintId(constraintId),
                support.constraintUiMemberRepo().findByIdConstraintId(constraintId));
    }

    private Map<String, Boolean> loadSwitchMap(long systemId) {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (SystemConstraintSwitchEntity sw : support.switchRepo().findByIdSystemId(systemId)) {
            map.put(sw.getId().getCategory(), sw.isEnabled());
        }
        return Map.copyOf(map);
    }

    private OperatorContext requireRootOperator() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        if (!actor.isRootDepartmentMember()) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "RBAC2 约束规则与开关管理仅限根部门管理用户执行");
        }
        return actor;
    }

    private SystemEntity requireSystem(String code) {
        return support.systemRepo().findByCode(code)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + code));
    }

    private ConstraintRuleEntity requireConstraint(long id) {
        return support.constraintRepo().findById(id)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.CONSTRAINT_NOT_FOUND, "约束规则不存在: " + id));
    }

    private static ConstraintDimension parseDimension(String val) {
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
