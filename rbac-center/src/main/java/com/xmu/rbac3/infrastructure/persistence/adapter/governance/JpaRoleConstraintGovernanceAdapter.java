package com.xmu.rbac3.infrastructure.persistence.adapter.governance;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader.ConstraintOwner;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRoleMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintUiMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleHierarchyJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiApiMappingJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentAllowedRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserRoleJpaRepository;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ProvenanceSystemSnapshot;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.RoleSummaryRecord;
import com.xmu.rbac3.service.governance.port.RoleConstraintGovernancePersistencePort;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 全局跨系统角色生命周期、多路径溯源与 RBAC2 约束规则编辑 JPA 持久化适配器
 * （单一职责实现 {@link RoleConstraintGovernancePersistencePort}，零业务策略与零约束引擎耦合）。
 */
public class JpaRoleConstraintGovernanceAdapter implements RoleConstraintGovernancePersistencePort {

    private final RoleJpaRepository roleRepo;
    private final RoleHierarchyJpaRepository hierarchyRepo;
    private final RoleUiResourceJpaRepository roleUiRepo;
    private final UserRoleJpaRepository userRoleRepo;
    private final DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final SystemJpaRepository systemRepo;
    private final UiResourceJpaRepository uiResourceRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final UiApiMappingJpaRepository uiApiMappingRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintRoleMemberJpaRepository constraintRoleMemberRepo;
    private final ConstraintUiMemberJpaRepository constraintUiMemberRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;

    /**
     * 装配角色、关联引用检查、系统资源与约束规则表仓储及快照加载器。
     *
     * <p>职责：聚焦全局角色与约束编辑的关系库读写与六表零引用核验，向 {@code service.governance} 隐藏 JPA 实体。
     * <p>GRASP：保护变化（Protected Variations）与高内聚（High Cohesion）。
     */
    public JpaRoleConstraintGovernanceAdapter(
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            UserRoleJpaRepository userRoleRepo,
            DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            SystemJpaRepository systemRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader) {
        this.roleRepo = roleRepo;
        this.hierarchyRepo = hierarchyRepo;
        this.roleUiRepo = roleUiRepo;
        this.userRoleRepo = userRoleRepo;
        this.departmentAllowedRoleRepo = departmentAllowedRoleRepo;
        this.sessionActiveRoleRepo = sessionActiveRoleRepo;
        this.systemRepo = systemRepo;
        this.uiResourceRepo = uiResourceRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.uiApiMappingRepo = uiApiMappingRepo;
        this.constraintRepo = constraintRepo;
        this.constraintRoleMemberRepo = constraintRoleMemberRepo;
        this.constraintUiMemberRepo = constraintUiMemberRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
    }

    /** 获取 L3 全局协调悲观锁并推进协调序号。 */
    @Override
    public long acquireGlobalCoordinationLock() {
        return snapshotLoader.lockAndBumpGlobalGrantVersion();
    }

    /** 按主键查询完整角色记录。 */
    @Override
    public Optional<RoleDetailRecord> findRoleById(long roleId) {
        return roleRepo.findById(roleId).map(JpaRoleConstraintGovernanceAdapter::toRoleDetail);
    }

    /** 按唯一角色编码查询完整角色记录。 */
    @Override
    public Optional<RoleDetailRecord> findRoleByCode(String code) {
        return roleRepo.findByCode(code).map(JpaRoleConstraintGovernanceAdapter::toRoleDetail);
    }

    /** 查询全部全局角色摘要映射（按主键升序）。 */
    @Override
    public Map<Long, RoleSummaryRecord> loadAllRolesMap() {
        Map<Long, RoleSummaryRecord> map = new LinkedHashMap<>();
        for (RoleEntity r : roleRepo.findAllByOrderByIdAsc()) {
            map.put(r.getId(), new RoleSummaryRecord(r.getId(), r.getCode(), r.getName(), r.getStatus(), r.isBuiltin()));
        }
        return Map.copyOf(map);
    }

    /**
     * 仅按主键投影查询候选角色 ID 集合中在数据库真实存在的角色主键集合。
     *
     * <p>职责：为约束成员角色存在性核验提供单列窄查询，不加载角色名称、描述、状态等无关列。
     * <p>GRASP：信息专家（Information Expert）与低耦合（Low Coupling）。
     */
    @Override
    public Set<Long> findExistingRoleIds(Collection<Long> candidateRoleIds) {
        if (candidateRoleIds == null || candidateRoleIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(roleRepo.findExistingIds(candidateRoleIds));
    }

    /** 读取全局启用态角色 ID 集合。 */
    @Override
    public Set<Long> loadEnabledRoleIds() {
        return snapshotLoader.loadEnabledRoleIds();
    }

    /** 读取全局角色继承有向邻接表。 */
    @Override
    public Map<Long, Set<Long>> loadGlobalAdjacency() {
        return snapshotLoader.loadGlobalAdjacency();
    }

    /** 加载全部启用业务系统的 UI 树与角色直接授权快照。 */
    @Override
    public List<SystemUiGrantSnapshot> loadEnabledSystemUiGrantSnapshots() {
        return snapshotLoader.loadEnabledSystemUiGrantSnapshots();
    }

    /** 加载经三表 HMAC 验签的全局静态合规评估快照。 */
    @Override
    public GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot() {
        return snapshotLoader.loadGlobalStaticComplianceSnapshot();
    }

    /** 加载指定系统用于多路径权限溯源的完整资源与直接授权快照。 */
    @Override
    public Optional<ProvenanceSystemSnapshot> loadProvenanceSystemSnapshot(String systemCode) {
        return systemRepo.findByCode(systemCode).map(sys ->
                JpaDepartmentUserGovernanceAdapter.assembleProvenanceSystemSnapshot(
                        sys, snapshotLoader, hmacSupport, uiResourceRepo, apiOperationRepo, uiApiMappingRepo));
    }

    /** 插入新建的全局启用角色。 */
    @Override
    public RoleNodeItem insertNewRole(String code, String name, String descriptionOrNull) {
        RoleEntity role = new RoleEntity();
        role.setCode(code);
        role.setName(name);
        role.setDescription(descriptionOrNull);
        role.setStatus("ENABLED");
        role.setBuiltin(false);
        role.setClosureVersion(1L);
        role = roleRepo.saveAndFlush(role);
        return toRoleNodeItem(role);
    }

    /** 更新全局角色的名称与职责描述。 */
    @Override
    public RoleNodeItem updateRoleNameAndDescription(long roleId, String name, String descriptionOrNull) {
        RoleEntity role = roleRepo.findById(roleId).orElseThrow();
        role.setName(name);
        role.setDescription(descriptionOrNull);
        role = roleRepo.saveAndFlush(role);
        return toRoleNodeItem(role);
    }

    /** 将角色状态设为 {@code ENABLED}。 */
    @Override
    public void markRoleEnabled(long roleId) {
        updateRoleStatus(roleId, "ENABLED");
    }

    /** 将角色状态设为 {@code DISABLED}。 */
    @Override
    public void markRoleDisabled(long roleId) {
        updateRoleStatus(roleId, "DISABLED");
    }

    /** 批量递增受影响角色的 {@code closure_version} 并返回目标角色最新节点视图。 */
    @Override
    public RoleNodeItem bumpClosureVersionsAndReload(Collection<Long> affectedRoleIds, long targetRoleId) {
        if (affectedRoleIds != null && !affectedRoleIds.isEmpty()) {
            roleRepo.bumpClosureVersions(affectedRoleIds);
        }
        return toRoleNodeItem(roleRepo.findById(targetRoleId).orElseThrow());
    }

    /** 判断指定角色在全库六处关联表中是否存在任何引用。 */
    @Override
    public boolean isRoleReferencedAnywhere(long roleId) {
        return hierarchyRepo.existsByIdSeniorRoleIdOrIdJuniorRoleId(roleId, roleId)
                || userRoleRepo.existsByRoleId(roleId)
                || roleUiRepo.existsByIdRoleId(roleId)
                || departmentAllowedRoleRepo.existsByRoleId(roleId)
                || constraintRoleMemberRepo.existsByIdRoleId(roleId)
                || sessionActiveRoleRepo.existsByIdRoleId(roleId);
    }

    /** 物理删除已停用且零引用的全局角色。 */
    @Override
    public void deleteRoleById(long roleId) {
        RoleEntity role = roleRepo.findById(roleId).orElseThrow();
        roleRepo.delete(role);
        roleRepo.flush();
    }

    /** 按主键查询约束规则头部及所属系统编码。 */
    @Override
    public Optional<ConstraintHeaderRecord> findConstraintHeaderById(long constraintId) {
        return constraintRepo.findById(constraintId).map(e -> {
            ConstraintOwner sys = snapshotLoader.constraintOwner(e.getSystemId());
            return new ConstraintHeaderRecord(
                    e.getId(), sys.id(), sys.code(), e.getCode(), e.getStatus(), e.getVersion());
        });
    }

    /** 读取指定业务系统的 UI 节点规约映射。 */
    @Override
    public Map<Long, UiNodeSpec> loadSystemUiNodes(long systemId) {
        return snapshotLoader.loadSystemUiNodes(systemId);
    }

    /** 更新约束规则主表与成员子表记录并递增所属系统授权版本号。 */
    @Override
    public void saveUpdatedConstraintAndMembers(long constraintId, long systemId, ConstraintRuleSpec draft) {
        ConstraintRuleEntity entity = constraintRepo.findById(constraintId).orElseThrow();
        entity.setName(draft.name());
        entity.setDescription(draft.description());
        entity.setDimension(draft.dimension().name());
        entity.setKind(draft.kind().name());
        entity.setScope(draft.scope());
        entity.setMinCount(draft.minCount());
        entity.setMaxCount(draft.maxCount());
        constraintRepo.saveAndFlush(entity);
        if (entity.getVersion() == draft.version()
                && constraintRepo.bumpMemberVersion(constraintId, draft.version()) != 1) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束成员已变更，请刷新重试");
        }

        constraintRoleMemberRepo.deleteByConstraintId(constraintId);
        constraintUiMemberRepo.deleteByConstraintId(constraintId);

        if (draft.targetRoleId() != null) {
            constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, draft.targetRoleId(), "TARGET"));
        }
        if (draft.antecedentRoleId() != null) {
            constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, draft.antecedentRoleId(), "ANTECEDENT"));
        }
        for (Long rid : draft.memberRoleIds()) {
            constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, rid, "MEMBER"));
        }
        for (Long rid : draft.consequentRoleIds()) {
            constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, rid, "CONSEQUENT"));
        }
        if (draft.targetUiResourceId() != null) {
            constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, draft.targetUiResourceId(), "TARGET"));
        }
        if (draft.antecedentUiResourceId() != null) {
            constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, draft.antecedentUiResourceId(), "ANTECEDENT"));
        }
        for (Long uid : draft.memberUiResourceIds()) {
            constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, uid, "MEMBER"));
        }
        for (Long uid : draft.consequentUiResourceIds()) {
            constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, uid, "CONSEQUENT"));
        }
        constraintRoleMemberRepo.flush();
        constraintUiMemberRepo.flush();
        snapshotLoader.constraintChanged(systemId);
    }

    /** 重新读取并返回更新后的完整约束规则规约。 */
    @Override
    public ConstraintRuleSpec reloadConstraintSpec(long constraintId, String systemCode) {
        ConstraintRuleEntity saved = constraintRepo.findById(constraintId).orElseThrow();
        return snapshotLoader.toRuleSpec(
                systemCode,
                saved,
                constraintRoleMemberRepo.findByIdConstraintId(constraintId),
                constraintUiMemberRepo.findByIdConstraintId(constraintId));
    }

    /** 更新角色状态字面值。 */
    private void updateRoleStatus(long roleId, String statusLiteral) {
        RoleEntity role = roleRepo.findById(roleId).orElseThrow();
        role.setStatus(statusLiteral);
        roleRepo.saveAndFlush(role);
    }

    /** 角色实体转详情快照。 */
    private static RoleDetailRecord toRoleDetail(RoleEntity r) {
        return new RoleDetailRecord(
                r.getId(), r.getCode(), r.getName(), r.getDescription(),
                r.getStatus(), r.isBuiltin(), r.getClosureVersion(), r.getVersion());
    }

    /** 角色实体转公共节点项。 */
    private static RoleNodeItem toRoleNodeItem(RoleEntity r) {
        return new RoleNodeItem(
                r.getId(), r.getCode(), r.getName(), r.getDescription(),
                r.getStatus(), r.isBuiltin(), r.getClosureVersion(), r.getVersion());
    }
}
