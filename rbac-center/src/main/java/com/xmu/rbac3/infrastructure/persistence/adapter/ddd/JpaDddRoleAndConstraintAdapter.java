package com.xmu.rbac3.infrastructure.persistence.adapter.ddd;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleUiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.ConstraintRuleAggregate;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.DddRoleConstraintRepository;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.RoleHierarchyGraph;
import com.xmu.rbac3.service.ddd.domain.DddRoleConstraintDomain.RoleSystemGrantAggregate;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase.SystemConstraintsViewResult;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.UiGrantNodeView;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;

/**
 * DDD 专属持久化仓储适配器：将共享 JPA Entity 还原为 DDD 领域聚合根并完成 HMAC 验签与重签。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
public class JpaDddRoleAndConstraintAdapter implements DddRoleConstraintRepository {

    private final SharedRbacPersistenceSupport support;

    public JpaDddRoleAndConstraintAdapter(SharedRbacPersistenceSupport support) {
        this.support = support;
    }

    @Override
    public void acquireGlobalGraphLock() {
        support.lockAndBumpGlobalGrantVersion();
    }

    @Override
    public RoleHierarchyGraph loadGlobalGraph() {
        List<RoleNodeItem> nodes = support.roleRepo().findAllByOrderByIdAsc().stream()
                .map(r -> new RoleNodeItem(
                        r.getId(), r.getCode(), r.getName(), r.getDescription(),
                        r.getStatus(), r.isBuiltin(), r.getClosureVersion(), r.getVersion()))
                .toList();
        return new RoleHierarchyGraph(nodes, support.loadGlobalAdjacency());
    }

    @Override
    public void persistAddedEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestorIds) {
        support.hierarchyRepo().saveAndFlush(new RoleHierarchyEntity(seniorId, juniorId));
        if (!affectedAncestorIds.isEmpty()) {
            support.roleRepo().bumpClosureVersions(affectedAncestorIds);
        }
    }

    @Override
    public void persistRemovedEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestorIds) {
        support.hierarchyRepo().deleteById(new RoleHierarchyEntity.EdgeKey(seniorId, juniorId));
        support.hierarchyRepo().flush();
        if (!affectedAncestorIds.isEmpty()) {
            support.roleRepo().bumpClosureVersions(affectedAncestorIds);
        }
    }

    @Override
    public Set<Long> computeAddedEffectiveUiForSeniorAcrossSystems(
            OperatorContext actor, Map<Long, Set<Long>> beforeAdj, Map<Long, Set<Long>> afterAdj, long seniorId) {
        if (actor.isEffectiveSuperAdmin()) {
            return Set.of();
        }
        Set<Long> enabledRoles = support.roleRepo().findAllByOrderByIdAsc().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Set<Long> beforeClosure = RbacDerivationAlgorithms.computeEnabledClosure(List.of(seniorId), enabledRoles, beforeAdj);
        Set<Long> afterClosure = RbacDerivationAlgorithms.computeEnabledClosure(List.of(seniorId), enabledRoles, afterAdj);
        for (SystemEntity sys : support.systemRepo().findAll()) {
            if (!"ENABLED".equals(sys.getStatus())) continue;
            Map<Long, UiNodeSpec> uiNodes = support.loadSystemUiNodes(sys.getId());
            Map<Long, Set<Long>> grants = support.loadVerifiedDirectGrantsBySystem(sys.getId());
            Set<Long> beforeRaw = new LinkedHashSet<>();
            beforeClosure.forEach(r -> beforeRaw.addAll(grants.getOrDefault(r, Set.of())));
            Set<Long> afterRaw = new LinkedHashSet<>();
            afterClosure.forEach(r -> afterRaw.addAll(grants.getOrDefault(r, Set.of())));
            Set<Long> delta = new LinkedHashSet<>(RbacDerivationAlgorithms.computeEffectiveUiIds(afterRaw, uiNodes));
            delta.removeAll(RbacDerivationAlgorithms.computeEffectiveUiIds(beforeRaw, uiNodes));
            if (!actor.ceilingUiIdsForSystem(sys.getCode()).containsAll(delta)) {
                throw new BusinessException(
                        BusinessErrorCode.PRIVILEGE_CEILING_EXCEEDED,
                        "添加继承边导致上级角色在系统 " + sys.getCode() + " 新增的有效权限超出当前会话授权上界");
            }
        }
        return Set.of();
    }

    @Override
    public RoleSystemGrantAggregate loadRoleSystemGrantForUpdate(long roleId, String systemCode) {
        SystemEntity system = requireSystem(systemCode);
        RoleEntity role = support.roleRepo().findByIdForUpdate(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在"));
        Map<Long, Set<Long>> direct = support.loadVerifiedDirectGrantsBySystem(system.getId());
        return new RoleSystemGrantAggregate(
                role.getId(),
                role.getCode(),
                role.isBuiltin(),
                system.getId(),
                system.getCode(),
                support.loadSystemUiNodes(system.getId()),
                direct.getOrDefault(role.getId(), Set.of()));
    }

    @Override
    public RoleSystemGrantViewResult loadRoleSystemGrantView(long roleId, String systemCode) {
        RoleEntity role = support.roleRepo().findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在"));
        SystemEntity system = requireSystem(systemCode);
        return buildGrantView(role, system);
    }

    @Override
    public RoleSystemGrantViewResult saveReplacedRoleSystemGrants(
            RoleSystemGrantAggregate aggregate, Set<Long> affectedAncestorIds) {
        support.roleUiRepo().deleteBySystemIdAndRoleId(aggregate.systemId(), aggregate.roleId());
        support.roleUiRepo().flush();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String macKeyVer = support.rowIntegrityMacPort().currentMacKeyVersion();
        for (Long uiId : aggregate.directUiIds()) {
            RoleUiResourceEntity g = new RoleUiResourceEntity();
            g.setId(new RoleUiResourceEntity.GrantKey(aggregate.systemId(), aggregate.roleId(), uiId));
            g.setGrantedAt(now);
            g.setMacKeyVersion(macKeyVer);
            g.setIntegrityMac(support.rowIntegrityMacPort().signRoleUiGrantRelation(
                    aggregate.systemId(), aggregate.roleId(), uiId, now, macKeyVer));
            support.roleUiRepo().save(g);
        }
        support.roleUiRepo().flush();
        if (!affectedAncestorIds.isEmpty()) {
            support.roleRepo().bumpClosureVersions(affectedAncestorIds);
        }
        RoleEntity role = support.roleRepo().findById(aggregate.roleId()).orElseThrow();
        SystemEntity system = support.systemRepo().findById(aggregate.systemId()).orElseThrow();
        return buildGrantView(role, system);
    }

    @Override
    public void assertAllSystemsStaticAndRolePermissionCompliant(
            Map<Long, Set<Long>> candidateAdjacency,
            Long overrideSystemId,
            Long overrideRoleId,
            Set<Long> overrideDirectUiIds,
            BusinessErrorCode errorCode) {
        support.assertAllEnabledSystemsStaticAndRolePermCompliant(
                candidateAdjacency, overrideSystemId, overrideRoleId, overrideDirectUiIds, errorCode);
    }

    @Override
    public ConstraintRuleAggregate loadConstraintAggregate(long constraintId) {
        ConstraintRuleEntity entity = support.constraintRepo().findById(constraintId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.CONSTRAINT_NOT_FOUND, "约束规则不存在"));
        SystemEntity system = support.systemRepo().findById(entity.getSystemId()).orElseThrow();
        return new ConstraintRuleAggregate(support.toRuleSpec(
                system.getCode(),
                entity,
                support.constraintRoleMemberRepo().findByIdConstraintId(constraintId),
                support.constraintUiMemberRepo().findByIdConstraintId(constraintId)));
    }

    @Override
    public ConstraintRuleSpec persistNewConstraint(ConstraintRuleSpec draft) {
        SystemEntity system = requireSystem(draft.systemCode());
        validateMembersExist(system.getId(), draft);
        if (support.constraintRepo().findBySystemIdAndCode(system.getId(), draft.code()).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "同系统约束编码已存在: " + draft.code());
        }
        ConstraintRuleEntity e = new ConstraintRuleEntity();
        e.setSystemId(system.getId());
        e.setCode(draft.code());
        e.setName(draft.name());
        e.setDescription(draft.description());
        e.setDimension(draft.dimension().name());
        e.setKind(draft.kind().name());
        e.setScope(draft.scope());
        e.setMinCount(draft.minCount());
        e.setMaxCount(draft.maxCount());
        e.setStatus("ENABLED");
        e = support.constraintRepo().saveAndFlush(e);

        if (draft.dimension() == ConstraintDimension.USER_ROLE) {
            if (draft.targetRoleId() != null) {
                support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(e.getId(), draft.targetRoleId(), "TARGET"));
            }
            for (Long rid : draft.memberRoleIds()) {
                support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(e.getId(), rid, "MEMBER"));
            }
            if (draft.antecedentRoleId() != null) {
                support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(e.getId(), draft.antecedentRoleId(), "ANTECEDENT"));
            }
            for (Long rid : draft.consequentRoleIds()) {
                support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(e.getId(), rid, "CONSEQUENT"));
            }
            support.constraintRoleMemberRepo().flush();
        } else {
            if (draft.targetUiResourceId() != null) {
                support.constraintUiMemberRepo().save(new ConstraintUiMemberEntity(e.getId(), system.getId(), draft.targetUiResourceId(), "TARGET"));
            }
            for (Long uid : draft.memberUiResourceIds()) {
                support.constraintUiMemberRepo().save(new ConstraintUiMemberEntity(e.getId(), system.getId(), uid, "MEMBER"));
            }
            if (draft.antecedentUiResourceId() != null) {
                support.constraintUiMemberRepo().save(new ConstraintUiMemberEntity(e.getId(), system.getId(), draft.antecedentUiResourceId(), "ANTECEDENT"));
            }
            for (Long uid : draft.consequentUiResourceIds()) {
                support.constraintUiMemberRepo().save(new ConstraintUiMemberEntity(e.getId(), system.getId(), uid, "CONSEQUENT"));
            }
            support.constraintUiMemberRepo().flush();
        }
        support.systemRepo().incrementSystemGrantVersion(system.getId());
        return loadConstraintAggregate(e.getId()).spec();
    }

    @Override
    public ConstraintRuleSpec updateConstraintEnabledState(long constraintId, boolean enabled) {
        ConstraintRuleEntity entity = support.constraintRepo().findById(constraintId).orElseThrow();
        entity.setStatus(enabled ? "ENABLED" : "DISABLED");
        support.constraintRepo().saveAndFlush(entity);
        support.systemRepo().incrementSystemGrantVersion(entity.getSystemId());
        return loadConstraintAggregate(constraintId).spec();
    }

    @Override
    public void removeDisabledConstraint(long constraintId) {
        ConstraintRuleEntity entity = support.constraintRepo().findById(constraintId).orElseThrow();
        support.constraintRoleMemberRepo().deleteByConstraintId(constraintId);
        support.constraintUiMemberRepo().deleteByConstraintId(constraintId);
        support.constraintRepo().delete(entity);
        support.constraintRepo().flush();
    }

    @Override
    public Map<String, Boolean> updateSystemSwitch(long systemId, String category, boolean enabled, long expectedVersion) {
        SystemEntity system = support.systemRepo().findById(systemId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在"));
        SystemConstraintSwitchEntity sw = support.switchRepo()
                .findById(new SystemConstraintSwitchEntity.IdKey(system.getId(), category))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "未知约束开关类别"));
        if (sw.getVersion() != expectedVersion) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束开关版本冲突");
        }
        sw.setEnabled(enabled);
        support.switchRepo().saveAndFlush(sw);
        support.systemRepo().incrementSystemGrantVersion(system.getId());
        return loadSwitches(system.getId());
    }

    @Override
    public SystemConstraintsViewResult loadSystemConstraintsView(String systemCode, String dimensionFilter) {
        SystemEntity system = requireSystem(systemCode);
        List<ConstraintRuleSpec> rules = support.loadSystemConstraintSpecs(system).stream()
                .filter(r -> dimensionFilter == null || dimensionFilter.isBlank()
                        || r.dimension().name().equalsIgnoreCase(dimensionFilter.trim()))
                .toList();
        return new SystemConstraintsViewResult(
                system.getId(), system.getCode(), system.getName(), loadSwitches(system.getId()), rules);
    }

    private void validateMembersExist(long systemId, ConstraintRuleSpec draft) {
        if (draft.dimension() == ConstraintDimension.USER_ROLE) {
            if (draft.targetRoleId() != null && !support.roleRepo().existsById(draft.targetRoleId())) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在");
            }
            for (Long rid : draft.memberRoleIds()) {
                if (!support.roleRepo().existsById(rid)) throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "成员角色不存在");
            }
            if (draft.antecedentRoleId() != null && !support.roleRepo().existsById(draft.antecedentRoleId())) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "前提角色不存在");
            }
            for (Long rid : draft.consequentRoleIds()) {
                if (!support.roleRepo().existsById(rid)) throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标共现角色不存在");
            }
        } else {
            Map<Long, UiNodeSpec> uiNodes = support.loadSystemUiNodes(systemId);
            for (Long uid : gatherUiIds(draft)) {
                UiNodeSpec n = uiNodes.get(uid);
                if (n == null || "DIRECTORY".equals(n.type())) {
                    throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "仅可引用同系统 MENU/BUTTON 节点");
                }
            }
        }
    }

    private static List<Long> gatherUiIds(ConstraintRuleSpec draft) {
        List<Long> all = new ArrayList<>();
        if (draft.targetUiResourceId() != null) all.add(draft.targetUiResourceId());
        all.addAll(draft.memberUiResourceIds());
        if (draft.antecedentUiResourceId() != null) all.add(draft.antecedentUiResourceId());
        all.addAll(draft.consequentUiResourceIds());
        return all;
    }

    private Map<String, Boolean> loadSwitches(long systemId) {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (SystemConstraintSwitchEntity sw : support.switchRepo().findByIdSystemId(systemId)) {
            map.put(sw.getId().getCategory(), sw.isEnabled());
        }
        return Map.copyOf(map);
    }

    private RoleSystemGrantViewResult buildGrantView(RoleEntity role, SystemEntity system) {
        List<RoleEntity> allRoles = support.roleRepo().findAllByOrderByIdAsc();
        Map<Long, String> codeById = allRoles.stream().collect(Collectors.toMap(RoleEntity::getId, RoleEntity::getCode));
        Set<Long> enabledRoleIds = allRoles.stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = support.loadGlobalAdjacency();
        Map<Long, Set<Long>> directByRole = support.loadVerifiedDirectGrantsBySystem(system.getId());
        Set<Long> directSelf = new TreeSet<>(directByRole.getOrDefault(role.getId(), Set.of()));
        Map<Long, List<List<Long>>> pathsByJunior = RbacDerivationAlgorithms.enumerateAllEnabledPaths(
                role.getId(), enabledRoleIds, adj);
        Set<Long> rawUnion = new LinkedHashSet<>();
        pathsByJunior.keySet().forEach(r -> rawUnion.addAll(directByRole.getOrDefault(r, Set.of())));
        Map<Long, UiNodeSpec> uiSpecs = support.loadSystemUiNodes(system.getId());
        Set<Long> effectiveUiIds = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUnion, uiSpecs);
        Set<String> derivedApis = RbacDerivationAlgorithms.deriveEffectiveApiOperationIds(
                effectiveUiIds, support.loadSystemApiMappings(system.getId()));
        List<UiGrantNodeView> treeViews = new ArrayList<>();
        for (UiResourceEntity ui : support.uiResourceRepo().findBySystemIdOrderByIdAsc(system.getId())) {
            List<List<String>> provenance = new ArrayList<>();
            if (effectiveUiIds.contains(ui.getId())) {
                for (Map.Entry<Long, List<List<Long>>> entry : pathsByJunior.entrySet()) {
                    if (directByRole.getOrDefault(entry.getKey(), Set.of()).contains(ui.getId())) {
                        for (List<Long> idPath : entry.getValue()) {
                            provenance.add(idPath.stream().map(codeById::get).toList());
                        }
                    }
                }
            }
            treeViews.add(new UiGrantNodeView(
                    ui.getId(), ui.getParentId(), ui.getType(), ui.getCode(), ui.getLabelZh(),
                    ui.getStatus(), ui.isProtectedCore(), directSelf.contains(ui.getId()),
                    effectiveUiIds.contains(ui.getId()), List.copyOf(provenance)));
        }
        return new RoleSystemGrantViewResult(
                role.getId(), role.getCode(), role.getName(), system.getCode(),
                RbacDerivationAlgorithms.computeStrongEtag(system.getCode(), role.getId(), directSelf),
                Set.copyOf(directSelf), effectiveUiIds, derivedApis, List.copyOf(treeViews));
    }

    private SystemEntity requireSystem(String code) {
        return support.systemRepo().findByCode(code)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + code));
    }
}
