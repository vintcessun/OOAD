package com.xmu.rbac3.infrastructure.persistence.adapter.ddd;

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
import com.xmu.rbac3.service.ddd.domain.ConstraintRuleAggregate;
import com.xmu.rbac3.service.ddd.domain.DddConstraintRuleRepository;
import com.xmu.rbac3.service.ddd.domain.DddRoleHierarchyRepository;
import com.xmu.rbac3.service.ddd.domain.RoleHierarchyGraph;
import com.xmu.rbac3.service.ddd.domain.RoleSystemGrantAggregate;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase.SystemConstraintsViewResult;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;

/**
 * DDD 专属角色继承、系统赋权与约束规则持久化仓储适配器。
 *
 * <p>设计整改说明（消除审查项 #1）：彻底移除原适配器中越界执行授权委派上界判断（抛 {@code PRIVILEGE_CEILING_EXCEEDED} 且返回假空集）
 * 和静态约束裁决的方法；本适配器严格只做 JPA 实体与 DDD 聚合/不可变快照的持久化映射及关系行 HMAC 签名。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
public class JpaDddRoleAndConstraintAdapter implements DddRoleHierarchyRepository, DddConstraintRuleRepository {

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
     * 装配角色、继承、赋权、约束表 JPA 仓储及行签名与快照加载组件。
     *
     * <p>职责：聚焦角色与约束持久化映射所需的明确仓储集合，不触碰用户会话或审计表仓储。
     * <p>GRASP：多态（Polymorphism）与保护变化（Protected Variations）。作为 DDD 领域仓储接口的 JPA 基础设施实现，向领域层隐藏 ORM 细节。
     *
     * @param systemRepo               业务系统表仓储
     * @param switchRepo               系统约束开关表仓储
     * @param roleRepo                 全局角色表仓储
     * @param hierarchyRepo            角色继承关系表仓储
     * @param roleUiRepo               角色直接 UI 授权表仓储
     * @param constraintRepo           约束规则主表仓储
     * @param constraintRoleMemberRepo 约束角色成员表仓储
     * @param constraintUiMemberRepo   约束 UI 成员表仓储
     * @param hmacSupport              关系行 HMAC 验签与签名组件
     * @param snapshotLoader           不可变权限快照加载组件
     */
    public JpaDddRoleAndConstraintAdapter(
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
     * 获取 L3 全局角色继承图与静态约束协调悲观锁。
     *
     * <p>职责：委托快照加载器锁定并递增 {@code sys_grant_version(id=1)}。
     */
    @Override
    public void acquireGlobalGraphLock() {
        snapshotLoader.lockAndBumpGlobalGrantVersion();
    }

    /**
     * 从角色表与继承关系表还原全局角色继承图聚合根 {@link RoleHierarchyGraph}。
     *
     * <p>职责：映射全部角色节点与有向邻接表并构造纯净领域聚合。
     *
     * @return 全局角色继承图聚合根
     */
    @Override
    public RoleHierarchyGraph loadGlobalGraph() {
        List<RoleNodeItem> nodes = roleRepo.findAllByOrderByIdAsc().stream()
                .map(r -> new RoleNodeItem(
                        r.getId(), r.getCode(), r.getName(), r.getDescription(),
                        r.getStatus(), r.isBuiltin(), r.getClosureVersion(), r.getVersion()))
                .toList();
        return new RoleHierarchyGraph(nodes, snapshotLoader.loadGlobalAdjacency());
    }

    /**
     * 读取当前全局角色继承邻接表。
     *
     * @return 全局角色继承邻接表
     */
    @Override
    public Map<Long, Set<Long>> loadGlobalAdjacency() {
        return snapshotLoader.loadGlobalAdjacency();
    }

    /**
     * 加载全部启用业务系统的 UI 树与经 HMAC 验签的角色直接赋权快照列表（仅返回纯数据快照，不做上界抛错裁决）。
     *
     * <p>职责：向 DDD 应用层的 {@code OperatorPrivilegeCeilingPolicy} 提供可信输入快照。
     *
     * @return 启用业务系统的 UI 赋权快照列表
     */
    @Override
    public List<SystemUiGrantSnapshot> loadEnabledSystemUiGrantSnapshots() {
        return snapshotLoader.loadEnabledSystemUiGrantSnapshots();
    }

    /**
     * 加载经三表 HMAC 验签的全局静态合规评估快照（仅返回纯数据快照，不做静态违规抛错裁决）。
     *
     * <p>职责：向 DDD 应用层的 {@code StaticConstraintCompliancePolicy} 提供可信评估快照。
     *
     * @return 全局静态约束评估快照
     */
    @Override
    public GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot() {
        return snapshotLoader.loadGlobalStaticComplianceSnapshot();
    }

    /**
     * 持久化新增的有向继承边，并递增受影响上级及祖先角色的 {@code closure_version}。
     *
     * @param seniorId            上级角色主键 ID
     * @param juniorId            下级角色主键 ID
     * @param affectedAncestorIds 需递增闭包版本的自身及祖先角色 ID 集合
     */
    @Override
    public void persistAddedEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestorIds) {
        hierarchyRepo.saveAndFlush(new RoleHierarchyEntity(seniorId, juniorId));
        if (!affectedAncestorIds.isEmpty()) {
            roleRepo.bumpClosureVersions(affectedAncestorIds);
        }
    }

    /**
     * 物理删除指定的有向继承边，并递增删边前受影响上级及祖先角色的 {@code closure_version}。
     *
     * @param seniorId            上级角色主键 ID
     * @param juniorId            下级角色主键 ID
     * @param affectedAncestorIds 需递增闭包版本的自身及原祖先角色 ID 集合
     */
    @Override
    public void persistRemovedEdgeAndBumpAncestors(long seniorId, long juniorId, Set<Long> affectedAncestorIds) {
        hierarchyRepo.deleteById(new RoleHierarchyEntity.EdgeKey(seniorId, juniorId));
        hierarchyRepo.flush();
        if (!affectedAncestorIds.isEmpty()) {
            roleRepo.bumpClosureVersions(affectedAncestorIds);
        }
    }

    /**
     * 加悲观锁加载指定角色在目标系统的直接 UI 授权聚合根 {@link RoleSystemGrantAggregate}。
     *
     * <p>职责：校验系统与角色存在、对当前直接授权逐行验签后构建聚合根。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 目标业务系统编码
     * @return 角色系统直接 UI 授权聚合根
     */
    @Override
    public RoleSystemGrantAggregate loadRoleSystemGrantForUpdate(long roleId, String systemCode) {
        SystemEntity system = requireSystem(systemCode);
        RoleEntity role = roleRepo.findByIdForUpdate(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在"));
        Map<Long, Set<Long>> direct = hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId());
        return new RoleSystemGrantAggregate(
                role.getId(),
                role.getCode(),
                role.isBuiltin(),
                system.getId(),
                system.getCode(),
                snapshotLoader.loadSystemUiNodes(system.getId()),
                direct.getOrDefault(role.getId(), Set.of()));
    }

    /**
     * 加载角色在目标业务系统的完整赋权、有效推导与多路径溯源只读视图。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 目标业务系统编码
     * @return 角色系统赋权与溯源视图
     */
    @Override
    public RoleSystemGrantViewResult loadRoleSystemGrantView(long roleId, String systemCode) {
        RoleEntity role = roleRepo.findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在"));
        SystemEntity system = requireSystem(systemCode);
        return snapshotLoader.assembleRoleSystemGrantView(role, system);
    }

    /**
     * 持久化替换后的角色直接 UI 授权集合（逐行写入关系 HMAC-SHA256 签名），递增受影响祖先闭包版本并返回最新视图。
     *
     * @param aggregate           已完成领域不变量校验的授权聚合根
     * @param affectedAncestorIds 需递增闭包版本的自身及祖先角色 ID 集合
     * @return 最新角色系统赋权视图
     */
    @Override
    public RoleSystemGrantViewResult saveReplacedRoleSystemGrants(
            RoleSystemGrantAggregate aggregate,
            Set<Long> affectedAncestorIds) {
        roleUiRepo.deleteBySystemIdAndRoleId(aggregate.systemId(), aggregate.roleId());
        roleUiRepo.flush();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        for (Long uiId : aggregate.directUiIds()) {
            roleUiRepo.save(hmacSupport.buildSignedRoleUiGrant(aggregate.systemId(), aggregate.roleId(), uiId, now));
        }
        roleUiRepo.flush();
        if (!affectedAncestorIds.isEmpty()) {
            roleRepo.bumpClosureVersions(affectedAncestorIds);
        }
        RoleEntity role = roleRepo.findById(aggregate.roleId()).orElseThrow();
        SystemEntity system = systemRepo.findById(aggregate.systemId()).orElseThrow();
        return snapshotLoader.assembleRoleSystemGrantView(role, system);
    }

    /**
     * 按主键加载单条约束规则聚合根 {@link ConstraintRuleAggregate}。
     *
     * @param constraintId 约束规则主键 ID
     * @return 约束规则聚合根
     */
    @Override
    public ConstraintRuleAggregate loadConstraintAggregate(long constraintId) {
        ConstraintRuleEntity entity = constraintRepo.findById(constraintId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.CONSTRAINT_NOT_FOUND, "约束规则不存在"));
        SystemEntity system = systemRepo.findById(entity.getSystemId()).orElseThrow();
        return new ConstraintRuleAggregate(snapshotLoader.toRuleSpec(
                system.getCode(),
                entity,
                constraintRoleMemberRepo.findByIdConstraintId(constraintId),
                constraintUiMemberRepo.findByIdConstraintId(constraintId)));
    }

    /**
     * 校验成员存在性、保存新约束规则及其成员子表记录，并推进目标系统的 {@code system_grant_version}。
     *
     * @param draft 约束规则草稿
     * @return 已落库的约束规则规约
     */
    @Override
    public ConstraintRuleSpec persistNewConstraint(ConstraintRuleSpec draft) {
        SystemEntity system = requireSystem(draft.systemCode());
        validateMembersExist(system.getId(), draft);
        if (constraintRepo.findBySystemIdAndCode(system.getId(), draft.code()).isPresent()) {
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
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(e.getId(), system.getId(), draft.targetUiResourceId(), "TARGET"));
            }
            for (Long uid : draft.memberUiResourceIds()) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(e.getId(), system.getId(), uid, "MEMBER"));
            }
            if (draft.antecedentUiResourceId() != null) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(e.getId(), system.getId(), draft.antecedentUiResourceId(), "ANTECEDENT"));
            }
            for (Long uid : draft.consequentUiResourceIds()) {
                constraintUiMemberRepo.save(new ConstraintUiMemberEntity(e.getId(), system.getId(), uid, "CONSEQUENT"));
            }
            constraintUiMemberRepo.flush();
        }
        systemRepo.incrementSystemGrantVersion(system.getId());
        return loadConstraintAggregate(e.getId()).spec();
    }

    /**
     * 将指定约束规则持久化设为 {@code ENABLED} 启用态并递增系统授权版本号。
     *
     * @param constraintId 约束规则主键 ID
     * @return 更新后的约束规则规约
     */
    @Override
    public ConstraintRuleSpec enableConstraintRule(long constraintId) {
        return persistConstraintStatusValue(constraintId, "ENABLED");
    }

    /**
     * 将指定约束规则持久化设为 {@code DISABLED} 停用态并递增系统授权版本号。
     *
     * @param constraintId 约束规则主键 ID
     * @return 更新后的约束规则规约
     */
    @Override
    public ConstraintRuleSpec disableConstraintRule(long constraintId) {
        return persistConstraintStatusValue(constraintId, "DISABLED");
    }

    /**
     * 物理删除已停用的约束规则及其角色/UI 成员子表记录。
     *
     * @param constraintId 约束规则主键 ID
     */
    @Override
    public void removeDisabledConstraint(long constraintId) {
        ConstraintRuleEntity entity = constraintRepo.findById(constraintId).orElseThrow();
        constraintRoleMemberRepo.deleteByConstraintId(constraintId);
        constraintUiMemberRepo.deleteByConstraintId(constraintId);
        constraintRepo.delete(entity);
        constraintRepo.flush();
    }

    /**
     * 核对乐观锁版本后更新业务系统的单类约束总开关状态并递增系统授权版本号。
     *
     * @param systemId        业务系统主键 ID
     * @param category        约束开关类别名
     * @param targetEnabled   请求设置的目标布尔状态值
     * @param expectedVersion 预期乐观锁版本号
     * @return 该系统全部 6 类约束开关的最新状态映射
     */
    @Override
    public Map<String, Boolean> updateSystemSwitch(
            long systemId,
            String category,
            boolean targetEnabled,
            long expectedVersion) {
        SystemEntity system = systemRepo.findById(systemId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在"));
        SystemConstraintSwitchEntity sw = switchRepo
                .findById(new SystemConstraintSwitchEntity.IdKey(system.getId(), category))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "未知约束开关类别"));
        if (sw.getVersion() != expectedVersion) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "约束开关版本冲突");
        }
        sw.setEnabled(targetEnabled);
        switchRepo.saveAndFlush(sw);
        systemRepo.incrementSystemGrantVersion(system.getId());
        return loadSwitches(system.getId());
    }

    /**
     * 加载目标业务系统的约束类别总开关与按维度过滤后的规则列表只读视图。
     *
     * @param systemCode      业务系统编码
     * @param dimensionFilter 可选的维度过滤参数
     * @return 系统约束总览视图
     */
    @Override
    public SystemConstraintsViewResult loadSystemConstraintsView(String systemCode, String dimensionFilter) {
        SystemEntity system = requireSystem(systemCode);
        List<ConstraintRuleSpec> rules = snapshotLoader.loadSystemConstraintSpecs(system).stream()
                .filter(r -> dimensionFilter == null || dimensionFilter.isBlank()
                        || r.dimension().name().equalsIgnoreCase(dimensionFilter.trim()))
                .toList();
        return new SystemConstraintsViewResult(
                system.getId(), system.getCode(), system.getName(), loadSwitches(system.getId()), rules);
    }

    /**
     * 将持久化列 {@code status} 更新为给定的状态字面值并递增系统授权版本。
     *
     * @param constraintId 约束规则主键 ID
     * @param statusColumn 持久化状态列值（{@code ENABLED} / {@code DISABLED}）
     * @return 重新加载的最新约束规则规约
     */
    private ConstraintRuleSpec persistConstraintStatusValue(long constraintId, String statusColumn) {
        ConstraintRuleEntity entity = constraintRepo.findById(constraintId).orElseThrow();
        entity.setStatus(statusColumn);
        constraintRepo.saveAndFlush(entity);
        systemRepo.incrementSystemGrantVersion(entity.getSystemId());
        return loadConstraintAggregate(constraintId).spec();
    }

    /**
     * 校验约束草稿关联的角色或同系统 UI 成员在数据库中存在且未引用 {@code DIRECTORY} 目录节点。
     *
     * @param systemId 业务系统主键 ID
     * @param draft    约束规则草稿
     */
    private void validateMembersExist(long systemId, ConstraintRuleSpec draft) {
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
                    throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标共现角色不存在");
                }
            }
        } else {
            Map<Long, UiNodeSpec> uiNodes = snapshotLoader.loadSystemUiNodes(systemId);
            for (Long uid : gatherUiIds(draft)) {
                UiNodeSpec n = uiNodes.get(uid);
                if (n == null || "DIRECTORY".equals(n.type())) {
                    throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "仅可引用同系统 MENU/BUTTON 节点");
                }
            }
        }
    }

    /**
     * 收集约束草稿中引用的全部 UI 资源 ID 列表。
     *
     * @param draft 约束规则草稿
     * @return 引用的全部 UI 资源 ID 列表
     */
    private static List<Long> gatherUiIds(ConstraintRuleSpec draft) {
        List<Long> all = new ArrayList<>();
        if (draft.targetUiResourceId() != null) {
            all.add(draft.targetUiResourceId());
        }
        all.addAll(draft.memberUiResourceIds());
        if (draft.antecedentUiResourceId() != null) {
            all.add(draft.antecedentUiResourceId());
        }
        all.addAll(draft.consequentUiResourceIds());
        return all;
    }

    /**
     * 读取指定业务系统全部 6 类约束总开关的启停状态映射。
     *
     * @param systemId 业务系统主键 ID
     * @return 不可变开关状态映射
     */
    private Map<String, Boolean> loadSwitches(long systemId) {
        Map<String, Boolean> map = new LinkedHashMap<>();
        for (SystemConstraintSwitchEntity sw : switchRepo.findByIdSystemId(systemId)) {
            map.put(sw.getId().getCategory(), sw.isEnabled());
        }
        return Map.copyOf(map);
    }

    /**
     * 按业务系统编码查询系统实体，不存在时抛出 {@code 404 SYSTEM_NOT_FOUND}。
     *
     * @param code 业务系统编码
     * @return 已持久化的系统实体
     */
    private SystemEntity requireSystem(String code) {
        return systemRepo.findByCode(code)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + code));
    }
}
