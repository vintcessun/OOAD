package com.xmu.rbac3.infrastructure.persistence.adapter.fullpower;

import com.xmu.rbac3.service.shared.constraint.ConstraintOwnership;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader.ConstraintOwner;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRoleMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintUiMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleHierarchyJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.service.fullpower.domain.FullPowerConstraintRule;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRole;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleCatalogLoader;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleHierarchy;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleHierarchy.RoleNode;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import com.xmu.rbac3.service.shared.model.RoleStatus;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * FullPower 专属角色、继承图与约束规则 JPA 持久化适配器（零业务策略裁决，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class JpaFullPowerRoleConstraintAdapter
        implements FullPowerRoleCatalogLoader, FullPowerRolePersistencePort {

    private final SystemJpaRepository systemRepo;
    private final SystemConstraintSwitchJpaRepository switchRepo;
    private final RoleJpaRepository roleRepo;
    private final RoleHierarchyJpaRepository hierarchyRepo;
    private final RoleUiResourceJpaRepository roleUiRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintRoleMemberJpaRepository constraintRoleMemberRepo;
    private final ConstraintUiMemberJpaRepository constraintUiMemberRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;

    /**
     * 装配 FullPower 角色与约束持久化映射所需的表仓储、行签名组件与快照加载组件。
     *
     * <p>职责：聚焦角色和约束表的读写与不可变快照装载，不依赖用户会话或审计表仓储。
     * <p>GRASP：保护变化（Protected Variations）。向满血领域对象隐藏 JPA 实体与关系行 HMAC 细节。
     *
     * @param systemRepo               业务系统表仓储
     * @param switchRepo               系统约束开关表仓储
     * @param roleRepo                 角色主表仓储
     * @param hierarchyRepo            角色继承关系表仓储
     * @param roleUiRepo               角色直接 UI 授权表仓储
     * @param constraintRepo           约束规则主表仓储
     * @param constraintRoleMemberRepo 约束角色成员表仓储
     * @param constraintUiMemberRepo   约束 UI 成员表仓储
     * @param hmacSupport              关系行 HMAC 验签与签名组件
     * @param snapshotLoader           不可变快照加载组件
     */
    public JpaFullPowerRoleConstraintAdapter(
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader) {
        this.systemRepo = systemRepo;
        this.switchRepo = switchRepo;
        this.roleRepo = roleRepo;
        this.hierarchyRepo = hierarchyRepo;
        this.roleUiRepo = roleUiRepo;
        this.constraintRepo = constraintRepo;
        this.constraintRoleMemberRepo = constraintRoleMemberRepo;
        this.constraintUiMemberRepo = constraintUiMemberRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
    }

    /**
     * 加载尚未附加协作者的全局满血角色继承图对象 {@link FullPowerRoleHierarchy}。
     *
     * @return 全局满血角色继承图对象
     */
    @Override
    public FullPowerRoleHierarchy loadHierarchy() {
        List<RoleNode> nodes = roleRepo.findAllByOrderByIdAsc().stream()
                .map(r -> new RoleNode(
                        r.getId(), r.getCode(), r.getName(), r.getDescription(),
                        RoleStatus.fromPersistence(r.getStatus()), r.isBuiltin(), r.getClosureVersion(), r.getVersion()))
                .toList();
        return new FullPowerRoleHierarchy(nodes, snapshotLoader.loadGlobalAdjacency());
    }

    /**
     * 加悲观锁按主键加载尚未附加协作者的满血角色对象 {@link FullPowerRole}。
     *
     * @param roleId 角色主键 ID
     * @return 满血角色对象
     */
    @Override
    public FullPowerRole loadRoleForUpdate(long roleId) {
        RoleEntity r = roleRepo.findByIdForUpdate(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        return new FullPowerRole(
                r.getId(), r.getCode(), r.getName(), RoleStatus.fromPersistence(r.getStatus()), r.isBuiltin());
    }

    /**
     * 按目标系统的权限基数约束与超管保护需求先按需申请 L3 全局锁、再申请 L2 角色行锁，还原满血角色对象。
     *
     * <p>职责：严格落实 {@code L3 -> L2(role)} 死锁免疫加锁顺序与跨角色 {@code PERMISSION_ROLE_COUNT} 并发串行保护。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 目标业务系统编码
     * @return 已锁定满血角色对象
     */
    @Override
    public FullPowerRole loadRoleForSystemGrantUpdate(long roleId, String systemCode) {
        SystemEntity sys = requireSystem(systemCode);
        snapshotLoader.lockForRoleSystemGrants(sys, roleId);
        return loadRoleForUpdate(roleId);
    }

    /**
     * 按约束主键加载尚未附加协作者的满血约束规则对象 {@link FullPowerConstraintRule}。
     *
     * @param constraintId 约束规则主键 ID
     * @return 满血约束规则对象
     */
    @Override
    public FullPowerConstraintRule loadConstraint(long constraintId) {
        ConstraintRuleEntity entity = constraintRepo.findById(constraintId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.CONSTRAINT_NOT_FOUND, "约束规则不存在"));
        ConstraintOwner sys = snapshotLoader.constraintOwner(entity.getSystemId());
        return new FullPowerConstraintRule(snapshotLoader.toRuleSpec(
                sys.code(),
                entity,
                constraintRoleMemberRepo.findByIdConstraintId(constraintId),
                constraintUiMemberRepo.findByIdConstraintId(constraintId)));
    }

    /**
     * 获取 L3 全局继承图与静态约束协调悲观锁。
     */
    @Override
    public void lockGlobalGraph() {
        snapshotLoader.lockAndBumpGlobalGrantVersion();
    }

    /**
     * 保存新增继承边并递增受影响上级及祖先角色的 {@code closure_version}。
     */
    @Override
    public void insertHierarchyEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestors) {
        hierarchyRepo.saveAndFlush(new RoleHierarchyEntity(seniorId, juniorId));
        if (!affectedAncestors.isEmpty()) {
            roleRepo.bumpClosureVersions(affectedAncestors);
        }
    }

    /**
     * 删除指定继承边并递增删边前受影响上级及原祖先角色的 {@code closure_version}。
     */
    @Override
    public void deleteHierarchyEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestors) {
        hierarchyRepo.deleteById(new RoleHierarchyEntity.EdgeKey(seniorId, juniorId));
        hierarchyRepo.flush();
        if (!affectedAncestors.isEmpty()) {
            roleRepo.bumpClosureVersions(affectedAncestors);
        }
    }

    /**
     * 按业务系统编码解析系统主键 ID。
     */
    @Override
    public long resolveSystemId(String systemCode) {
        return requireSystem(systemCode).getId();
    }

    /**
     * 读取指定业务系统的 UI 资源树结构映射。
     */
    @Override
    public Map<Long, UiNodeSpec> loadSystemUiTree(long systemId) {
        return snapshotLoader.loadSystemUiNodes(systemId);
    }

    /**
     * 读取并逐行验签后返回指定角色在目标系统的当前直接 UI 资源 ID 集合。
     */
    @Override
    public Set<Long> loadRoleDirectUiIds(long systemId, long roleId) {
        return hmacSupport.loadVerifiedDirectGrantsBySystem(systemId).getOrDefault(roleId, Set.of());
    }

    /**
     * 读取全局角色继承邻接表。
     */
    @Override
    public Map<Long, Set<Long>> loadGlobalAdjacency() {
        return snapshotLoader.loadGlobalAdjacency();
    }

    /**
     * 读取当前全局启用态角色 ID 集合。
     */
    @Override
    public Set<Long> loadEnabledRoleIds() {
        return snapshotLoader.loadEnabledRoleIds();
    }

    /**
     * 加载全部启用系统的 UI 树与角色直接赋权纯数据快照列表。
     */
    @Override
    public List<SystemUiGrantSnapshot> loadEnabledSystemUiGrantSnapshots() {
        return snapshotLoader.loadEnabledSystemUiGrantSnapshots();
    }

    /**
     * 加载经三表 HMAC 验签的全局静态合规评估快照。
     */
    @Override
    public GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot() {
        return snapshotLoader.loadGlobalStaticComplianceSnapshot();
    }

    /**
     * 保存替换后的角色直接 UI 授权关系（逐行生成 HMAC-SHA256 签名），递增受影响祖先闭包版本并返回最新领域快照。
     */
    @Override
    public FullPowerRoleSystemGrantSnapshot saveRoleDirectGrantsWithHmacAndBumpAncestors(
            long systemId,
            long roleId,
            Set<Long> directUiIds,
            Set<Long> affectedAncestors) {
        roleUiRepo.deleteBySystemIdAndRoleId(systemId, roleId);
        roleUiRepo.flush();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        for (Long uiId : directUiIds) {
            roleUiRepo.save(hmacSupport.buildSignedRoleUiGrant(systemId, roleId, uiId, now));
        }
        roleUiRepo.flush();
        if (!affectedAncestors.isEmpty()) {
            roleRepo.bumpClosureVersions(affectedAncestors);
        }
        SystemEntity sys = systemRepo.findById(systemId).orElseThrow();
        return buildRoleSystemGrantSnapshot(roleId, sys.getCode());
    }

    /**
     * 组装指定角色在目标业务系统的完整赋权、有效展开与多路径溯源领域快照。
     */
    @Override
    public FullPowerRoleSystemGrantSnapshot buildRoleSystemGrantSnapshot(long roleId, String systemCode) {
        RoleEntity role = roleRepo.findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在"));
        SystemEntity system = requireSystem(systemCode);
        RoleSystemGrantViewResult view = snapshotLoader.assembleRoleSystemGrantView(role, system);
        List<FullPowerUiGrantNode> nodes = view.uiTreeNodes().stream()
                .map(n -> new FullPowerUiGrantNode(
                        n.id(), n.parentId(), n.type(), n.code(), n.labelZh(),
                        n.status(), n.protectedCore(), n.directlyGranted(), n.effectivelyGranted(), n.provenanceRolePaths()))
                .toList();
        return new FullPowerRoleSystemGrantSnapshot(
                view.roleId(),
                view.roleCode(),
                view.roleName(),
                view.systemCode(),
                view.strongEtag(),
                view.directUiResourceIds(),
                view.effectiveUiResourceIds(),
                view.derivedApiOperationIds(),
                nodes);
    }

    /**
     * 校验引用成员存在性、保存新约束规则及成员子表记录，并推进系统的 {@code system_grant_version}。
     */
    @Override
    public ConstraintRuleSpec insertNewConstraint(ConstraintRuleSpec draft) {
        ConstraintOwner system = snapshotLoader.constraintOwner(draft.systemCode());
        ConstraintOwnership.requireScope(system.id(), draft.scope());
        validateReferencedMembers(system.id(), draft);
        if (constraintRepo.findBySystemIdAndCode(system.id(), draft.code()).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "同一配置范围内约束编码已存在: " + draft.code());
        }
        ConstraintRuleEntity e = new ConstraintRuleEntity();
        e.setSystemId(system.id());
        e.setCode(draft.code());
        e.setName(draft.name());
        e.setDescription(draft.description());
        e.setDimension(draft.dimension().name());
        e.setKind(draft.kind().name());
        e.setScope(draft.scope());
        e.setMinCount(draft.minCount());
        e.setMaxCount(draft.maxCount());
        e.setStatus(RoleStatus.ENABLED.name());
        e = constraintRepo.saveAndFlush(e);

        if (draft.dimension() == ConstraintDimension.USER_ROLE) {
            if (draft.targetRoleId() != null) {
                constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(e.getId(), draft.targetRoleId(), "TARGET"));
            }
            for (Long rid : draft.memberRoleIds()) {
                constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(e.getId(), rid, "MEMBER"));
            }
            if (draft.antecedentRoleId() != null) {
                constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(e.getId(), draft.antecedentRoleId(), "ANTECEDENT"));
            }
            for (Long rid : draft.consequentRoleIds()) {
                constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(e.getId(), rid, "CONSEQUENT"));
            }
            constraintRoleMemberRepo.flush();
        } else {
            if (draft.targetUiResourceId() != null) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(e.getId(), system.id(), draft.targetUiResourceId(), "TARGET"));
            }
            for (Long uid : draft.memberUiResourceIds()) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(e.getId(), system.id(), uid, "MEMBER"));
            }
            if (draft.antecedentUiResourceId() != null) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(e.getId(), system.id(), draft.antecedentUiResourceId(), "ANTECEDENT"));
            }
            for (Long uid : draft.consequentUiResourceIds()) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(e.getId(), system.id(), uid, "CONSEQUENT"));
            }
            constraintUiMemberRepo.flush();
        }
        snapshotLoader.constraintChanged(system.id());
        return loadConstraint(e.getId()).spec();
    }

    /**
     * 将指定约束规则持久化设为启用态并递增系统授权版本。
     */
    @Override
    public ConstraintRuleSpec enableConstraintStatus(long constraintId) {
        return persistStatusLiteral(constraintId, RoleStatus.ENABLED.name());
    }

    /**
     * 将指定约束规则持久化设为停用态并递增系统授权版本。
     */
    @Override
    public ConstraintRuleSpec disableConstraintStatus(long constraintId) {
        return persistStatusLiteral(constraintId, RoleStatus.DISABLED.name());
    }

    /**
     * 物理删除已停用的约束规则及其角色/UI 成员子表记录。
     */
    @Override
    public void deleteConstraintRowAndMembers(long constraintId) {
        ConstraintRuleEntity entity = constraintRepo.findById(constraintId).orElseThrow();
        constraintRoleMemberRepo.deleteByConstraintId(constraintId);
        constraintUiMemberRepo.deleteByConstraintId(constraintId);
        constraintRepo.delete(entity);
        constraintRepo.flush();
    }

    /**
     * 核对乐观锁版本后更新系统单类约束总开关目标状态并推进系统授权版本。
     */
    @Override
    public Map<String, Boolean> toggleSystemSwitch(
            long systemId,
            String category,
            boolean targetEnabled,
            long expectedVersion) {
        ConstraintOwner system = snapshotLoader.constraintOwner(systemId);
        SystemConstraintSwitchEntity sw = switchRepo
                .findById(new SystemConstraintSwitchEntity.IdKey(system.id(), category))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "未知约束开关类别"));
        if (sw.getVersion() != expectedVersion) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束开关版本冲突");
        }
        sw.setEnabled(targetEnabled);
        switchRepo.saveAndFlush(sw);
        snapshotLoader.constraintChanged(system.id());
        return loadSwitches(system.id());
    }

    /**
     * 查询指定业务系统的约束总开关与按维度过滤后的规则列表领域快照。
     */
    @Override
    public FullPowerSystemConstraintsSnapshot querySystemConstraintsSnapshot(String systemCode, String dimensionFilter) {
        ConstraintOwner sys = snapshotLoader.constraintOwner(systemCode);
        List<ConstraintRuleSpec> rules = snapshotLoader.loadConstraintSpecs(sys).stream()
                .filter(r -> dimensionFilter == null || dimensionFilter.isBlank()
                        || r.dimension().name().equalsIgnoreCase(dimensionFilter.trim()))
                .toList();
        return new FullPowerSystemConstraintsSnapshot(
                sys.id(), sys.code(), sys.name(), loadSwitches(sys.id()), snapshotLoader.loadSwitchVersions(sys.id()), rules);
    }

    /**
     * 将持久化列 {@code status} 更新为给定状态值并递增系统授权版本。
     */
    private ConstraintRuleSpec persistStatusLiteral(long constraintId, String statusColumn) {
        ConstraintRuleEntity entity = constraintRepo.findById(constraintId).orElseThrow();
        entity.setStatus(statusColumn);
        constraintRepo.saveAndFlush(entity);
        snapshotLoader.constraintChanged(entity.getSystemId());
        return loadConstraint(constraintId).spec();
    }

    /**
     * 校验约束草稿引用的角色或同系统 UI 节点真实存在且未引用 {@code DIRECTORY} 目录节点。
     */
    private void validateReferencedMembers(long systemId, ConstraintRuleSpec draft) {
        if (draft.dimension() == ConstraintDimension.USER_ROLE) {
            if (draft.targetRoleId() != null && !roleRepo.existsById(draft.targetRoleId())) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在");
            }
            for (Long rid : draft.memberRoleIds()) {
                if (!roleRepo.existsById(rid)) {
                    throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "成员角色不存在");
                }
            }
            if (draft.antecedentRoleId() != null && !roleRepo.existsById(draft.antecedentRoleId())) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "前提角色不存在");
            }
            for (Long rid : draft.consequentRoleIds()) {
                if (!roleRepo.existsById(rid)) {
                    throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "共现角色不存在");
                }
            }
        } else {
            Map<Long, UiNodeSpec> uiNodes = snapshotLoader.loadSystemUiNodes(systemId);
            List<Long> all = new ArrayList<>();
            if (draft.targetUiResourceId() != null) {
                all.add(draft.targetUiResourceId());
            }
            all.addAll(draft.memberUiResourceIds());
            if (draft.antecedentUiResourceId() != null) {
                all.add(draft.antecedentUiResourceId());
            }
            all.addAll(draft.consequentUiResourceIds());
            for (Long uid : all) {
                UiNodeSpec n = uiNodes.get(uid);
                if (n == null || "DIRECTORY".equals(n.type())) {
                    throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "仅可引用同系统 MENU/BUTTON 节点");
                }
            }
        }
    }

    /**
     * 读取指定业务系统的全部 6 类约束总开关映射。
     */
    private Map<String, Boolean> loadSwitches(long systemId) {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (SystemConstraintSwitchEntity sw : switchRepo.findByIdSystemId(systemId)) {
            map.put(sw.getId().getCategory(), sw.isEnabled());
        }
        return Map.copyOf(map);
    }

    /**
     * 按业务系统编码查询系统实体，不存在时抛出 {@code SYSTEM_NOT_FOUND}。
     */
    private SystemEntity requireSystem(String code) {
        return systemRepo.findByCode(code)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + code));
    }
}
