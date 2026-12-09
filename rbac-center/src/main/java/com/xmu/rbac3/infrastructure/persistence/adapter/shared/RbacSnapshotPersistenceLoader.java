package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter.CachedSessionAuthzSnapshot;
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
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.OperableSuperAdminSnapshot;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.RootAdminCandidateSnapshot;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.SystemStaticConstraintSnapshot;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.port.policy.RbacComplianceSnapshots.UserDirectRoleSnapshot;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.ApiMappingSpec;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.UiGrantNodeView;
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

/**
 * 权限中心关系型数据快照加载、L3 协调锁与作用域会话快照装配器。
 *
 * <p>设计整改说明（落实审查项 #1 与 H01）：
 * <ul>
 *   <li>不再暴露 20 个底层 JPA Repository 的 getter，杜绝把本类当作“万能仓储口袋”；</li>
 *   <li>只负责从关系库验签读取不可变快照（{@link GlobalStaticComplianceSnapshot}、{@link OperableSuperAdminSnapshot}、
 *       {@link SystemUiGrantSnapshot}、{@link CachedSessionAuthzSnapshot}）及更新闭包版本号；</li>
 *   <li>上界校验、静态约束裁决与最后超管裁决已全部上移至 {@code com.xmu.rbac3.service.port.policy} 纯业务策略层。</li>
 * </ul>
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RbacSnapshotPersistenceLoader {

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
    private final ConstraintEvaluatorRegistry constraintEvaluatorRegistry;
    private final ScopedAuthzSnapshotCacheAdapter snapshotCache;

    /**
     * 装配权限快照查询所需的 JPA 仓储、行级 HMAC 验签组件与作用域快照缓存适配器。
     *
     * <p>职责：集中封装多表关联读取与行级验签组装，向三套范式的适配器和策略层提供干净的不可变业务快照。
     * <p>GRASP：纯虚构（Pure Fabrication）与保护变化（Protected Variations）。屏蔽多表关联抓取和 Redis 作用域快照回填细节，
     * 同时把业务允许/拒绝的策略判断留给上层策略对象。
     *
     * @param systemRepo                  业务系统仓储
     * @param switchRepo                  系统约束类别开关仓储
     * @param departmentRepo              组织部门仓储
     * @param userRepo                    用户仓储
     * @param roleRepo                    全局角色仓储
     * @param hierarchyRepo               角色继承边仓储
     * @param constraintRepo              约束规则主表仓储
     * @param constraintRoleMemberRepo    角色约束成员仓储
     * @param constraintUiMemberRepo      权限约束成员仓储
     * @param sessionRepo                 用户会话仓储
     * @param sessionActiveRoleRepo       会话当前激活角色仓储
     * @param uiResourceRepo              系统 UI 权限树仓储
     * @param apiOperationRepo            后端受控 API 登记仓储
     * @param uiApiMappingRepo            UI-API 映射关系仓储
     * @param grantVersionRepo            全局协调锁单行表仓储
     * @param hmacSupport                 三表 HMAC 验签与解密辅助组件
     * @param constraintEvaluatorRegistry 动态会话冲突标记所需的评估器注册表
     * @param snapshotCache               作用域版本化 Redis 会话快照缓存适配器
     */
    public RbacSnapshotPersistenceLoader(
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
            HmacIntegrityPersistenceSupport hmacSupport,
            ConstraintEvaluatorRegistry constraintEvaluatorRegistry,
            ScopedAuthzSnapshotCacheAdapter snapshotCache) {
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
        this.constraintEvaluatorRegistry = constraintEvaluatorRegistry;
        this.snapshotCache = snapshotCache;
    }

    /**
     * 获取 L3 全局角色继承图与静态约束协调悲观锁（{@code SELECT ... FROM sys_grant_version WHERE id = 1 FOR UPDATE}）并递增协调序号。
     *
     * <p>职责：串行化并发修改全局继承图（防双向并发加边成环 Write Skew）与跨角色静态约束启用检查。
     * <p>GRASP：纯虚构（Pure Fabrication）。提供细粒度数据库事务协调原语，仅在图变迁或全局静态约束变更时按需调用。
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

    /**
     * 读取全局角色继承有向邻接表（{@code seniorRoleId -> Set<juniorRoleId>}）。
     *
     * <p>职责：从 {@code sys_role_hierarchy} 加载当前全部继承边供闭包推导与图聚合重建使用。
     * <p>GRASP：信息专家（Information Expert）。直接从继承边表构建内存邻接结构。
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
     * <p>职责：提取启用角色集合，供继承闭包展开与上界策略计算使用。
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
     * <p>职责：查询 {@code sys_system_constraint_switch} 中 {@code enabled = true} 的类别名称。
     *
     * @param systemId 业务系统主键 ID
     * @return 已开启的约束类别名集合
     */
    public Set<String> loadEnabledSwitchCategories(long systemId) {
        return switchRepo.findByIdSystemId(systemId).stream()
                .filter(SystemConstraintSwitchEntity::isEnabled)
                .map(s -> s.getId().getCategory())
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 读取指定业务系统的全部约束规则及其角色/UI 成员表记录，还原为纯业务规约 {@link ConstraintRuleSpec} 列表。
     *
     * <p>职责：批量拉取规则主表及两张成员子表，避免 N+1 查询并转换为与 ORM 无关的规则规约对象。
     * <p>GRASP：保护变化（Protected Variations）。将三张约束持久化表的关联拼接封装在加载器内。
     *
     * @param system 目标业务系统实体
     * @return 不可变的约束规则规约列表
     */
    public List<ConstraintRuleSpec> loadSystemConstraintSpecs(SystemEntity system) {
        List<ConstraintRuleEntity> rules = constraintRepo.findBySystemIdOrderByIdAsc(system.getId());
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
                    system.getCode(),
                    rule,
                    roleMembers.getOrDefault(rule.getId(), List.of()),
                    uiMembers.getOrDefault(rule.getId(), List.of())));
        }
        return List.copyOf(specs);
    }

    /**
     * 将单条约束规则实体及其关联成员列表映射为纯领域规约 {@link ConstraintRuleSpec}。
     *
     * <p>职责：按成员表中的 {@code TARGET} / {@code MEMBER} / {@code ANTECEDENT} / {@code CONSEQUENT} 角色归类组装不可变规约。
     * <p>GRASP：信息专家（Information Expert）。依据持久化成员角色标签还原领域规约结构。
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
     * <p>职责：提供父子祖先链可达性裁剪所需的全部节点元数据。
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
     * <p>职责：从 {@code sys_api_operation} 与 {@code sys_ui_api_mapping} 组装供权限自动推导使用的映射表。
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
     * 加载全部启用系统的 UI 节点树与经 HMAC 验签的角色直接授权快照列表。
     *
     * <p>职责：为业务层的 {@code OperatorPrivilegeCeilingPolicy} 提供纯数据快照，本方法自身不执行任何上界抛错判断。
     * <p>GRASP：低耦合（Low Coupling）与高内聚（High Cohesion）。严格遵守“加载器供数、策略层裁决”的职责边界。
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
     * <p>职责：逐行验签读取全部非 {@code DELETED} 用户的直接角色指派及各启用系统的约束规则、开关与赋权关系，不在此处做违规裁决。
     * <p>GRASP：保护变化（Protected Variations）。把跨表读取与行级 HMAC 验签收敛在持久化加载层，向纯策略对象交付不可变快照。
     *
     * @return 经完整 HMAC 验签的全局静态合规评估快照
     */
    public GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot() {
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
            systemSnapshots.add(new SystemStaticConstraintSnapshot(
                    system.getId(),
                    system.getCode(),
                    loadEnabledSwitchCategories(system.getId()),
                    loadSystemConstraintSpecs(system),
                    loadSystemUiNodes(system.getId()),
                    hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId())));
        }
        return new GlobalStaticComplianceSnapshot(allRoleIds, enabledRoleIds, userSnapshots, systemSnapshots);
    }

    /**
     * 加载供 {@code OperableSuperAdminPolicy} 核验“至少保留一名可正常激活登录的根部门超级管理员”的状态快照。
     *
     * <p>职责：从当前事务内可见的最新状态抓取 {@code rbac-center}、{@code SUPER_ADMIN} 角色、全局继承边及根部门活动管理员候选列表。
     * <p>GRASP：信息专家（Information Expert）。只采集并验签底层表状态，将超管底线是否被跌破的业务判断完全交给 {@code OperableSuperAdminPolicy}。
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
     * 读取或权威计算指定会话在目标受众系统的一致性授权快照（优先命中作用域版本化 Redis 缓存，未命中则验签计算并回填）。
     *
     * <p>职责：拼装包含 {@code tokenVersion}、{@code sessionVersion}、{@code systemGrantVersion} 与当前激活角色 {@code closureVersion}
     * 指纹的作用域缓存键，实现细粒度零误伤的增量缓存切换。
     * <p>GRASP：保护变化（Protected Variations）。向安全过滤链和三种范式屏蔽作用域版本化缓存命中与权威回源细节。
     *
     * @param sessionId          当前会话主键 ID
     * @param expectedSystemCode 令牌绑定的受众系统编码
     * @return 当前会话的一致性授权快照
     */
    public CachedSessionAuthzSnapshot loadOrComputeSessionSnapshot(long sessionId, String expectedSystemCode) {
        SessionEntity session = sessionRepo.findById(sessionId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));
        if (!"ACTIVE".equals(session.getStatus()) || !session.getExpiresAt().isAfter(Instant.now())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期");
        }
        SystemEntity system = systemRepo.findById(session.getSystemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        if (!Objects.equals(system.getCode(), expectedSystemCode)) {
            throw new BusinessException(BusinessErrorCode.CROSS_SYSTEM_AUDIENCE_MISMATCH, "访问令牌目标系统受众不匹配");
        }
        if (!"ENABLED".equals(system.getStatus())) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用");
        }
        UserEntity user = userRepo.findById(session.getUserId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户不存在"));
        hmacSupport.verifyUserIntegrity(user);
        if (!"ACTIVE".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户账号已停用或已删除");
        }

        List<Long> activeDirectRoleIds = sessionActiveRoleRepo.findByIdSessionId(sessionId).stream()
                .map(a -> a.getId().getRoleId())
                .sorted()
                .toList();
        Map<Long, RoleEntity> rolesById = roleRepo.findAllByOrderByIdAsc().stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> r, (a, b) -> a, LinkedHashMap::new));
        Map<Long, Long> activeRoleClosureVersions = new LinkedHashMap<>();
        for (Long rid : activeDirectRoleIds) {
            RoleEntity role = rolesById.get(rid);
            activeRoleClosureVersions.put(rid, role != null ? role.getClosureVersion() : -1L);
        }

        String scopedKey = ScopedAuthzSnapshotCacheAdapter.buildScopedKey(
                system.getCode(),
                session.getId(),
                user.getTokenVersion(),
                session.getVersion(),
                system.getSystemGrantVersion(),
                activeRoleClosureVersions);
        Optional<CachedSessionAuthzSnapshot> cached = snapshotCache.getSync(scopedKey);
        if (cached.isPresent()) {
            return cached.get();
        }

        CachedSessionAuthzSnapshot computed = computeAuthoritativeSessionSnapshot(
                user, session, system, rolesById, activeDirectRoleIds);
        snapshotCache.putSync(scopedKey, computed);
        return computed;
    }

    /**
     * 组装指定角色在目标业务系统的直接 UI 授权、有效 UI 集合、自动推导 API 集合、菱形多路径溯源树与强 ETag 读模型视图。
     *
     * <p>职责：封装跨范式一致的只读权限树溯源视图组装逻辑，确保三套实现对外返回字节级一致的 {@link RoleSystemGrantViewResult}。
     * <p>GRASP：信息专家（Information Expert）。结合角色表、全局继承边、经 HMAC 验签的直接授权和 UI-API 映射一次性生成完整读视图。
     *
     * @param role   目标角色实体
     * @param system 目标业务系统实体
     * @return 角色在目标系统的完整赋权与溯源视图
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
        String etag = RbacDerivationAlgorithms.computeStrongEtag(system.getCode(), role.getId(), directSelf);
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
     * 基于已计算的会话授权快照，补齐可激活直接角色的中文名称与目标系统已启用动态会话约束提示，构建 {@link SessionActiveRolesResult}。
     *
     * <p>职责：为会话激活角色查询与 {@code 403 SESSION_ROLE_CONFLICT} 在线自救弹窗组装统一的展示读模型。
     * <p>GRASP：信息专家（Information Expert）。将会话快照中的角色 ID 与系统当前启用动态规则规约关联为前端可读提示。
     *
     * @param sessionId               会话主键 ID
     * @param sessionVersion          会话当前乐观锁版本号
     * @param systemCode              受众业务系统编码
     * @param conflict                会话是否处于动态约束冲突态
     * @param conflictReasons         冲突规则提示列表
     * @param activatableDirectRoles  可激活直接角色 ID 列表
     * @param activeDirectRoles       当前已激活直接角色 ID 列表
     * @param effectiveUiCodes        当前有效 UI 短码列表
     * @param effectiveApiOperations  当前有效 API 操作标识列表
     * @return 会话激活角色与动态约束提示视图
     */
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
        Map<Long, RoleEntity> rolesById = roleRepo.findAllByOrderByIdAsc().stream()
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
     * 计算当前会话有效角色集合在全部启用业务系统所覆盖的有效 UI 资源上界映射（{@code systemCode -> Set<uiResourceId>}）。
     *
     * <p>职责：在请求入口构建 {@code OperatorContext} 时预计算操作者在各系统的最大可委派 UI 集合。
     * <p>GRASP：信息专家（Information Expert）。根据会话有效角色闭包与各系统经 HMAC 验签的直接赋权表计算上界数据。
     *
     * @param sessionEffectiveRoleIds 当前会话有效角色闭包 ID 集合
     * @return 按系统编码索引的可委派 UI 资源 ID 上界映射
     */
    public Map<String, Set<Long>> computeCeilingUiIdsAcrossSystems(Collection<Long> sessionEffectiveRoleIds) {
        if (sessionEffectiveRoleIds == null || sessionEffectiveRoleIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<Long>> ceilings = new HashMap<>();
        for (SystemEntity sys : systemRepo.findAll()) {
            if (!"ENABLED".equals(sys.getStatus())) {
                continue;
            }
            Map<Long, UiNodeSpec> uiNodes = loadSystemUiNodes(sys.getId());
            Map<Long, Set<Long>> directGrants = hmacSupport.loadVerifiedDirectGrantsBySystem(sys.getId());
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long rid : sessionEffectiveRoleIds) {
                rawUi.addAll(directGrants.getOrDefault(rid, Set.of()));
            }
            ceilings.put(sys.getCode(), RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, uiNodes));
        }
        return Map.copyOf(ceilings);
    }

    /**
     * 递增受变更影响的角色及其全部上级祖先角色的 {@code closure_version}，使关联会话自动切换新缓存键而无关角色保持命中。
     *
     * <p>职责：落实审查红线 8（按受影响角色祖先闭包粒度增量推进版本号，严禁全库一刀切清空缓存）。
     * <p>GRASP：信息专家（Information Expert）。利用逆向祖先可达算法精确定位受波及角色集合并执行单条批量更新。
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
     * 从权威关系库验签计算单个会话在目标系统的有效角色、有效 UI 短码、自动推导 API 及动态会话冲突状态。
     *
     * <p>职责：在作用域 Redis 缓存未命中时执行完整的三表 HMAC 验签、闭包展开、UI-API 推导与动态冲突标记计算。
     *
     * @param user                已通过行级 HMAC 验签的用户实体
     * @param session             当前活跃会话实体
     * @param system              目标受众业务系统实体
     * @param rolesById           全局角色映射表
     * @param activeDirectRoleIds 会话当前记录的直接激活角色 ID 列表
     * @return 新计算出的不可变会话授权快照
     */
    private CachedSessionAuthzSnapshot computeAuthoritativeSessionSnapshot(
            UserEntity user,
            SessionEntity session,
            SystemEntity system,
            Map<Long, RoleEntity> rolesById,
            List<Long> activeDirectRoleIds) {
        Set<Long> enabledRoleIds = rolesById.values().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = loadGlobalAdjacency();
        Map<Long, UiNodeSpec> uiNodes = loadSystemUiNodes(system.getId());
        Map<Long, Set<Long>> directGrants = hmacSupport.loadVerifiedDirectGrantsBySystem(system.getId());

        Set<Long> directAssignedEnabled = hmacSupport.loadVerifiedUserRoles(user.getId()).stream()
                .map(UserRoleEntity::getRoleId)
                .filter(enabledRoleIds::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        List<Long> activatableDirectIds = new ArrayList<>();
        for (Long directRoleId : directAssignedEnabled) {
            Set<Long> singleClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                    List.of(directRoleId), enabledRoleIds, adj);
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long r : singleClosure) {
                rawUi.addAll(directGrants.getOrDefault(r, Set.of()));
            }
            if (!RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, uiNodes).isEmpty()) {
                activatableDirectIds.add(directRoleId);
            }
        }

        Set<Long> validActiveDirect = activeDirectRoleIds.stream()
                .filter(directAssignedEnabled::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> effectiveRoleIds = RbacDerivationAlgorithms.computeEnabledClosure(
                validActiveDirect, enabledRoleIds, adj);

        Set<String> enabledSwitches = loadEnabledSwitchCategories(system.getId());
        List<ConstraintRuleSpec> systemRules = loadSystemConstraintSpecs(system);
        ConstraintEvaluationContext dynCtx = new ConstraintEvaluationContext(
                system.getCode(), enabledRoleIds, Map.of(), Map.of(), Map.of(), validActiveDirect, effectiveRoleIds);
        List<ConstraintViolationDetail> dynViolations = constraintEvaluatorRegistry.evaluateRules(
                enabledSwitches, systemRules, EnforcementPhase.DYNAMIC_SESSION, dynCtx);
        boolean conflict = !dynViolations.isEmpty();
        List<String> conflictReasons = dynViolations.stream()
                .map(v -> v.ruleCode() + ": " + v.messageZh())
                .toList();

        List<String> effectiveRoleCodes;
        List<String> effectiveUiCodes;
        List<String> effectiveApiOps;
        if (conflict || validActiveDirect.isEmpty()) {
            effectiveRoleCodes = List.of();
            effectiveUiCodes = List.of();
            effectiveApiOps = List.of();
        } else {
            effectiveRoleCodes = effectiveRoleIds.stream()
                    .map(rolesById::get)
                    .filter(Objects::nonNull)
                    .map(RoleEntity::getCode)
                    .toList();
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long r : effectiveRoleIds) {
                rawUi.addAll(directGrants.getOrDefault(r, Set.of()));
            }
            Set<Long> effUiIds = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, uiNodes);
            effectiveUiCodes = effUiIds.stream()
                    .map(uiNodes::get)
                    .filter(Objects::nonNull)
                    .map(UiNodeSpec::code)
                    .toList();
            effectiveApiOps = new ArrayList<>(
                    RbacDerivationAlgorithms.deriveEffectiveApiOperationIds(effUiIds, loadSystemApiMappings(system.getId())));
        }

        String decryptedName = hmacSupport.decryptUserName(user);
        return new CachedSessionAuthzSnapshot(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                decryptedName,
                session.getId(),
                system.getCode(),
                session.getVersion(),
                conflict,
                conflictReasons,
                List.copyOf(activatableDirectIds),
                List.copyOf(validActiveDirect),
                effectiveRoleCodes,
                effectiveUiCodes,
                List.copyOf(effectiveApiOps));
    }
}
