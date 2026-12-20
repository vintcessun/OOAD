package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.xmu.rbac3.service.shared.constraint.ConstraintOwnership;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.GrantVersionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiApiMappingEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRoleMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintUiMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleHierarchyJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiApiMappingJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.GrantVersionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ActivatableRoleItem;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.DynamicConstraintHint;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.UiGrantNodeView;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.OperableSuperAdminSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.RootAdminCandidateSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SessionAuthzInputSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SimulationApiRouteSpec;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SimulationRoleMeta;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemStaticConstraintSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.UserDirectRoleSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.ApiMappingSpec;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.shared.role.RoleGrantVersionTagCalculator;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 权限中心纯粹的关系型数据快照加载器与 L3 事务协调锁组件。
 *
 * <p>设计整改说明（彻底落实审查项 P1 #6）：
 * <ul>
 *   <li>彻底剥离 {@code ConstraintEvaluatorRegistry} / {@code ConstraintRuleEngine} 与 Redis 会话快照缓存依赖；</li>
 *   <li>本组件只负责从关系数据库验签读取不可变数据快照（{@link GlobalStaticComplianceSnapshot}、{@link OperableSuperAdminSnapshot}、
 *       {@link SystemUiGrantSnapshot}、{@link SessionAuthzInputSnapshot}）及更新祖先闭包版本号；</li>
 *   <li>动态会话约束评估、冲突标记与缓存回填全部上移至安全/策略协调组件，持久化加载层零业务规则裁决。</li>
 * </ul>
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RbacSnapshotPersistenceLoader {

    /**
     * 用于计算作用域缓存键的轻量级会话头部元数据（在缓存命中路径无需加载全量角色授权和约束成员表）。
     */
    public record SessionCacheKeyHeader(
            long userId,
            long tokenVersion,
            long sessionId,
            long sessionVersion,
            long systemId,
            String systemCode,
            long systemGrantVersion,
            List<Long> recordedActiveDirectRoleIds,
            Map<Long, Long> activeRoleClosureVersions
    ) {
    }

    private final EntityManager entityManager;
    private final SystemJpaRepository systemRepo;
    private final SystemConstraintSwitchJpaRepository switchRepo;
    private final DepartmentJpaRepository departmentRepo;
    private final UserJpaRepository userRepo;
    private final RoleJpaRepository roleRepo;
    private final RoleHierarchyJpaRepository hierarchyRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintRoleMemberJpaRepository constraintRoleMemberRepo;
    private final ConstraintUiMemberJpaRepository constraintUiMemberRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final UiResourceJpaRepository uiResourceRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final UiApiMappingJpaRepository uiApiMappingRepo;
    private final GrantVersionJpaRepository grantVersionRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;

    /**
     * 装配权限快照查询所需的 JPA 仓储与行级 HMAC 验签解密组件（零约束评估引擎、零缓存适配器依赖）。
     *
     * <p>职责：集中封装多表关联读取与行级验签组装，向三套范式的适配器和策略层提供干净的不可变数据快照。
     * <p>GRASP：纯虚构（Pure Fabrication）与高内聚（High Cohesion）。专注于关系库可信数据抓取，不掺杂业务约束裁决或 Redis 缓存管理。
     *
     * @param systemRepo               业务系统仓储
     * @param switchRepo               系统约束类别开关仓储
     * @param departmentRepo           组织部门仓储
     * @param userRepo                 用户仓储
     * @param roleRepo                 全局角色仓储
     * @param hierarchyRepo            角色继承边仓储
     * @param constraintRepo           约束规则主表仓储
     * @param constraintRoleMemberRepo 角色约束成员仓储
     * @param constraintUiMemberRepo   权限约束成员仓储
     * @param sessionRepo              用户会话仓储
     * @param sessionActiveRoleRepo    会话当前激活角色仓储
     * @param uiResourceRepo           系统 UI 权限树仓储
     * @param apiOperationRepo         后端受控 API 登记仓储
     * @param uiApiMappingRepo         UI-API 映射关系仓储
     * @param entityManager            隔离锁前预判读取的实体
     * @param grantVersionRepo         全局协调锁单行表仓储
     * @param hmacSupport              三表 HMAC 验签与解密辅助组件
     */
    public RbacSnapshotPersistenceLoader(
            EntityManager entityManager,
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            DepartmentJpaRepository departmentRepo,
            UserJpaRepository userRepo,
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            GrantVersionJpaRepository grantVersionRepo,
            HmacIntegrityPersistenceSupport hmacSupport) {
        this.entityManager = entityManager;
        this.systemRepo = systemRepo;
        this.switchRepo = switchRepo;
        this.departmentRepo = departmentRepo;
        this.userRepo = userRepo;
        this.roleRepo = roleRepo;
        this.hierarchyRepo = hierarchyRepo;
        this.constraintRepo = constraintRepo;
        this.constraintRoleMemberRepo = constraintRoleMemberRepo;
        this.constraintUiMemberRepo = constraintUiMemberRepo;
        this.sessionRepo = sessionRepo;
        this.sessionActiveRoleRepo = sessionActiveRoleRepo;
        this.uiResourceRepo = uiResourceRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.uiApiMappingRepo = uiApiMappingRepo;
        this.grantVersionRepo = grantVersionRepo;
        this.hmacSupport = hmacSupport;
    }

    /** 独立约束配置空间，避免给全局规则创建可登录的虚拟业务系统。 */
    public record ConstraintOwner(long id, String code, String name) {
        private static final ConstraintOwner GLOBAL = new ConstraintOwner(
                ConstraintOwnership.GLOBAL_ID, ConstraintOwnership.GLOBAL, "全局角色约束");

        private static ConstraintOwner from(SystemEntity system) {
            return new ConstraintOwner(system.getId(), system.getCode(), system.getName());
        }
    }

    public ConstraintOwner constraintOwner(String code) {
        if (ConstraintOwnership.GLOBAL.equals(code)) return ConstraintOwner.GLOBAL;
        return systemRepo.findByCode(code).map(ConstraintOwner::from).orElseThrow(
                () -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + code));
    }

    public ConstraintOwner constraintOwner(long id) {
        if (id == ConstraintOwnership.GLOBAL_ID) return ConstraintOwner.GLOBAL;
        return systemRepo.findById(id).map(ConstraintOwner::from).orElseThrow(
                () -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在"));
    }

    /** 未完成 V3 的存量库不能将缺失的全局开关误判为管理员主动关闭。 */
    private List<SystemConstraintSwitchEntity> loadSwitchRows(long ownerId) {
        List<SystemConstraintSwitchEntity> rows = switchRepo.findByIdSystemId(ownerId);
        if (ownerId == ConstraintOwnership.GLOBAL_ID && rows.size() != 3) {
            throw new BusinessException(BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE,
                    "全局约束开关不完整，请检查 V3 数据库迁移");
        }
        return rows;
    }

    public Map<String, Long> loadSwitchVersions(long ownerId) {
        return loadSwitchRows(ownerId).stream().collect(Collectors.toUnmodifiableMap(
                sw -> sw.getId().getCategory(), SystemConstraintSwitchEntity::getVersion));
    }

    /** 只有系统内规则影响会话缓存。静态全局规则在写入时直接读取。 */
    public void constraintChanged(long ownerId) {
        if (ownerId != ConstraintOwnership.GLOBAL_ID) systemRepo.incrementSystemGrantVersion(ownerId);
    }

    /**
     * 获取 L3 全局角色继承图与静态约束协调悲观锁（{@code SELECT ... FROM sys_grant_version WHERE id = 1 FOR UPDATE}）并递增协调序号。
     *
     * <p>职责：串行化并发修改全局继承图（防双向并发加边成环 Write Skew）与跨角色静态约束启用检查。
     * <p>GRASP：纯虚构（Pure Fabrication）。
     *
     * @return 递增后的协调锁版本号
     */
    public long lockAndBumpGlobalGrantVersion() {
        GrantVersionEntity row = grantVersionRepo.lockSingleton()
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE, "sys_grant_version(id=1) 未初始化"));
        row.setVersion(row.getVersion() + 1);
        grantVersionRepo.saveAndFlush(row);
        return row.getVersion();
    }

    /** 只在写入前调用。清除无锁预判所加载的 JPA 实体，锁内再读取最新状态。 */
    public void shareAfterReadOnlyPrecheck() {
        entityManager.clear();
        grantVersionRepo.shareSingleton().orElseThrow(() -> new BusinessException(
                BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE, "sys_grant_version(id=1) 未初始化"));
    }

    /** 和共享锁一样隔离预读对象，独占锁还要推进协调版本。 */
    public long lockExclusivelyAfterReadOnlyPrecheck() {
        entityManager.clear();
        return lockAndBumpGlobalGrantVersion();
    }

    /** 先锁协调行，再锁角色。若等待期间变成需要独占锁，拒绝并重试，避免共享锁升级死锁。 */
    public void lockForRoleSystemGrants(SystemEntity system, long roleId) {
        if (requiresGlobalLockForRoleSystemGrants(system, roleId)) {
            lockExclusivelyAfterReadOnlyPrecheck();
            return;
        }
        shareAfterReadOnlyPrecheck();
        if (requiresGlobalLockForRoleSystemGrants(system, roleId)) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "授权保护范围已变化，请刷新重试");
        }
    }

    private boolean requiresGlobalLockForRoleSystemGrants(SystemEntity system, long roleId) {
        Optional<RoleEntity> targetOpt = roleRepo.findById(roleId);
        if (targetOpt.isPresent() && (targetOpt.get().isBuiltin() || "SUPER_ADMIN".equals(targetOpt.get().getCode()))) {
            return true;
        }
        Optional<RoleEntity> superOpt = roleRepo.findByCode("SUPER_ADMIN");
        if (superOpt.isPresent()) {
            Set<Long> superClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                    List.of(superOpt.get().getId()), loadEnabledRoleIds(), loadGlobalAdjacency());
            if (superClosure.contains(roleId)) {
                return true;
            }
        }
        Set<String> enabledSwitches = loadEnabledSwitchCategories(system.getId());
        if (!enabledSwitches.contains("ROLE_PERMISSION_CARDINALITY")) {
            return false;
        }
        return loadSystemConstraintSpecs(system).stream()
                .anyMatch(spec -> spec.enabled() && "PERMISSION_ROLE_COUNT".equals(spec.scope()));
    }

    /**
     * 读取全局角色继承有向邻接表（{@code seniorRoleId -> Set<juniorRoleId>}）。
     *
     * @return 全局角色继承邻接映射
     */
    public Map<Long, Set<Long>> loadGlobalAdjacency() {
        Map<Long, Set<Long>> adj = new HashMap<>();
        for (RoleHierarchyEntity edge : hierarchyRepo.findAll()) {
            adj.computeIfAbsent(edge.getId().getSeniorRoleId(), k -> new LinkedHashSet<>())
                    .add(edge.getId().getJuniorRoleId());
        }
        return adj;
    }

    /**
     * 读取当前全局处于 {@code ENABLED} 启用态的角色 ID 集合。
     *
     * @return 不可变的启用角色 ID 集合
     */
    public Set<Long> loadEnabledRoleIds() {
        return roleRepo.findAllByOrderByIdAsc().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 读取指定业务系统当前已开启的 RBAC2 约束开关类别集合。
     *
     * @param systemId 业务系统主键 ID
     * @return 已开启的约束类别名集合
     */
    public Set<String> loadEnabledSwitchCategories(long systemId) {
        return loadSwitchRows(systemId).stream()
                .filter(SystemConstraintSwitchEntity::isEnabled)
                .map(s -> s.getId().getCategory())
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 读取指定业务系统的全部约束规则及其角色/UI 成员表记录，还原为纯业务规约 {@link ConstraintRuleSpec} 列表。
     *
     * @param system 目标业务系统实体
     * @return 不可变的约束规则规约列表
     */
    public List<ConstraintRuleSpec> loadSystemConstraintSpecs(SystemEntity system) {
        return loadConstraintSpecs(ConstraintOwner.from(system));
    }

    public List<ConstraintRuleSpec> loadConstraintSpecs(ConstraintOwner owner) {
        List<ConstraintRuleEntity> rules = constraintRepo.findBySystemIdOrderByIdAsc(owner.id());
        if (rules.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rules.stream().map(ConstraintRuleEntity::getId).toList();
        Map<Long, List<ConstraintRoleMemberEntity>> roleMembers = constraintRoleMemberRepo.findByIdConstraintIdIn(ids)
                .stream()
                .collect(Collectors.groupingBy(m -> m.getId().getConstraintId()));
        Map<Long, List<ConstraintUiMemberEntity>> uiMembers = constraintUiMemberRepo.findByIdConstraintIdIn(ids)
                .stream()
                .collect(Collectors.groupingBy(m -> m.getId().getConstraintId()));
        List<ConstraintRuleSpec> specs = new ArrayList<>(rules.size());
        for (ConstraintRuleEntity rule : rules) {
            specs.add(toRuleSpec(
                    owner.code(),
                    rule,
                    roleMembers.getOrDefault(rule.getId(), List.of()),
                    uiMembers.getOrDefault(rule.getId(), List.of())));
        }
        return List.copyOf(specs);
    }

    /**
     * 将单条约束规则实体及其关联成员列表映射为纯领域规约 {@link ConstraintRuleSpec}。
     *
     * @param systemCode 所属业务系统编码
     * @param rule       约束规则实体
     * @param rMembers   角色维度成员实体列表
     * @param uMembers   UI 权限维度成员实体列表
     * @return 纯领域约束规则规约
     */
    public ConstraintRuleSpec toRuleSpec(
            String systemCode,
            ConstraintRuleEntity rule,
            List<ConstraintRoleMemberEntity> rMembers,
            List<ConstraintUiMemberEntity> uMembers) {
        Long targetRole = null;
        Set<Long> memberRoles = new LinkedHashSet<>();
        Long antecedentRole = null;
        Set<Long> consequentRoles = new LinkedHashSet<>();
        for (ConstraintRoleMemberEntity member : rMembers) {
            long rid = member.getId().getRoleId();
            if ("TARGET".equals(member.getMemberRole())) {
                targetRole = rid;
            } else if ("MEMBER".equals(member.getMemberRole())) {
                memberRoles.add(rid);
            } else if ("ANTECEDENT".equals(member.getMemberRole())) {
                antecedentRole = rid;
            } else if ("CONSEQUENT".equals(member.getMemberRole())) {
                consequentRoles.add(rid);
            }
        }
        Long targetUi = null;
        Set<Long> memberUis = new LinkedHashSet<>();
        Long antecedentUi = null;
        Set<Long> consequentUis = new LinkedHashSet<>();
        for (ConstraintUiMemberEntity member : uMembers) {
            long uid = member.getId().getUiResourceId();
            if ("TARGET".equals(member.getMemberRole())) {
                targetUi = uid;
            } else if ("MEMBER".equals(member.getMemberRole())) {
                memberUis.add(uid);
            } else if ("ANTECEDENT".equals(member.getMemberRole())) {
                antecedentUi = uid;
            } else if ("CONSEQUENT".equals(member.getMemberRole())) {
                consequentUis.add(uid);
            }
        }
        return new ConstraintRuleSpec(
                rule.getId(),
                rule.getSystemId(),
                systemCode,
                rule.getCode(),
                rule.getName(),
                rule.getDescription(),
                ConstraintDimension.valueOf(rule.getDimension()),
                ConstraintKind.valueOf(rule.getKind()),
                rule.getScope(),
                rule.getMinCount(),
                rule.getMaxCount(),
                "ENABLED".equals(rule.getStatus()),
                rule.getVersion(),
                targetRole,
                Set.copyOf(memberRoles),
                antecedentRole,
                Set.copyOf(consequentRoles),
                targetUi,
                Set.copyOf(memberUis),
                antecedentUi,
                Set.copyOf(consequentUis));
    }

    /**
     * 读取指定业务系统的 UI 资源树结构映射（{@code uiResourceId -> UiNodeSpec}）。
     *
     * @param systemId 业务系统主键 ID
     * @return 按主键有序排列的 UI 节点规约映射
     */
    public Map<Long, UiNodeSpec> loadSystemUiNodes(long systemId) {
        Map<Long, UiNodeSpec> map = new LinkedHashMap<>();
        for (UiResourceEntity entity : uiResourceRepo.findBySystemIdOrderByIdAsc(systemId)) {
            map.put(entity.getId(), new UiNodeSpec(
                    entity.getId(),
                    entity.getParentId(),
                    entity.getType(),
                    entity.getCode(),
                    entity.getStatus(),
                    entity.isProtectedCore()));
        }
        return map;
    }

    /**
     * 读取指定业务系统已登记的受控后端 API 及其关联的 {@code UI <-> API} 映射规约列表。
     *
     * @param systemId 业务系统主键 ID
     * @return API 映射规约列表
     */
    public List<ApiMappingSpec> loadSystemApiMappings(long systemId) {
        List<ApiOperationEntity> apis = apiOperationRepo.findBySystemIdOrderByIdAsc(systemId);
        Map<Long, Set<Long>> uiByApi = new HashMap<>();
        for (UiApiMappingEntity mapping : uiApiMappingRepo.findByIdSystemId(systemId)) {
            uiByApi.computeIfAbsent(mapping.getId().getApiOperationId(), k -> new LinkedHashSet<>())
                    .add(mapping.getId().getUiResourceId());
        }
        return apis.stream()
                .map(a -> new ApiMappingSpec(
                        a.getOperationId(),
                        a.isEnabled(),
                        a.getAccessPolicy(),
                        uiByApi.getOrDefault(a.getId(), Set.of())))
                .toList();
    }

    /**
     * 加载全部启用系统的 UI 树与经 HMAC 验签的角色直接授权快照列表。
     *
     * @return 全部启用业务系统的 UI 树与直接授权快照
     */
    public List<SystemUiGrantSnapshot> loadEnabledSystemUiGrantSnapshots() {
        List<SystemUiGrantSnapshot> result = new ArrayList<>();
        for (SystemEntity sys : systemRepo.findAll()) {
            if (!"ENABLED".equals(sys.getStatus())) {
                continue;
            }
            result.add(new SystemUiGrantSnapshot(
                    sys.getId(),
                    sys.getCode(),
                    loadSystemUiNodes(sys.getId()),
                    hmacSupport.loadVerifiedDirectGrantsBySystem(sys.getId())));
        }
        return List.copyOf(result);
    }

    /**
     * 加载供 {@code StaticConstraintCompliancePolicy} 评估静态用户-角色约束与多系统角色-权限约束的完整数据快照。
     *
     * @return 经完整 HMAC 验签的全局静态合规评估快照
     */
    public GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot() {
        return loadComplianceSnapshot(true);
    }

    public GlobalStaticComplianceSnapshot loadUserAssignmentSnapshot() {
        return loadComplianceSnapshot(false);
    }

    private GlobalStaticComplianceSnapshot loadComplianceSnapshot(boolean includeSystemGrants) {
        List<RoleEntity> allRoles = roleRepo.findAllByOrderByIdAsc();
        Set<Long> enabledRoleIds = allRoles.stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Set<Long> allRoleIds = allRoles.stream()
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());

        List<UserDirectRoleSnapshot> userSnapshots = new ArrayList<>();
        for (UserEntity user : userRepo.findByStatusNot("DELETED")) {
            hmacSupport.verifyUserIntegrity(user);
            Set<Long> directRoles = hmacSupport.loadVerifiedUserRoles(user.getId()).stream()
                    .map(UserRoleEntity::getRoleId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            userSnapshots.add(new UserDirectRoleSnapshot(user.getId(), directRoles));
        }

        List<SystemStaticConstraintSnapshot> systemSnapshots = new ArrayList<>();
        for (SystemEntity system : systemRepo.findAll()) {
            if (!"ENABLED".equals(system.getStatus())) {
                continue;
            }
            List<ConstraintRuleSpec> rules = loadSystemConstraintSpecs(system);
            if (!includeSystemGrants) {
                rules = rules.stream().filter(rule -> rule.dimension() == ConstraintDimension.USER_ROLE).toList();
            }
            if (rules.isEmpty()) continue;
            systemSnapshots.add(new SystemStaticConstraintSnapshot(
                    system.getId(), system.getCode(), loadEnabledSwitchCategories(system.getId()), rules,
                    includeSystemGrants ? loadSystemUiNodes(system.getId()) : Map.of(),
                    includeSystemGrants ? hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId()) : Map.of()));
        }
        return new GlobalStaticComplianceSnapshot(allRoleIds, enabledRoleIds, userSnapshots, systemSnapshots,
                loadEnabledSwitchCategories(ConstraintOwnership.GLOBAL_ID), loadConstraintSpecs(ConstraintOwner.GLOBAL),
                allRoles.stream().collect(Collectors.toMap(RoleEntity::getId, RoleEntity::getCode)));
    }

    /**
     * 加载供 {@code OperableSuperAdminPolicy} 核验“至少保留一名可正常激活登录的根部门超级管理员”的状态快照。
     *
     * @return 权限中心超级管理员可操作性快照
     */
    public OperableSuperAdminSnapshot loadOperableSuperAdminSnapshot() {
        Optional<SystemEntity> centerOpt = systemRepo.findByCode("rbac-center");
        Optional<RoleEntity> superRoleOpt = roleRepo.findByCode("SUPER_ADMIN");
        boolean centerEnabled = centerOpt.isPresent() && "ENABLED".equals(centerOpt.get().getStatus());
        Long superRoleId = superRoleOpt
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .orElse(null);

        Set<Long> enabledRoles = loadEnabledRoleIds();
        Map<Long, Set<Long>> adjacency = loadGlobalAdjacency();
        if (!centerEnabled) {
            return new OperableSuperAdminSnapshot(
                    false, superRoleId, adjacency, enabledRoles, Map.of(), Map.of(), Set.of(), List.of(), List.of());
        }

        SystemEntity center = centerOpt.get();
        Map<Long, DepartmentEntity> deptMap = departmentRepo.findAll().stream()
                .collect(Collectors.toMap(DepartmentEntity::getId, d -> d));
        List<RootAdminCandidateSnapshot> candidates = new ArrayList<>();
        for (UserEntity user : userRepo.findByStatusNot("DELETED")) {
            if (!"ACTIVE".equals(user.getStatus())) {
                continue;
            }
            hmacSupport.verifyUserIntegrity(user);
            DepartmentEntity dept = deptMap.get(user.getDepartmentId());
            if (dept == null || !"/1/".equals(dept.getPath())) {
                continue;
            }
            List<Long> directEnabled = hmacSupport.loadVerifiedUserRoles(user.getId()).stream()
                    .map(UserRoleEntity::getRoleId)
                    .filter(enabledRoles::contains)
                    .toList();
            candidates.add(new RootAdminCandidateSnapshot(user.getId(), directEnabled));
        }

        return new OperableSuperAdminSnapshot(
                true,
                superRoleId,
                adjacency,
                enabledRoles,
                loadSystemUiNodes(center.getId()),
                hmacSupport.loadVerifiedDirectGrantsBySystem(center.getId()),
                loadEnabledSwitchCategories(center.getId()),
                loadSystemConstraintSpecs(center),
                candidates);
    }

    /**
     * 校验会话、目标系统与用户行完整性，并读取构造作用域缓存键所需的轻量级版本指纹头部（不含任何动态约束计算）。
     *
     * @param sessionId          当前会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 会话版本指纹头部
     */
    @Transactional(readOnly = true)
    public SessionCacheKeyHeader validateAndLoadSessionHeader(long sessionId, String expectedSystemCode) {
        var rows = sessionRepo.findSessionAndSystem(sessionId);
        if (rows.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在");
        }
        SessionEntity session = (SessionEntity) rows.getFirst()[0];
        SystemEntity system = (SystemEntity) rows.getFirst()[1];
        validateSessionAndSystem(session, system, expectedSystemCode);
        UserEntity user = userRepo.findById(session.getUserId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户不存在"));
        hmacSupport.verifyUserIntegrity(user);
        return assembleSessionHeader(session, system, user);
    }

    /** GRASP 信息专家：复用入口已验签用户，只读取会话/系统与角色版本，不重复查询用户。 */
    @Transactional(readOnly = true)
    public SessionCacheKeyHeader loadSessionHeaderForVerifiedUser(
            UserEntity verifiedUser, long sessionId, String expectedSystemCode) {
        var rows = sessionRepo.findSessionAndSystem(sessionId);
        if (rows.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在");
        }
        SessionEntity session = (SessionEntity) rows.getFirst()[0];
        SystemEntity system = (SystemEntity) rows.getFirst()[1];
        validateSessionAndSystem(session, system, expectedSystemCode);
        if (!Objects.equals(session.getUserId(), verifiedUser.getId())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话归属用户与访问令牌主体不一致");
        }
        return assembleSessionHeader(session, system, verifiedUser);
    }

    /** GRASP 信息专家：先校验会话存活、系统受众与启用状态，保持通用会话读取的原有错误优先级。 */
    private static void validateSessionAndSystem(SessionEntity session, SystemEntity system, String expectedSystemCode) {
        if (!"ACTIVE".equals(session.getStatus()) || !session.getExpiresAt().isAfter(Instant.now())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期");
        }
        if (system == null) {
            throw new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在");
        }
        if (!Objects.equals(system.getCode(), expectedSystemCode)) {
            throw new BusinessException(BusinessErrorCode.CROSS_SYSTEM_AUDIENCE_MISMATCH, "访问令牌目标系统受众不匹配");
        }
        if (!"ENABLED".equals(system.getStatus())) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用");
        }
    }

    /** GRASP 信息专家：保持账号活动态校验并精准读取激活角色版本，构造作用域缓存键输入。 */
    private SessionCacheKeyHeader assembleSessionHeader(SessionEntity session, SystemEntity system, UserEntity user) {
        if (!"ACTIVE".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户账号已停用或已删除");
        }
        Map<Long, Long> versions = new LinkedHashMap<>();
        for (Object[] row : sessionActiveRoleRepo.findActiveRoleClosureVersions(session.getId())) {
            versions.put(((Number) row[0]).longValue(), row[1] == null ? -1L : ((Number) row[1]).longValue());
        }
        return new SessionCacheKeyHeader(user.getId(), user.getTokenVersion(), session.getId(), session.getVersion(),
                system.getId(), system.getCode(), system.getSystemGrantVersion(), List.copyOf(versions.keySet()), Map.copyOf(versions));
    }

    /**
     * 在缓存未命中时从权威关系库验签读取单会话授权推导所需的完整原始输入快照（交由 {@code SessionAuthorizationPolicy} 执行推导）。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统编码
     * @return 经三表 HMAC 验签后的单会话原始输入快照
     */
    @Transactional(readOnly = true)
    public SessionAuthzInputSnapshot loadAuthoritativeSessionAuthzInputs(long sessionId, String expectedSystemCode) {
        return loadAuthoritativeSessionAuthzInputs(validateAndLoadSessionHeader(sessionId, expectedSystemCode));
    }

    /** GRASP 信息专家：缓存回源复用已校验版本头，避免重复读取会话、系统与角色版本。 */
    @Transactional(readOnly = true)
    public SessionAuthzInputSnapshot loadAuthoritativeSessionAuthzInputs(SessionCacheKeyHeader header) {
        UserEntity user = userRepo.findById(header.userId()).orElseThrow();
        hmacSupport.verifyUserIntegrity(user);
        SystemEntity system = systemRepo.findById(header.systemId()).orElseThrow();

        List<RoleEntity> allRoles = roleRepo.findAllByOrderByIdAsc();
        Map<Long, String> roleCodesById = new LinkedHashMap<>();
        Set<Long> enabledRoleIds = new LinkedHashSet<>();
        for (RoleEntity r : allRoles) {
            roleCodesById.put(r.getId(), r.getCode());
            if ("ENABLED".equals(r.getStatus())) {
                enabledRoleIds.add(r.getId());
            }
        }
        List<Long> verifiedUserDirectRoles = hmacSupport.loadVerifiedUserRoles(user.getId()).stream()
                .map(UserRoleEntity::getRoleId)
                .toList();

        return new SessionAuthzInputSnapshot(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                hmacSupport.decryptUserName(user),
                user.getTokenVersion(),
                header.sessionId(),
                header.sessionVersion(),
                system.getCode(),
                system.getSystemGrantVersion(),
                roleCodesById,
                header.activeRoleClosureVersions(),
                enabledRoleIds,
                loadGlobalAdjacency(),
                loadSystemUiNodes(system.getId()),
                hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId()),
                verifiedUserDirectRoles,
                header.recordedActiveDirectRoleIds(),
                loadSystemApiMappings(system.getId()),
                loadEnabledSwitchCategories(system.getId()),
                loadSystemConstraintSpecs(system));
    }

    /**
     * 组装指定角色在目标业务系统的直接 UI 授权、有效 UI 集合、自动推导 API 集合、菱形多路径溯源树与强版本标签读视图。
     *
     * @param role   目标角色实体
     * @param system 目标业务系统实体
     * @return 角色在目标系统的完整赋权与溯源读视图
     */
    public RoleSystemGrantViewResult assembleRoleSystemGrantView(RoleEntity role, SystemEntity system) {
        List<RoleEntity> allRoles = roleRepo.findAllByOrderByIdAsc();
        Map<Long, String> codeById = allRoles.stream()
                .collect(Collectors.toMap(RoleEntity::getId, RoleEntity::getCode));
        Set<Long> enabledRoleIds = allRoles.stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = loadGlobalAdjacency();
        Map<Long, Set<Long>> directByRole = hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId());
        Set<Long> directSelf = new TreeSet<>(directByRole.getOrDefault(role.getId(), Set.of()));

        Map<Long, List<List<Long>>> pathsByJunior = RbacDerivationAlgorithms.enumerateAllEnabledPaths(
                role.getId(), enabledRoleIds, adj);
        Set<Long> rawUnion = new LinkedHashSet<>();
        for (Long reachableRole : pathsByJunior.keySet()) {
            rawUnion.addAll(directByRole.getOrDefault(reachableRole, Set.of()));
        }
        Map<Long, UiNodeSpec> uiSpecs = loadSystemUiNodes(system.getId());
        Set<Long> effectiveUiIds = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUnion, uiSpecs);
        Set<String> derivedApis = RbacDerivationAlgorithms.deriveEffectiveApiOperationIds(
                effectiveUiIds, loadSystemApiMappings(system.getId()));

        List<UiGrantNodeView> treeViews = new ArrayList<>();
        for (UiResourceEntity ui : uiResourceRepo.findBySystemIdOrderByIdAsc(system.getId())) {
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
                    ui.getId(),
                    ui.getParentId(),
                    ui.getType(),
                    ui.getCode(),
                    ui.getLabelZh(),
                    ui.getStatus(),
                    ui.isProtectedCore(),
                    directSelf.contains(ui.getId()),
                    effectiveUiIds.contains(ui.getId()),
                    List.copyOf(provenance)));
        }
        String etag = RoleGrantVersionTagCalculator.computeStrongVersionTag(system.getCode(), role.getId(), directSelf);
        return new RoleSystemGrantViewResult(
                role.getId(),
                role.getCode(),
                role.getName(),
                system.getCode(),
                etag,
                Set.copyOf(directSelf),
                effectiveUiIds,
                derivedApis,
                List.copyOf(treeViews));
    }

    /**
     * 基于已计算的会话授权快照，补齐可激活直接角色名称与目标系统已启用动态会话约束元数据，构建只读激活角色视图。
     *
     * @param sessionId              会话主键 ID
     * @param sessionVersion         会话当前乐观锁版本号
     * @param systemCode             受众业务系统编码
     * @param conflict               会话是否处于动态约束冲突态
     * @param conflictReasons        冲突规则提示列表
     * @param activatableDirectRoles 可激活直接角色 ID 列表
     * @param activeDirectRoles      当前已激活直接角色 ID 列表
     * @param effectiveUiCodes       当前有效 UI 短码列表
     * @param effectiveApiOperations 当前有效 API 操作标识列表
     * @return 会话激活角色与动态约束提示读视图
     */
    @Transactional(readOnly = true)
    public SessionActiveRolesResult assembleSessionActiveRolesView(
            long sessionId,
            long sessionVersion,
            String systemCode,
            boolean conflict,
            List<String> conflictReasons,
            List<Long> activatableDirectRoles,
            List<Long> activeDirectRoles,
            List<String> effectiveUiCodes,
            List<String> effectiveApiOperations) {
        Map<Long, RoleEntity> rolesById = (activatableDirectRoles.isEmpty() ? List.<RoleEntity>of()
                : roleRepo.findAllById(activatableDirectRoles)).stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> r, (a, b) -> a, LinkedHashMap::new));
        List<ActivatableRoleItem> activatable = activatableDirectRoles.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(r -> new ActivatableRoleItem(r.getId(), r.getCode(), r.getName()))
                .toList();
        SystemEntity system = systemRepo.findByCode(systemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "系统不存在: " + systemCode));
        Set<String> enabledSwitches = loadEnabledSwitchCategories(system.getId());
        List<DynamicConstraintHint> dynamicHints = new ArrayList<>();
        for (ConstraintRuleSpec spec : loadSystemConstraintSpecs(system)) {
            if (!spec.enabled() || !enabledSwitches.contains(spec.key().switchCategory())) {
                continue;
            }
            if ("DSD".equals(spec.scope())
                    || "DYNAMIC_CO".equals(spec.scope())
                    || "SESSION_ROLE_COUNT".equals(spec.scope())) {
                List<Long> related = new ArrayList<>();
                if (spec.antecedentRoleId() != null) {
                    related.add(spec.antecedentRoleId());
                }
                related.addAll(spec.memberRoleIds());
                related.addAll(spec.consequentRoleIds());
                dynamicHints.add(new DynamicConstraintHint(
                        spec.code(), spec.name(), spec.scope(), spec.minCount(), spec.maxCount(), List.copyOf(related)));
            }
        }
        Set<String> merged = new LinkedHashSet<>(effectiveUiCodes);
        merged.addAll(effectiveApiOperations);
        return new SessionActiveRolesResult(
                sessionId,
                sessionVersion,
                conflict,
                conflictReasons,
                activatable,
                activeDirectRoles,
                List.copyOf(dynamicHints),
                List.copyOf(merged));
    }

    /**
     * 递增受变更影响的角色及其全部上级祖先角色的 {@code closure_version}，使关联会话自动切换新缓存键而无关角色保持命中。
     *
     * @param changedRoleIds 直接发生赋权或继承边变更的角色 ID 集合
     * @param adjacency      全局角色继承邻接表
     * @return 实际被递增 {@code closure_version} 的自身及祖先角色 ID 集合
     */
    public Set<Long> bumpAffectedRoleClosureVersions(Collection<Long> changedRoleIds, Map<Long, Set<Long>> adjacency) {
        Set<Long> affected = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(changedRoleIds, adjacency);
        if (!affected.isEmpty()) {
            roleRepo.bumpClosureVersions(affected);
        }
        return affected;
    }

    /**
     * 承载单次模拟鉴权读取前后用于核对并发一致性的版本戳记。
     */
    private record SimulationVersionStamp(
            long systemGrantVersion,
            String systemStatus,
            long userTokenVersion,
            long userRoleVersion,
            String userStatus,
            Map<Long, Long> roleClosureVersions
    ) {
    }

    /**
     * 读取经三表 {@code HMAC-SHA256} 验签且前后版本号一致的鉴权模拟输入快照（若读取期间发生并发权限变更则最多重试 3 次，仍不一致返回 {@code 503}）。
     *
     * <p>职责：从关系数据库抓取纯粹的只读输入快照并校验一致性，不包含任何代查范围裁决或约束推导逻辑（遵守审查红线 5）。
     * <p>GRASP：纯虚构（Pure Fabrication）与信息专家（Information Expert）。
     *
     * @param systemCode 目标业务系统唯一编码
     * @param userId     被查目标用户主键 ID
     * @param sessionId  可选参考会话主键 ID
     * @return 版本一致且三表验签通过的纯内存模拟输入快照
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AuthorizationSimulationInputSnapshot loadConsistentSimulationSnapshot(
            String systemCode,
            long userId,
            Long sessionId) {
        final int maxAttempts = 3;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            SystemEntity preSystem = systemRepo.findByCode(systemCode.trim())
                    .orElseThrow(() -> new BusinessException(
                            BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在: " + systemCode));
            UserEntity preUser = userRepo.findById(userId)
                    .orElseThrow(() -> new BusinessException(
                            BusinessErrorCode.USER_NOT_FOUND, "被模拟用户不存在: " + userId));
            hmacSupport.verifyUserIntegrity(preUser);
            DepartmentEntity dept = departmentRepo.findById(preUser.getDepartmentId())
                    .orElseThrow(() -> new BusinessException(
                            BusinessErrorCode.DEPARTMENT_NOT_FOUND, "被模拟用户归属部门不存在"));

            List<RoleEntity> preRoles = roleRepo.findAllByOrderByIdAsc();
            SimulationVersionStamp preStamp = buildSimulationStamp(preSystem, preUser, preRoles);

            List<Long> sessionRecordedRoleIds = null;
            if (sessionId != null) {
                SessionEntity refSession = sessionRepo.findById(sessionId)
                        .orElseThrow(() -> new BusinessException(
                                BusinessErrorCode.NOT_FOUND, "指定的参考会话不存在: " + sessionId));
                if (!Objects.equals(refSession.getUserId(), preUser.getId())
                        || !Objects.equals(refSession.getSystemId(), preSystem.getId())) {
                    throw new BusinessException(
                            BusinessErrorCode.INVALID_ARGUMENT, "参考 sessionId 与被查 userId 或目标 systemCode 不归属同一会话");
                }
                sessionRecordedRoleIds = sessionActiveRoleRepo.findByIdSessionId(sessionId).stream()
                        .map(a -> a.getId().getRoleId())
                        .sorted()
                        .toList();
            }

            Map<Long, SimulationRoleMeta> rolesById = new LinkedHashMap<>();
            Set<Long> enabledRoleIds = new LinkedHashSet<>();
            for (RoleEntity r : preRoles) {
                rolesById.put(r.getId(), new SimulationRoleMeta(
                        r.getId(), r.getCode(), r.getName(), r.getStatus(), r.getClosureVersion()));
                if ("ENABLED".equals(r.getStatus())) {
                    enabledRoleIds.add(r.getId());
                }
            }

            Map<Long, Set<Long>> adj = loadGlobalAdjacency();
            List<Long> verifiedUserDirectRoles = hmacSupport.loadVerifiedUserRoles(preUser.getId()).stream()
                    .map(UserRoleEntity::getRoleId)
                    .toList();
            Map<Long, UiNodeSpec> uiNodes = loadSystemUiNodes(preSystem.getId());
            Map<Long, Set<Long>> verifiedDirectGrants = hmacSupport.loadVerifiedDirectGrantsBySystem(preSystem.getId());
            List<SimulationApiRouteSpec> apiRoutes = loadSystemSimulationApiRoutes(preSystem.getId());
            Set<String> enabledSwitches = loadEnabledSwitchCategories(preSystem.getId());
            List<ConstraintRuleSpec> systemRules = loadSystemConstraintSpecs(preSystem);

            SystemEntity postSystem = systemRepo.findById(preSystem.getId())
                    .orElseThrow(() -> new BusinessException(
                            BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在: " + systemCode));
            UserEntity postUser = userRepo.findById(preUser.getId())
                    .orElseThrow(() -> new BusinessException(
                            BusinessErrorCode.USER_NOT_FOUND, "被模拟用户不存在: " + userId));
            List<RoleEntity> postRoles = roleRepo.findAllByOrderByIdAsc();
            SimulationVersionStamp postStamp = buildSimulationStamp(postSystem, postUser, postRoles);

            if (preStamp.equals(postStamp)) {
                return new AuthorizationSimulationInputSnapshot(
                        preSystem.getId(),
                        preSystem.getCode(),
                        preSystem.getStatus(),
                        preSystem.getSystemGrantVersion(),
                        preUser.getId(),
                        preUser.getSubject(),
                        preUser.getStatus(),
                        dept.getPath(),
                        rolesById,
                        enabledRoleIds,
                        adj,
                        verifiedUserDirectRoles,
                        sessionRecordedRoleIds,
                        uiNodes,
                        verifiedDirectGrants,
                        apiRoutes,
                        enabledSwitches,
                        systemRules);
            }
        }
        throw new BusinessException(
                BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE,
                "授权数据正发生高频并发变更，连续重试 3 次仍未能获取一致版本快照");
    }

    /**
     * 读取目标业务系统已登记的全部受控 API（含 HTTP 方法与路径模板）及关联的 UI 资源映射列表。
     *
     * @param systemId 业务系统主键 ID
     * @return 受控 API 路由与 UI 映射规约列表
     */
    public List<SimulationApiRouteSpec> loadSystemSimulationApiRoutes(long systemId) {
        List<ApiOperationEntity> apis = apiOperationRepo.findBySystemIdOrderByIdAsc(systemId);
        Map<Long, Set<Long>> uiByApi = new HashMap<>();
        for (UiApiMappingEntity mapping : uiApiMappingRepo.findByIdSystemId(systemId)) {
            uiByApi.computeIfAbsent(mapping.getId().getApiOperationId(), k -> new LinkedHashSet<>())
                    .add(mapping.getId().getUiResourceId());
        }
        return apis.stream()
                .map(a -> new SimulationApiRouteSpec(
                        a.getOperationId(),
                        a.getMethod(),
                        a.getPathTemplate(),
                        a.isEnabled(),
                        a.getAccessPolicy(),
                        uiByApi.getOrDefault(a.getId(), Set.of())))
                .toList();
    }

    /**
     * 构造模拟快照一致性比对所需的轻量版本戳记。
     */
    private static SimulationVersionStamp buildSimulationStamp(
            SystemEntity system,
            UserEntity user,
            List<RoleEntity> roles) {
        Map<Long, Long> closureMap = new LinkedHashMap<>();
        for (RoleEntity r : roles) {
            closureMap.put(r.getId(), r.getClosureVersion());
        }
        return new SimulationVersionStamp(
                system.getSystemGrantVersion(),
                system.getStatus(),
                user.getTokenVersion(),
                user.getUserRoleVersion(),
                user.getStatus(),
                Map.copyOf(closureMap));
    }
}
