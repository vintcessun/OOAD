package com.xmu.rbac3.service.governance;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.AfterCommitCacheEvictionSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentAllowedRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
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
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiApiMappingJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentAllowedRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserRoleJpaRepository;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Transactional;

/**
 * 跨三套后端范式共享的权限中心管理端目录与治理用例服务。
 *
 * <p>集中承载权限中心后台的系统与权限目录（含同一流程 {@code UI <-> API} 绑定与清单原子同步）、单根部门树与角色准入、
 * 用户档案加密维护与直接角色指派、多路径（含断路）权限溯源以及全局角色/约束编辑能力，100% 复用共享领域策略（{@link OperatorPrivilegeCeilingPolicy}、
 * {@link StaticConstraintCompliancePolicy}、{@link ConstraintRuleEngine}）与三表 HMAC 防篡改验签机制。
 */
public class AdminGovernanceService implements AdminGovernanceUseCase {

    private static final String CACHE_USER_LOOKUP = "rbac:user-lookup";
    private static final String CACHE_DEPT_PAGE = "rbac:dept-page";
    private static final String CACHE_DEPT_USERS = "rbac:dept-users";
    private static final String CACHE_SYSTEM_META = "rbac:system-meta";

    private static final List<String> SIX_SWITCH_CATEGORIES = List.of(
            "USER_ROLE_CARDINALITY",
            "USER_ROLE_MUTUAL_EXCLUSION",
            "USER_ROLE_CO_OCCURRENCE",
            "ROLE_PERMISSION_CARDINALITY",
            "ROLE_PERMISSION_MUTUAL_EXCLUSION",
            "ROLE_PERMISSION_CO_OCCURRENCE");

    private static final Set<String> ALLOWED_UI_TYPES = Set.of("DIRECTORY", "MENU", "BUTTON");
    private static final Set<String> ALLOWED_HTTP_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> ALLOWED_ACCESS_POLICIES = Set.of("PUBLIC", "AUTHENTICATED", "PROTECTED");

    private final SystemJpaRepository systemRepo;
    private final SystemConstraintSwitchJpaRepository switchRepo;
    private final DepartmentJpaRepository departmentRepo;
    private final DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo;
    private final UserJpaRepository userRepo;
    private final UserRoleJpaRepository userRoleRepo;
    private final RoleJpaRepository roleRepo;
    private final RoleHierarchyJpaRepository hierarchyRepo;
    private final RoleUiResourceJpaRepository roleUiRepo;
    private final UiResourceJpaRepository uiResourceRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final UiApiMappingJpaRepository uiApiMappingRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintRoleMemberJpaRepository constraintRoleMemberRepo;
    private final ConstraintUiMemberJpaRepository constraintUiMemberRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final AfterCommitCacheEvictionSupport cacheEvictionSupport;
    private final SessionAuthzSnapshotPort sessionAuthzSnapshotPort;
    private final FieldEncryptionPort fieldEncryptionPort;
    private final PasswordCryptoPort passwordCryptoPort;
    private final ConstraintRuleEngine constraintRuleEngine;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配管理端治理服务所需的各持久化仓储、三表 HMAC 验签与快照加载组件、密码学端口、纯领域策略与审计登记端口。
     *
     * <p>职责：收拢后台目录与治理用例的事务编排依赖，不在业务类中触碰 {@code EntityManager} 或底层切面实现。
     * <p>GRASP：控制器/用例协调者（Controller）与低耦合（Low Coupling）。
     *
     * @param systemRepo                业务系统仓储
     * @param switchRepo                系统约束开关仓储
     * @param departmentRepo            组织部门仓储
     * @param departmentAllowedRoleRepo 部门准入角色仓储
     * @param userRepo                  用户主表仓储
     * @param userRoleRepo              用户直接角色仓储
     * @param roleRepo                  全局角色仓储
     * @param hierarchyRepo             全局角色继承边仓储
     * @param roleUiRepo                角色直接 UI 授权仓储
     * @param uiResourceRepo            系统 UI 资源树仓储
     * @param apiOperationRepo          受控后端 API 登记仓储
     * @param uiApiMappingRepo          UI-API 映射仓储
     * @param constraintRepo            约束规则主表仓储
     * @param constraintRoleMemberRepo  约束角色成员仓储
     * @param constraintUiMemberRepo    约束 UI 成员仓储
     * @param sessionRepo               会话主表仓储
     * @param sessionActiveRoleRepo     会话激活角色仓储
     * @param hmacSupport               三表 HMAC 验签与字段解密组件
     * @param snapshotLoader            权威关系库快照加载与 L3 协调锁组件
     * @param cacheEvictionSupport      事务提交后精确淘汰缓存辅助组件
     * @param sessionAuthzSnapshotPort  会话一致性授权快照解析端口
     * @param fieldEncryptionPort       AES-256-GCM 字段加密与盲索引端口
     * @param passwordCryptoPort        BCrypt 口令哈希与 72 字节守卫端口
     * @param constraintRuleEngine      多态 RBAC2 约束评估引擎契约
     * @param ceilingPolicy             根部门保护与操作者授权委派上界策略
     * @param compliancePolicy          全局静态约束与角色-权限约束合规策略
     * @param operatorProvider          当前请求操作者提供方
     * @param auditRecorder             显式同事务业务变更审计登记端口
     */
    public AdminGovernanceService(
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            DepartmentJpaRepository departmentRepo,
            DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo,
            UserJpaRepository userRepo,
            UserRoleJpaRepository userRoleRepo,
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            AfterCommitCacheEvictionSupport cacheEvictionSupport,
            SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            FieldEncryptionPort fieldEncryptionPort,
            PasswordCryptoPort passwordCryptoPort,
            ConstraintRuleEngine constraintRuleEngine,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.systemRepo = systemRepo;
        this.switchRepo = switchRepo;
        this.departmentRepo = departmentRepo;
        this.departmentAllowedRoleRepo = departmentAllowedRoleRepo;
        this.userRepo = userRepo;
        this.userRoleRepo = userRoleRepo;
        this.roleRepo = roleRepo;
        this.hierarchyRepo = hierarchyRepo;
        this.roleUiRepo = roleUiRepo;
        this.uiResourceRepo = uiResourceRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.uiApiMappingRepo = uiApiMappingRepo;
        this.constraintRepo = constraintRepo;
        this.constraintRoleMemberRepo = constraintRoleMemberRepo;
        this.constraintUiMemberRepo = constraintUiMemberRepo;
        this.sessionRepo = sessionRepo;
        this.sessionActiveRoleRepo = sessionActiveRoleRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
        this.cacheEvictionSupport = cacheEvictionSupport;
        this.sessionAuthzSnapshotPort = sessionAuthzSnapshotPort;
        this.fieldEncryptionPort = fieldEncryptionPort;
        this.passwordCryptoPort = passwordCryptoPort;
        this.constraintRuleEngine = constraintRuleEngine;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 读取当前已认证管理端会话的完整个人档案、可激活直接角色、只读继承角色、动态约束规则提示与权限中心界面资源树。
     *
     * <p>职责：一次性向认证后的管理端外壳提供侧边栏菜单过滤、按钮级权限提示、右上角账户下拉及动态冲突恢复所需的全部会话元数据。
     * <p>GRASP：信息专家（Information Expert）。整合已验签用户资料、当前会话快照与 {@code rbac-center} 界面目录树。
     *
     * @return 当前会话个人档案与导航权限快照
     */
    @Override
    @Transactional(readOnly = true)
    public CurrentSessionProfileResult getCurrentSessionProfile() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserEntity user = requireVerifiedUser(actor.userId());
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        SessionEntity session = sessionRepo.findById(actor.sessionId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));

        SessionActiveRolesResult activeView = snapshotLoader.assembleSessionActiveRolesView(
                session.getId(),
                session.getVersion(),
                actor.audienceSystemCode(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                snapshot.activatableDirectRoleIds(),
                snapshot.activeDirectRoleIds(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds());

        Map<Long, RoleEntity> rolesById = loadRolesMap();
        Set<Long> enabledRoleIds = rolesById.values().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();
        Set<Long> activeDirectSet = new LinkedHashSet<>(snapshot.activeDirectRoleIds());

        Map<Long, Set<String>> inheritedSources = new LinkedHashMap<>();
        if (!snapshot.conflict()) {
            for (Long directRoleId : activeDirectSet) {
                RoleEntity directRole = rolesById.get(directRoleId);
                if (directRole == null || !"ENABLED".equals(directRole.getStatus())) {
                    continue;
                }
                Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                        List.of(directRoleId), enabledRoleIds, adj);
                for (Long effId : closure) {
                    if (!activeDirectSet.contains(effId)) {
                        inheritedSources.computeIfAbsent(effId, k -> new LinkedHashSet<>()).add(directRole.getCode());
                    }
                }
            }
        }
        List<InheritedRoleItem> inheritedRoles = new ArrayList<>();
        for (Map.Entry<Long, Set<String>> entry : inheritedSources.entrySet()) {
            RoleEntity r = rolesById.get(entry.getKey());
            if (r != null) {
                inheritedRoles.add(new InheritedRoleItem(
                        r.getId(), r.getCode(), r.getName(), List.copyOf(entry.getValue())));
            }
        }

        SystemEntity centerSys = requireSystemByCode(actor.audienceSystemCode());
        Set<String> effectiveUiCodeSet = new HashSet<>(snapshot.effectiveUiCodes());
        List<SessionUiNodeItem> centerUiTree = uiResourceRepo.findBySystemIdOrderByIdAsc(centerSys.getId()).stream()
                .map(ui -> new SessionUiNodeItem(
                        ui.getId(),
                        ui.getParentId(),
                        ui.getType(),
                        ui.getCode(),
                        ui.getLabelZh(),
                        ui.getFrontendPath(),
                        ui.getStatus(),
                        effectiveUiCodeSet.contains(ui.getCode())))
                .toList();

        return new CurrentSessionProfileResult(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                hmacSupport.decryptUserName(user),
                hmacSupport.decryptUserNumberOrUsername(user),
                hmacSupport.decryptMaskedUserPhone(user),
                dept.getId(),
                dept.getCode(),
                dept.getName(),
                dept.getPath(),
                user.isMustChangePassword(),
                actor.audienceSystemCode(),
                session.getId(),
                session.getVersion(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                activeView.activatableRoles(),
                activeView.activeRoleIds(),
                List.copyOf(inheritedRoles),
                snapshot.effectiveRoleCodes(),
                activeView.dynamicConstraints(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds(),
                centerUiTree);
    }

    /**
     * 查询全部已登记业务系统及其六类约束开关状态、UI 节点数、API 操作数与约束规则数。
     *
     * <p>职责：供系统登记工作台及跨页面的系统切换下拉选择器读取最新系统元数据。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 按主键升序排列的业务系统摘要列表
     */
    @Override
    @Transactional(readOnly = true)
    public List<SystemSummaryItem> listSystems() {
        List<SystemEntity> systems = systemRepo.findAll().stream()
                .sorted(Comparator.comparing(SystemEntity::getId))
                .toList();
        List<SystemSummaryItem> items = new ArrayList<>(systems.size());
        for (SystemEntity sys : systems) {
            items.add(toSystemSummary(sys));
        }
        return List.copyOf(items);
    }

    /**
     * 新建接入业务系统，自动初始化该系统的六类默认开启 RBAC2 约束开关与顶层 {@code LOGIN} 登录入口节点（{@code ID-01}）。
     *
     * <p>职责：确保每个新接入系统从诞生起即具备完整的约束开关行与单一 {@code LOGIN} 根权限节点。
     * <p>GRASP：创建者（Creator）。同事务完成系统主表、六类开关子表与根入口节点的原子创建。
     *
     * @param command 新建业务系统命令
     * @return 新建后的系统摘要视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SYSTEM_CREATED", objectType = "SYSTEM")
    public SystemSummaryItem createSystem(CreateSystemCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        String code = requireNonBlank(command.code(), "系统编码不能为空");
        String name = requireNonBlank(command.name(), "系统中文名称不能为空");
        if (systemRepo.findByCode(code).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "业务系统编码已存在: " + code);
        }

        SystemEntity sys = new SystemEntity();
        sys.setCode(code);
        sys.setName(name);
        sys.setStatus("ENABLED");
        sys.setSystemGrantVersion(1L);
        sys = systemRepo.saveAndFlush(sys);

        for (String cat : SIX_SWITCH_CATEGORIES) {
            SystemConstraintSwitchEntity sw = new SystemConstraintSwitchEntity();
            sw.setId(new SystemConstraintSwitchEntity.IdKey(sys.getId(), cat));
            sw.setEnabled(true);
            switchRepo.save(sw);
        }
        switchRepo.flush();

        UiResourceEntity loginRoot = new UiResourceEntity();
        loginRoot.setSystemId(sys.getId());
        loginRoot.setParentId(null);
        loginRoot.setType("MENU");
        loginRoot.setCode("LOGIN");
        loginRoot.setFrontendName("LOGIN");
        loginRoot.setLabelZh("登录" + name);
        loginRoot.setFrontendPath("/login");
        loginRoot.setDescriptionZh("登录" + name + "根入口权限");
        loginRoot.setStatus("ENABLED");
        loginRoot.setProtectedCore(false);
        uiResourceRepo.saveAndFlush(loginRoot);

        cacheEvictionSupport.clearCacheAfterCommit(CACHE_SYSTEM_META);
        auditRecorder.recordMutation(
                String.valueOf(sys.getId()),
                "新建业务系统 " + code + "（" + name + "）",
                Map.of(),
                Map.of("code", code, "name", name, "status", "ENABLED"));
        return toSystemSummary(sys);
    }

    /**
     * 修改已登记业务系统的中文名称并校验乐观锁版本号。
     *
     * <p>职责：维护业务系统展示信息并在提交后清理系统元数据缓存。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param command 更新业务系统命令
     * @return 更新后的业务系统摘要视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SYSTEM_UPDATED", objectType = "SYSTEM")
    public SystemSummaryItem updateSystem(UpdateSystemCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        String name = requireNonBlank(command.name(), "系统中文名称不能为空");
        SystemEntity sys = systemRepo.findById(command.systemId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        assertExpectedVersion(sys.getVersion(), command.expectedVersion(), "业务系统版本已过期，请刷新后重试");
        String oldName = sys.getName();
        sys.setName(name);
        sys = systemRepo.saveAndFlush(sys);
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_SYSTEM_META);
        auditRecorder.recordMutation(
                String.valueOf(sys.getId()),
                "更新业务系统名称 " + sys.getCode(),
                Map.of("name", oldName),
                Map.of("name", name));
        return toSystemSummary(sys);
    }

    /**
     * 重新启用已停用的业务系统，并在启用前复核全系统静态约束合规性。
     *
     * <p>职责：防止停用期间累积的违规授权在系统恢复启用时绕过静态约束检查。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。
     *
     * @param systemId        目标系统主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 启用后的系统摘要视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "SYSTEM_ENABLED", objectType = "SYSTEM")
    public SystemSummaryItem enableSystem(long systemId, long expectedVersion) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        SystemEntity sys = systemRepo.findById(systemId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        assertExpectedVersion(sys.getVersion(), expectedVersion, "业务系统版本已过期，请刷新后重试");
        String prev = sys.getStatus();
        sys.setStatus("ENABLED");
        sys.setSystemGrantVersion(sys.getSystemGrantVersion() + 1);
        sys = systemRepo.saveAndFlush(sys);

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                snapshotLoader.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_EXISTING_VIOLATION);

        cacheEvictionSupport.clearCacheAfterCommit(CACHE_SYSTEM_META);
        auditRecorder.recordMutation(
                String.valueOf(sys.getId()),
                "启用业务系统 " + sys.getCode(),
                Map.of("status", prev),
                Map.of("status", "ENABLED"));
        return toSystemSummary(sys);
    }

    /**
     * 停用非核心业务系统（阻断该系统新登录与存量会话访问；{@code rbac-center} 自身禁止停用）。
     *
     * <p>职责：实施系统级应急关停并守护权限中心底座不被自锁。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param systemId        目标系统主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 停用后的系统摘要视图
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "SYSTEM_DISABLED", objectType = "SYSTEM")
    public SystemSummaryItem disableSystem(long systemId, long expectedVersion) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        SystemEntity sys = systemRepo.findById(systemId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "目标业务系统不存在"));
        if ("rbac-center".equals(sys.getCode())) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心（rbac-center）为核心底座系统，禁止停用");
        }
        assertExpectedVersion(sys.getVersion(), expectedVersion, "业务系统版本已过期，请刷新后重试");
        String prev = sys.getStatus();
        sys.setStatus("DISABLED");
        sys.setSystemGrantVersion(sys.getSystemGrantVersion() + 1);
        sys = systemRepo.saveAndFlush(sys);
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_SYSTEM_META);
        auditRecorder.recordMutation(
                String.valueOf(sys.getId()),
                "停用业务系统 " + sys.getCode(),
                Map.of("status", prev),
                Map.of("status", "DISABLED"));
        return toSystemSummary(sys);
    }

    /**
     * 查询指定业务系统的完整 UI 权限树（含祖先停用阻断状态与每个节点绑定的 API 摘要）及全部后端 API 操作目录。
     *
     * <p>职责：支撑权限目录与接口关联页、角色赋权页及约束规则选择器的真实树结构渲染。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param systemCode 目标业务系统唯一编码
     * @return 系统 UI 权限树与 API 操作完整目录
     */
    @Override
    @Transactional(readOnly = true)
    public SystemResourceCatalogResult getSystemResourceCatalog(String systemCode) {
        SystemEntity sys = requireSystemByCode(systemCode);
        return assembleSystemResourceCatalog(sys);
    }

    /**
     * 在指定业务系统下新建目录（{@code DIRECTORY}）、菜单（{@code MENU}）或按钮（{@code BUTTON}）节点。
     *
     * <p>职责：维护以唯一 {@code LOGIN} 为根的有向无环 UI 资源树，禁止 {@code BUTTON} 下挂载子节点及同系统重复权限码。
     * <p>GRASP：创建者（Creator）与信息专家（Information Expert）。
     *
     * @param command 新建 UI 资源节点命令
     * @return 新建后的 UI 资源目录项
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "UI_RESOURCE_CREATED", objectType = "UI_RESOURCE")
    public UiResourceCatalogItem createUiResource(CreateUiResourceCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        SystemEntity sys = requireSystemByCode(command.systemCode());
        String type = normalizeEnumValue(command.type(), ALLOWED_UI_TYPES, "UI 节点类型必须为 DIRECTORY、MENU 或 BUTTON");
        String code = requireNonBlank(command.code(), "UI 权限编码不能为空");
        String labelZh = requireNonBlank(command.labelZh(), "UI 中文名称不能为空");
        if (uiResourceRepo.findBySystemIdAndCode(sys.getId(), code).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "同系统下 UI 权限编码已存在: " + code);
        }

        List<UiResourceEntity> existingNodes = uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId());
        validateParentForUiNode(sys.getId(), null, command.parentId(), type, code, existingNodes);

        UiResourceEntity entity = new UiResourceEntity();
        entity.setSystemId(sys.getId());
        entity.setParentId(command.parentId());
        entity.setType(type);
        entity.setCode(code);
        entity.setFrontendName(blankToDefault(command.frontendName(), code));
        entity.setLabelZh(labelZh);
        entity.setFrontendPath(trimToNull(command.frontendPath()));
        entity.setDescriptionZh(blankToDefault(command.descriptionZh(), labelZh));
        entity.setStatus("ENABLED");
        entity.setProtectedCore(false);
        entity = uiResourceRepo.saveAndFlush(entity);

        systemRepo.incrementSystemGrantVersion(sys.getId());
        auditRecorder.recordMutation(
                String.valueOf(entity.getId()),
                "新建 UI 权限节点 " + sys.getCode() + ":" + code,
                Map.of(),
                Map.of("systemCode", sys.getCode(), "code", code, "type", type, "labelZh", labelZh));
        return findUiCatalogItemOrThrow(sys, entity.getId());
    }

    /**
     * 更新现有 UI 权限树节点的父节点、节点类型或展示文案，阻断树环路与已赋权节点降级为不可授权 {@code DIRECTORY}。
     *
     * <p>职责：保障 UI 权限树的单根无环不变式与角色赋权表引用一致性。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param command 更新 UI 资源节点命令
     * @return 更新后的 UI 资源目录项
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "UI_RESOURCE_UPDATED", objectType = "UI_RESOURCE")
    public UiResourceCatalogItem updateUiResource(UpdateUiResourceCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        UiResourceEntity entity = uiResourceRepo.findById(command.resourceId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        assertExpectedVersion(entity.getVersion(), command.expectedVersion(), "UI 权限节点已被并发修改，请刷新重试");
        SystemEntity sys = systemRepo.findById(entity.getSystemId()).orElseThrow();

        String type = normalizeEnumValue(command.type(), ALLOWED_UI_TYPES, "UI 节点类型必须为 DIRECTORY、MENU 或 BUTTON");
        String labelZh = requireNonBlank(command.labelZh(), "UI 中文名称不能为空");
        if ("LOGIN".equals(entity.getCode()) && (command.parentId() != null || !"MENU".equals(type))) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "顶层 LOGIN 根节点必须保持无父节点的 MENU 类型");
        }
        if ("DIRECTORY".equals(type) && !"DIRECTORY".equals(entity.getType())) {
            if (roleUiRepo.existsByIdUiResourceId(entity.getId()) || constraintUiMemberRepo.existsByIdUiResourceId(entity.getId())) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "该节点已被角色授权或约束规则引用，不能改为仅作分组的 DIRECTORY");
            }
            boolean hasApi = uiApiMappingRepo.findByIdSystemId(sys.getId()).stream()
                    .anyMatch(m -> Objects.equals(m.getId().getUiResourceId(), entity.getId()));
            if (hasApi) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "该节点已绑定后端 API 操作，不能改为不可授权的 DIRECTORY");
            }
        }

        List<UiResourceEntity> existingNodes = uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId());
        if ("BUTTON".equals(type)) {
            boolean hasChildren = existingNodes.stream().anyMatch(n -> Objects.equals(n.getParentId(), entity.getId()));
            if (hasChildren) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "存在下级子节点的资源不能改为叶级 BUTTON 类型");
            }
        }
        validateParentForUiNode(sys.getId(), entity.getId(), command.parentId(), type, entity.getCode(), existingNodes);

        String oldLabel = entity.getLabelZh();
        entity.setParentId(command.parentId());
        entity.setType(type);
        entity.setFrontendName(blankToDefault(command.frontendName(), entity.getCode()));
        entity.setLabelZh(labelZh);
        entity.setFrontendPath(trimToNull(command.frontendPath()));
        entity.setDescriptionZh(blankToDefault(command.descriptionZh(), labelZh));
        uiResourceRepo.saveAndFlush(entity);

        systemRepo.incrementSystemGrantVersion(sys.getId());
        auditRecorder.recordMutation(
                String.valueOf(entity.getId()),
                "更新 UI 权限节点 " + sys.getCode() + ":" + entity.getCode(),
                Map.of("labelZh", oldLabel),
                Map.of("labelZh", labelZh, "type", type));
        return findUiCatalogItemOrThrow(sys, entity.getId());
    }

    /**
     * 启用已停用的 UI 权限树节点，并在提交前复核静态角色-权限约束合规性。
     *
     * <p>职责：恢复节点生效传导的同时确保不会激活潜伏的角色-权限互斥或基数超限冲突。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param resourceId      目标 UI 节点主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 启用后的 UI 资源目录项
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "UI_RESOURCE_ENABLED", objectType = "UI_RESOURCE")
    public UiResourceCatalogItem enableUiResource(long resourceId, long expectedVersion) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        UiResourceEntity entity = uiResourceRepo.findById(resourceId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        assertExpectedVersion(entity.getVersion(), expectedVersion, "UI 权限节点版本已过期，请刷新重试");
        SystemEntity sys = systemRepo.findById(entity.getSystemId()).orElseThrow();

        entity.setStatus("ENABLED");
        uiResourceRepo.saveAndFlush(entity);
        systemRepo.incrementSystemGrantVersion(sys.getId());

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                snapshotLoader.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION);

        auditRecorder.recordMutation(
                String.valueOf(entity.getId()),
                "启用 UI 权限节点 " + sys.getCode() + ":" + entity.getCode(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED"));
        return findUiCatalogItemOrThrow(sys, entity.getId());
    }

    /**
     * 停用现有 UI 权限树节点，级联阻断其下级子树生效并校验核心保护与最后可操作超级管理员底线。
     *
     * <p>职责：实施节点级停用截断并阻断剥夺权限中心自举核心节点的误操作。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param resourceId      目标 UI 节点主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 停用后的 UI 资源目录项
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "UI_RESOURCE_DISABLED", objectType = "UI_RESOURCE")
    public UiResourceCatalogItem disableUiResource(long resourceId, long expectedVersion) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        UiResourceEntity entity = uiResourceRepo.findById(resourceId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        if (entity.isProtectedCore()) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心核心自举界面节点禁止停用: " + entity.getCode());
        }
        assertExpectedVersion(entity.getVersion(), expectedVersion, "UI 权限节点版本已过期，请刷新重试");
        SystemEntity sys = systemRepo.findById(entity.getSystemId()).orElseThrow();

        entity.setStatus("DISABLED");
        uiResourceRepo.saveAndFlush(entity);
        systemRepo.incrementSystemGrantVersion(sys.getId());

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                snapshotLoader.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);

        auditRecorder.recordMutation(
                String.valueOf(entity.getId()),
                "停用 UI 权限节点 " + sys.getCode() + ":" + entity.getCode(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED"));
        return findUiCatalogItemOrThrow(sys, entity.getId());
    }

    /**
     * 物理删除已处于停用态、无子节点、无角色直接授权与约束引用的非核心 UI 权限节点。
     *
     * <p>职责：清理废弃叶权限节点并确保不使任何启用态 {@code PROTECTED} 接口沦为孤立无映射接口。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param resourceId 待删除 UI 节点主键 ID
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "UI_RESOURCE_DELETED", objectType = "UI_RESOURCE")
    public void deleteUiResource(long resourceId) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        UiResourceEntity entity = uiResourceRepo.findById(resourceId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        if (entity.isProtectedCore() || "LOGIN".equals(entity.getCode())) {
            throw new BusinessException(BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "核心或 LOGIN 根权限节点禁止删除");
        }
        if (!"DISABLED".equals(entity.getStatus())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "请先停用该 UI 权限节点后再执行删除");
        }
        boolean hasChildren = uiResourceRepo.findBySystemIdOrderByIdAsc(entity.getSystemId()).stream()
                .anyMatch(n -> Objects.equals(n.getParentId(), entity.getId()));
        if (hasChildren) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该节点下仍存在下级子节点，无法直接删除");
        }
        if (roleUiRepo.existsByIdUiResourceId(resourceId) || constraintUiMemberRepo.existsByIdUiResourceId(resourceId)) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该节点仍被角色授权或约束规则引用，请先解除引用");
        }

        uiApiMappingRepo.deleteBySystemIdAndUiResourceId(entity.getSystemId(), resourceId);
        assertAllEnabledProtectedApisHaveGrantableBinding(entity.getSystemId());
        uiResourceRepo.delete(entity);
        uiResourceRepo.flush();
        systemRepo.incrementSystemGrantVersion(entity.getSystemId());

        auditRecorder.recordMutation(
                String.valueOf(resourceId),
                "删除已停用 UI 权限节点 " + entity.getCode(),
                Map.of("code", entity.getCode(), "status", "DISABLED"),
                Map.of());
    }

    /**
     * 整组替换单个可授权 UI 节点（{@code MENU} 或 {@code BUTTON}）关联的同系统受保护 API 操作集合。
     *
     * <p>职责：从权限目录节点视角直接维护接口绑定，并确保解绑后没有任何启用态 {@code PROTECTED} 接口失去全部可授权节点。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param resourceId      目标 UI 节点主键 ID
     * @param apiOperationIds 拟绑定的同系统受保护 API 主键集合
     * @return 更新后的 UI 资源目录项
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "UI_API_MAPPING_REPLACED", objectType = "UI_API_MAPPING")
    public UiResourceCatalogItem replaceUiResourceApiMappings(long resourceId, Set<Long> apiOperationIds) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        UiResourceEntity ui = uiResourceRepo.findById(resourceId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标 UI 权限节点不存在"));
        if ("DIRECTORY".equals(ui.getType())) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "目录（DIRECTORY）仅作分组容器，禁止直接绑定后端 API");
        }
        SystemEntity sys = systemRepo.findById(ui.getSystemId()).orElseThrow();
        Map<Long, ApiOperationEntity> systemApis = apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId()).stream()
                .collect(Collectors.toMap(ApiOperationEntity::getId, a -> a));

        Set<Long> targetApiIds = apiOperationIds == null ? Set.of() : new TreeSet<>(apiOperationIds);
        for (Long apiId : targetApiIds) {
            ApiOperationEntity api = systemApis.get(apiId);
            if (api == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "后端 API 不存在或不属于同一业务系统: " + apiId);
            }
            if (!"PROTECTED".equals(api.getAccessPolicy())) {
                throw new BusinessException(
                        BusinessErrorCode.INVALID_ARGUMENT,
                        "公开或仅需登录（" + api.getAccessPolicy() + "）的接口不适用界面权限映射: " + api.getOperationId());
            }
        }

        uiApiMappingRepo.deleteBySystemIdAndUiResourceId(sys.getId(), ui.getId());
        for (Long apiId : targetApiIds) {
            uiApiMappingRepo.save(new UiApiMappingEntity(sys.getId(), ui.getId(), apiId));
        }
        uiApiMappingRepo.flush();

        assertAllEnabledProtectedApisHaveGrantableBinding(sys.getId());
        systemRepo.incrementSystemGrantVersion(sys.getId());

        auditRecorder.recordMutation(
                String.valueOf(ui.getId()),
                "更新界面节点接口绑定 " + sys.getCode() + ":" + ui.getCode(),
                Map.of(),
                Map.of("uiCode", ui.getCode(), "boundApiCount", targetApiIds.size()));
        return findUiCatalogItemOrThrow(sys, ui.getId());
    }

    /**
     * 在同一业务流程与事务内登记后端 API 操作并校验、写入同系统可授权界面节点映射（{@code RES-02}）。
     *
     * <p>职责：强制落实“启用态 {@code PROTECTED} 接口必须至少关联一个同系统 {@code MENU}/{@code BUTTON}，公开与仅认证接口不建立映射”的不变式。
     * <p>GRASP：创建者（Creator）与信息专家（Information Expert）。
     *
     * @param command 新建后端 API 与绑定命令
     * @return 新建后的 API 操作目录项
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "API_OPERATION_CREATED", objectType = "API_OPERATION")
    public ApiOperationCatalogItem createApiOperation(CreateApiOperationCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        SystemEntity sys = requireSystemByCode(command.systemCode());
        String operationId = requireNonBlank(command.operationId(), "接口 operationId 不能为空");
        String method = normalizeEnumValue(command.method(), ALLOWED_HTTP_METHODS, "HTTP 方法必须为 GET/POST/PUT/PATCH/DELETE");
        String pathTemplate = normalizePathTemplate(command.pathTemplate());
        String policy = normalizeEnumValue(
                command.accessPolicy(), ALLOWED_ACCESS_POLICIES, "访问策略必须为 PUBLIC、AUTHENTICATED 或 PROTECTED");
        boolean enabled = command.initialState() == null || command.initialState() == ApiInitialState.ENABLED;

        if (apiOperationRepo.findBySystemIdAndOperationId(sys.getId(), operationId).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "同系统下 operationId 已存在: " + operationId);
        }
        assertUniqueMethodAndPathInSystem(sys.getId(), null, method, pathTemplate);

        Set<Long> uiIds = command.boundUiResourceIds() == null ? Set.of() : new TreeSet<>(command.boundUiResourceIds());
        validateApiUiBindings(sys.getId(), policy, enabled, uiIds);

        ApiOperationEntity api = new ApiOperationEntity();
        api.setSystemId(sys.getId());
        api.setOperationId(operationId);
        api.setMethod(method);
        api.setPathTemplate(pathTemplate);
        api.setAccessPolicy(policy);
        api.setEnabled(enabled);
        api.setProtectedCore(false);
        api = apiOperationRepo.saveAndFlush(api);

        for (Long uiId : uiIds) {
            uiApiMappingRepo.save(new UiApiMappingEntity(sys.getId(), uiId, api.getId()));
        }
        uiApiMappingRepo.flush();
        systemRepo.incrementSystemGrantVersion(sys.getId());

        auditRecorder.recordMutation(
                String.valueOf(api.getId()),
                "登记后端接口 " + sys.getCode() + ":" + operationId,
                Map.of(),
                Map.of("operationId", operationId, "method", method, "pathTemplate", pathTemplate, "accessPolicy", policy));
        return findApiCatalogItemOrThrow(sys, api.getId());
    }

    /**
     * 在同一事务内更新后端 API 操作的方法、路径模板、访问策略及关联的界面权限节点集合。
     *
     * <p>职责：当访问策略在 {@code PROTECTED} 与 {@code PUBLIC}/{@code AUTHENTICATED} 间切换时，原子同步并核验映射完整性。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param command 更新后端 API 与绑定命令
     * @return 更新后的 API 操作目录项
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "API_OPERATION_UPDATED", objectType = "API_OPERATION")
    public ApiOperationCatalogItem updateApiOperation(UpdateApiOperationCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ApiOperationEntity api = apiOperationRepo.findById(command.apiId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标后端 API 操作不存在"));
        assertExpectedVersion(api.getVersion(), command.expectedVersion(), "后端 API 版本已过期，请刷新重试");
        SystemEntity sys = systemRepo.findById(api.getSystemId()).orElseThrow();

        String method = normalizeEnumValue(command.method(), ALLOWED_HTTP_METHODS, "HTTP 方法必须为 GET/POST/PUT/PATCH/DELETE");
        String pathTemplate = normalizePathTemplate(command.pathTemplate());
        String policy = normalizeEnumValue(
                command.accessPolicy(), ALLOWED_ACCESS_POLICIES, "访问策略必须为 PUBLIC、AUTHENTICATED 或 PROTECTED");
        if (api.isProtectedCore() && (!method.equals(api.getMethod()) || !pathTemplate.equals(api.getPathTemplate()))) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心核心自举接口禁止修改方法或路由模板");
        }
        assertUniqueMethodAndPathInSystem(sys.getId(), api.getId(), method, pathTemplate);

        Set<Long> uiIds = command.boundUiResourceIds() == null ? Set.of() : new TreeSet<>(command.boundUiResourceIds());
        validateApiUiBindings(sys.getId(), policy, api.isEnabled(), uiIds);

        api.setMethod(method);
        api.setPathTemplate(pathTemplate);
        api.setAccessPolicy(policy);
        apiOperationRepo.saveAndFlush(api);

        uiApiMappingRepo.deleteBySystemIdAndApiOperationId(sys.getId(), api.getId());
        for (Long uiId : uiIds) {
            uiApiMappingRepo.save(new UiApiMappingEntity(sys.getId(), uiId, api.getId()));
        }
        uiApiMappingRepo.flush();
        systemRepo.incrementSystemGrantVersion(sys.getId());

        auditRecorder.recordMutation(
                String.valueOf(api.getId()),
                "更新后端接口与节点绑定 " + sys.getCode() + ":" + api.getOperationId(),
                Map.of(),
                Map.of("operationId", api.getOperationId(), "accessPolicy", policy, "boundUiCount", uiIds.size()));
        return findApiCatalogItemOrThrow(sys, api.getId());
    }

    /**
     * 启用已停用的后端 API 操作；若访问策略为 {@code PROTECTED}，强制要求已关联至少一个同系统可授权界面节点。
     *
     * <p>职责：杜绝启用无界面归属的“幽灵受保护接口”。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param apiId           后端 API 主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 启用后的 API 操作目录项
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "API_OPERATION_ENABLED", objectType = "API_OPERATION")
    public ApiOperationCatalogItem enableApiOperation(long apiId, long expectedVersion) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ApiOperationEntity api = apiOperationRepo.findById(apiId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标后端 API 操作不存在"));
        assertExpectedVersion(api.getVersion(), expectedVersion, "后端 API 版本已过期，请刷新重试");
        SystemEntity sys = systemRepo.findById(api.getSystemId()).orElseThrow();

        Set<Long> boundUiIds = uiApiMappingRepo.findByIdSystemId(sys.getId()).stream()
                .filter(m -> Objects.equals(m.getId().getApiOperationId(), api.getId()))
                .map(m -> m.getId().getUiResourceId())
                .collect(Collectors.toCollection(TreeSet::new));
        validateApiUiBindings(sys.getId(), api.getAccessPolicy(), true, boundUiIds);

        api.setEnabled(true);
        apiOperationRepo.saveAndFlush(api);
        systemRepo.incrementSystemGrantVersion(sys.getId());

        auditRecorder.recordMutation(
                String.valueOf(api.getId()),
                "启用后端接口 " + sys.getCode() + ":" + api.getOperationId(),
                Map.of("enabled", false),
                Map.of("enabled", true));
        return findApiCatalogItemOrThrow(sys, api.getId());
    }

    /**
     * 停用后端 API 操作（停用后路由守门层按默认拒绝策略立即阻断调用；核心自举接口禁止停用）。
     *
     * <p>职责：提供接口级紧急熔断关停能力。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param apiId           后端 API 主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 停用后的 API 操作目录项
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "API_OPERATION_DISABLED", objectType = "API_OPERATION")
    public ApiOperationCatalogItem disableApiOperation(long apiId, long expectedVersion) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ApiOperationEntity api = apiOperationRepo.findById(apiId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标后端 API 操作不存在"));
        if (api.isProtectedCore()) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心核心自举接口禁止停用: " + api.getOperationId());
        }
        assertExpectedVersion(api.getVersion(), expectedVersion, "后端 API 版本已过期，请刷新重试");
        SystemEntity sys = systemRepo.findById(api.getSystemId()).orElseThrow();

        api.setEnabled(false);
        apiOperationRepo.saveAndFlush(api);
        systemRepo.incrementSystemGrantVersion(sys.getId());

        auditRecorder.recordMutation(
                String.valueOf(api.getId()),
                "停用后端接口 " + sys.getCode() + ":" + api.getOperationId(),
                Map.of("enabled", true),
                Map.of("enabled", false));
        return findApiCatalogItemOrThrow(sys, api.getId());
    }

    /**
     * 物理删除已停用且非核心保护的后端 API 操作登记及其 {@code UI <-> API} 映射记录。
     *
     * <p>职责：安全下线废弃 API 路由定义。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param apiId 待删除后端 API 主键 ID
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "API_OPERATION_DELETED", objectType = "API_OPERATION")
    public void deleteApiOperation(long apiId) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        ApiOperationEntity api = apiOperationRepo.findById(apiId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "目标后端 API 操作不存在"));
        if (api.isProtectedCore()) {
            throw new BusinessException(BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "权限中心核心自举接口禁止删除");
        }
        if (api.isEnabled()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "请先停用该后端接口后再执行删除");
        }
        uiApiMappingRepo.deleteBySystemIdAndApiOperationId(api.getSystemId(), api.getId());
        apiOperationRepo.delete(api);
        apiOperationRepo.flush();
        systemRepo.incrementSystemGrantVersion(api.getSystemId());

        auditRecorder.recordMutation(
                String.valueOf(apiId),
                "删除已停用后端接口 " + api.getOperationId(),
                Map.of("operationId", api.getOperationId()),
                Map.of());
    }

    /**
     * 只读预演系统资源与接口清单导入，输出新增/更新/保留的节点与逐条冲突诊断（零数据库写副作用）。
     *
     * <p>职责：支撑前端“清单导入前先预览增改删与冲突原因，确认后再提交”的安全交互流程。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param command 系统资源清单命令
     * @return 清单差异与冲突核验预览结果
     */
    @Override
    @Transactional(readOnly = true)
    public ManifestPreviewResult previewSystemManifest(SystemManifestCommand command) {
        SystemEntity sys = requireSystemByCode(command.systemCode());
        return evaluateManifestPlan(sys, command);
    }

    /**
     * 在单事务内原子同步业务系统的 UI 权限树、后端 API 登记与 {@code UI <-> API} 映射清单；任一条目冲突时整笔回滚并指明具体错误条目。
     *
     * <p>职责：落实 {@code RES-01}/{@code RES-02} 清单批量幂等同步与零部分写入保证。
     * <p>GRASP：控制器/用例协调者（Controller）与信息专家（Information Expert）。
     *
     * @param command 系统资源清单同步命令
     * @return 同步完成后的系统完整资源目录
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "SYSTEM_MANIFEST_SYNCED", objectType = "SYSTEM_MANIFEST")
    public SystemResourceCatalogResult syncSystemManifest(SystemManifestCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        SystemEntity sys = requireSystemByCode(command.systemCode());
        ManifestPreviewResult preview = evaluateManifestPlan(sys, command);
        if (!preview.valid()) {
            ManifestValidationIssue first = preview.issues().get(0);
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT,
                    "清单校验未通过 [" + first.itemType() + " " + first.identifier() + "]: " + first.reasonZh(),
                    Map.of("issues", preview.issues()));
        }

        List<ManifestUiItem> uiList = command.uiResources() == null ? List.of() : command.uiResources();
        List<ManifestApiItem> apiList = command.apiOperations() == null ? List.of() : command.apiOperations();

        Map<String, UiResourceEntity> uiByCode = uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId()).stream()
                .collect(Collectors.toMap(UiResourceEntity::getCode, u -> u, (a, b) -> a, LinkedHashMap::new));

        List<ManifestUiItem> orderedUi = topologicalOrderManifestUi(uiList, uiByCode.keySet());
        for (ManifestUiItem item : orderedUi) {
            String code = item.code().trim();
            UiResourceEntity entity = uiByCode.get(code);
            if (entity == null) {
                entity = new UiResourceEntity();
                entity.setSystemId(sys.getId());
                entity.setCode(code);
                entity.setProtectedCore(false);
            }
            Long parentId = (item.parentCode() == null || item.parentCode().isBlank())
                    ? null
                    : uiByCode.get(item.parentCode().trim()).getId();
            String type = item.type().trim().toUpperCase(Locale.ROOT);
            String labelZh = item.labelZh().trim();
            String status = (item.status() == null || item.status().isBlank())
                    ? "ENABLED"
                    : item.status().trim().toUpperCase(Locale.ROOT);
            if (entity.isProtectedCore() && "DISABLED".equals(status)) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "清单不能停用核心自举节点: " + code);
            }
            entity.setParentId(parentId);
            entity.setType(type);
            entity.setLabelZh(labelZh);
            entity.setFrontendName(blankToDefault(item.frontendName(), code));
            entity.setFrontendPath(trimToNull(item.frontendPath()));
            entity.setDescriptionZh(blankToDefault(item.descriptionZh(), labelZh));
            entity.setStatus(status);
            entity = uiResourceRepo.saveAndFlush(entity);
            uiByCode.put(code, entity);
        }

        Map<String, ApiOperationEntity> apiByOpId = apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId()).stream()
                .collect(Collectors.toMap(ApiOperationEntity::getOperationId, a -> a, (a, b) -> a, LinkedHashMap::new));

        for (ManifestApiItem item : apiList) {
            String opId = item.operationId().trim();
            ApiOperationEntity api = apiByOpId.get(opId);
            if (api == null) {
                api = new ApiOperationEntity();
                api.setSystemId(sys.getId());
                api.setOperationId(opId);
                api.setProtectedCore(false);
            }
            boolean enabled = item.status() == null || item.status().isBlank()
                    || "ENABLED".equalsIgnoreCase(item.status().trim());
            if (api.isProtectedCore() && !enabled) {
                throw new BusinessException(
                        BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "清单不能停用核心自举接口: " + opId);
            }
            api.setMethod(item.method().trim().toUpperCase(Locale.ROOT));
            api.setPathTemplate(normalizePathTemplate(item.pathTemplate()));
            api.setAccessPolicy(item.accessPolicy().trim().toUpperCase(Locale.ROOT));
            api.setEnabled(enabled);
            api = apiOperationRepo.saveAndFlush(api);
            apiByOpId.put(opId, api);

            uiApiMappingRepo.deleteBySystemIdAndApiOperationId(sys.getId(), api.getId());
            if (item.boundUiCodes() != null) {
                Set<String> distinctCodes = item.boundUiCodes().stream()
                        .filter(c -> c != null && !c.isBlank())
                        .map(String::trim)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                for (String uiCode : distinctCodes) {
                    UiResourceEntity boundUi = uiByCode.get(uiCode);
                    uiApiMappingRepo.save(new UiApiMappingEntity(sys.getId(), boundUi.getId(), api.getId()));
                }
            }
            uiApiMappingRepo.flush();
        }

        assertAllEnabledProtectedApisHaveGrantableBinding(sys.getId());
        systemRepo.incrementSystemGrantVersion(sys.getId());
        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                snapshotLoader.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.ROLE_PERMISSION_EXISTING_VIOLATION);

        cacheEvictionSupport.clearCacheAfterCommit(CACHE_SYSTEM_META);
        auditRecorder.recordMutation(
                sys.getCode(),
                "原子同步业务系统资源清单 " + sys.getCode(),
                Map.of(),
                Map.of(
                        "addedUi", preview.addedUiCodes().size(),
                        "updatedUi", preview.updatedUiCodes().size(),
                        "addedApi", preview.addedApiOperationIds().size(),
                        "updatedApi", preview.updatedApiOperationIds().size()));
        return assembleSystemResourceCatalog(systemRepo.findById(sys.getId()).orElseThrow());
    }

    /**
     * 查询单根组织部门树、各节点子部门/成员统计、当前操作者管辖子树标记以及各部门准入角色白名单。
     *
     * <p>职责：支撑部门管理与用户归属部门树筛选组件的层级渲染。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 单根部门树节点列表
     */
    @Override
    @Transactional(readOnly = true)
    public List<DepartmentTreeNodeItem> getDepartmentTree() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        return buildAllDepartmentTreeItems(actor);
    }

    /**
     * 在管辖子树内处于启用状态的父部门下新建子部门，并写入物化路径 {@code parentPath + id + "/"}（{@code ORG-01}）。
     *
     * <p>职责：维护单根物化路径树不变式并在提交后清理外部部门目录缓存。
     * <p>GRASP：创建者（Creator）。
     *
     * @param command 新建子部门命令
     * @return 新建后的部门树节点视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_CREATED", objectType = "DEPARTMENT")
    public DepartmentTreeNodeItem createDepartment(CreateDepartmentCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String code = requireNonBlank(command.code(), "部门编码不能为空");
        String name = requireNonBlank(command.name(), "部门名称不能为空");
        DepartmentEntity parent = departmentRepo.findById(command.parentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "父部门不存在"));
        assertDepartmentInOperatorSubtree(actor, parent);
        if (!"ENABLED".equals(parent.getStatus())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "父部门处于停用状态，禁止在其下新建子部门");
        }
        if (departmentRepo.findByCode(code).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "部门编码已存在: " + code);
        }

        DepartmentEntity dept = new DepartmentEntity();
        dept.setParentId(parent.getId());
        dept.setCode(code);
        dept.setName(name);
        dept.setStatus("ENABLED");
        dept.setPath(parent.getPath());
        dept = departmentRepo.saveAndFlush(dept);
        dept.setPath(parent.getPath() + dept.getId() + "/");
        dept = departmentRepo.saveAndFlush(dept);

        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_PAGE);
        auditRecorder.recordMutation(
                String.valueOf(dept.getId()),
                "新建部门 " + code + "（" + name + "）",
                Map.of(),
                Map.of("code", code, "name", name, "parentId", parent.getId(), "path", dept.getPath()));
        long targetId = dept.getId();
        return buildAllDepartmentTreeItems(actor).stream()
                .filter(d -> d.id() == targetId)
                .findFirst()
                .orElseThrow();
    }

    /**
     * 修改管辖子树内指定部门的中文名称并核对乐观锁版本号。
     *
     * <p>职责：更新部门展示名称并同步清理外部部门与人员目录缓存。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param command 修改部门名称命令
     * @return 更新后的部门树节点视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_UPDATED", objectType = "DEPARTMENT")
    public DepartmentTreeNodeItem updateDepartment(UpdateDepartmentCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String name = requireNonBlank(command.name(), "部门名称不能为空");
        DepartmentEntity dept = departmentRepo.findById(command.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(dept.getVersion(), command.expectedVersion(), "部门版本已过期，请刷新重试");

        String oldName = dept.getName();
        dept.setName(name);
        departmentRepo.saveAndFlush(dept);

        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_PAGE);
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(dept.getId()),
                "修改部门名称 " + dept.getCode(),
                Map.of("name", oldName),
                Map.of("name", name));
        return buildAllDepartmentTreeItems(actor).stream()
                .filter(d -> d.id() == dept.getId())
                .findFirst()
                .orElseThrow();
    }

    /**
     * 恢复已停用子部门为启用态（要求其直接父部门必须处于启用态，{@code ORG-02}）。
     *
     * <p>职责：自顶向下校验部门树启用连续性。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param departmentId    目标部门主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 启用后的部门树节点视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_ENABLED", objectType = "DEPARTMENT")
    public DepartmentTreeNodeItem enableDepartment(long departmentId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        DepartmentEntity dept = departmentRepo.findById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(dept.getVersion(), expectedVersion, "部门版本已过期，请刷新重试");
        if (dept.getParentId() != null) {
            DepartmentEntity parent = departmentRepo.findById(dept.getParentId())
                    .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "上级父部门不存在"));
            if (!"ENABLED".equals(parent.getStatus())) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "上级父部门仍处于停用状态，请先启用父部门");
            }
        }
        dept.setStatus("ENABLED");
        departmentRepo.saveAndFlush(dept);
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_PAGE);
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(dept.getId()),
                "启用部门 " + dept.getCode(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED"));
        return buildAllDepartmentTreeItems(actor).stream()
                .filter(d -> d.id() == dept.getId())
                .findFirst()
                .orElseThrow();
    }

    /**
     * 停用管辖子树内无启用子部门的叶部门（根部门或仍含启用子部门的父部门禁止直接停用，{@code ORG-02}）。
     *
     * <p>职责：自底向上执行叶部门停用并在外部选人目录中即时隐藏该部门。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param departmentId    目标部门主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 停用后的部门树节点视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_DISABLED", objectType = "DEPARTMENT")
    public DepartmentTreeNodeItem disableDepartment(long departmentId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        DepartmentEntity dept = departmentRepo.findById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        if (dept.getParentId() == null || "/1/".equals(dept.getPath())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "根部门禁止停用");
        }
        assertExpectedVersion(dept.getVersion(), expectedVersion, "部门版本已过期，请刷新重试");
        if (!departmentRepo.findParentIdsHavingEnabledChildren(List.of(dept.getId())).isEmpty()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该部门仍存在启用态下级子部门，须先自底向上停用子部门");
        }
        dept.setStatus("DISABLED");
        departmentRepo.saveAndFlush(dept);
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_PAGE);
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(dept.getId()),
                "停用叶部门 " + dept.getCode(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED"));
        return buildAllDepartmentTreeItems(actor).stream()
                .filter(d -> d.id() == dept.getId())
                .findFirst()
                .orElseThrow();
    }

    /**
     * 物理删除已停用、无任何子部门且无任何现存或历史逻辑删除用户的空叶部门（{@code ORG-03}）。
     *
     * <p>职责：守护历史审计与组织归属完整性，仅允许清理完全空置的停用叶部门。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param departmentId 待删除部门主键 ID
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_DELETED", objectType = "DEPARTMENT")
    public void deleteDepartment(long departmentId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        DepartmentEntity dept = departmentRepo.findById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        if (dept.getParentId() == null || "/1/".equals(dept.getPath())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "根部门禁止删除");
        }
        if (!"DISABLED".equals(dept.getStatus())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "请先停用该叶部门后再执行删除");
        }
        boolean hasAnyChild = departmentRepo.findAll().stream()
                .anyMatch(d -> Objects.equals(d.getParentId(), dept.getId()));
        if (hasAnyChild) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该部门仍存在下级子部门，禁止删除");
        }
        if (userRepo.existsByDepartmentId(departmentId)) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该部门下存在现存或历史逻辑删除用户记录，禁止物理删除");
        }

        departmentAllowedRoleRepo.deleteByDepartmentId(departmentId);
        departmentRepo.delete(dept);
        departmentRepo.flush();
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_PAGE);

        auditRecorder.recordMutation(
                String.valueOf(departmentId),
                "物理删除已停用空叶部门 " + dept.getCode(),
                Map.of("code", dept.getCode(), "name", dept.getName()),
                Map.of());
    }

    /**
     * 只读预览更新指定部门准入角色白名单将新增与移除的角色及将被联动回收直接角色指派的本部门成员明细（{@code ORG-04}）。
     *
     * <p>职责：在管理员保存部门角色准入变更前，清晰提示将被回收角色的受影响用户清单，避免盲目收缩白名单。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param departmentId 目标部门主键 ID
     * @param roleIds      拟保留的准入角色 ID 集合
     * @return 准入角色变更影响预览结果
     */
    @Override
    @Transactional(readOnly = true)
    public DepartmentAllowedRolesPreviewResult previewDepartmentAllowedRoles(long departmentId, Set<Long> roleIds) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        DepartmentEntity dept = departmentRepo.findById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        return computeAllowedRolesPreview(dept, roleIds == null ? Set.of() : new TreeSet<>(roleIds));
    }

    /**
     * 整组替换指定部门的准入角色白名单，并在同一事务内联动回收被移出白名单的角色指派、重签用户行并复核静态约束与超管底线（{@code ORG-04}）。
     *
     * <p>职责：确保部门角色白名单收缩与成员角色回收严格保持原子一致。
     * <p>GRASP：控制器/用例协调者（Controller）与信息专家（Information Expert）。
     *
     * @param departmentId 目标部门主键 ID
     * @param roleIds      拟生效的部门准入角色 ID 集合
     * @return 更新后的部门树节点视图
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "DEPARTMENT_ALLOWED_ROLES_REPLACED", objectType = "DEPARTMENT_ALLOWED_ROLE")
    public DepartmentTreeNodeItem replaceDepartmentAllowedRoles(long departmentId, Set<Long> roleIds) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        DepartmentEntity dept = departmentRepo.findById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);

        Set<Long> requested = roleIds == null ? Set.of() : new TreeSet<>(roleIds);
        Map<Long, RoleEntity> rolesById = loadRolesMap();
        Set<Long> currentAllowed = departmentAllowedRoleRepo.findByDepartmentId(departmentId).stream()
                .map(DepartmentAllowedRoleEntity::getRoleId)
                .collect(Collectors.toCollection(TreeSet::new));

        Set<Long> newlyAdded = new LinkedHashSet<>(requested);
        newlyAdded.removeAll(currentAllowed);
        for (Long rid : requested) {
            RoleEntity role = rolesById.get(rid);
            if (role == null) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "准入角色不存在: " + rid);
            }
            if (newlyAdded.contains(rid)) {
                assertRoleWithinOperatorCeiling(actor, role);
            }
        }

        Set<Long> removedRoles = new LinkedHashSet<>(currentAllowed);
        removedRoles.removeAll(requested);

        departmentAllowedRoleRepo.deleteByDepartmentId(departmentId);
        for (Long rid : requested) {
            DepartmentAllowedRoleEntity allow = new DepartmentAllowedRoleEntity();
            allow.setDepartmentId(departmentId);
            allow.setRoleId(rid);
            departmentAllowedRoleRepo.save(allow);
        }
        departmentAllowedRoleRepo.flush();

        int affectedUsers = 0;
        if (!removedRoles.isEmpty()) {
            for (UserEntity member : userRepo.findByDepartmentIdAndStatusNot(departmentId, "DELETED")) {
                hmacSupport.verifyUserIntegrity(member);
                List<UserRoleEntity> direct = hmacSupport.loadVerifiedUserRoles(member.getId());
                boolean hadRemoved = direct.stream().anyMatch(ur -> removedRoles.contains(ur.getRoleId()));
                if (hadRemoved) {
                    for (Long remId : removedRoles) {
                        userRoleRepo.deleteByUserIdAndRoleId(member.getId(), remId);
                    }
                    member.setUserRoleVersion(member.getUserRoleVersion() + 1);
                    member.setTokenVersion(member.getTokenVersion() + 1);
                    hmacSupport.resignUserRow(member);
                    userRepo.saveAndFlush(member);
                    sessionRepo.revokeAllActiveByUserId(member.getId());
                    affectedUsers++;
                }
            }
        }

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                snapshotLoader.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        auditRecorder.recordMutation(
                String.valueOf(departmentId),
                "更新部门角色准入白名单 " + dept.getCode(),
                Map.of("previousRoleIds", currentAllowed),
                Map.of("newRoleIds", requested, "affectedMemberCount", affectedUsers));
        return buildAllDepartmentTreeItems(actor).stream()
                .filter(d -> d.id() == departmentId)
                .findFirst()
                .orElseThrow();
    }

    /**
     * 在当前操作者管辖部门子树内按姓名、学工号、登录名、部门范围与状态分页检索用户列表（{@code ID-04}）。
     *
     * <p>职责：逐行执行 {@code sys_user} 与 {@code sys_user_role} HMAC 验签，按列绑定 AAD 解密姓名与学工号并脱敏展示手机号。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param query 用户分页检索条件
     * @return 用户分页管理视图
     */
    @Override
    @Transactional(readOnly = true)
    public UserPageResult searchUsers(UserSearchQuery query) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        int page = Math.max(1, query.page());
        int pageSize = Math.min(100, Math.max(1, query.pageSize()));

        Map<Long, DepartmentEntity> deptMap = departmentRepo.findAll().stream()
                .collect(Collectors.toMap(DepartmentEntity::getId, d -> d));
        Map<Long, RoleEntity> rolesById = loadRolesMap();
        Map<Long, List<SimpleRoleRef>> allowedByDept = loadAllowedRoleRefsByDept(rolesById);

        String targetDeptPrefix = actor.departmentPath();
        Long exactDeptId = null;
        if (query.departmentId() != null) {
            DepartmentEntity filterDept = deptMap.get(query.departmentId());
            if (filterDept == null) {
                throw new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "筛选部门不存在");
            }
            assertDepartmentInOperatorSubtree(actor, filterDept);
            if (query.scopeMode() == DepartmentScopeMode.EXACT_DEPARTMENT) {
                exactDeptId = filterDept.getId();
            } else {
                targetDeptPrefix = filterDept.getPath();
            }
        }

        String kw = query.keyword() == null ? "" : query.keyword().trim().toLowerCase(Locale.ROOT);
        String blindKw = kw.isEmpty() ? null : fieldEncryptionPort.computeBlindIndex(kw);
        String statusFilter = query.status() == null ? "" : query.status().trim().toUpperCase(Locale.ROOT);

        List<UserEntity> candidates = userRepo.findByStatusNot("DELETED").stream()
                .sorted(Comparator.comparing(UserEntity::getId))
                .toList();

        List<UserAdminItem> matched = new ArrayList<>();
        for (UserEntity u : candidates) {
            DepartmentEntity d = deptMap.get(u.getDepartmentId());
            if (d == null || !d.getPath().startsWith(actor.departmentPath())) {
                continue;
            }
            if (exactDeptId != null && u.getDepartmentId() != exactDeptId) {
                continue;
            }
            if (exactDeptId == null && !d.getPath().startsWith(targetDeptPrefix)) {
                continue;
            }
            if (!statusFilter.isEmpty() && !statusFilter.equals(u.getStatus())) {
                continue;
            }
            hmacSupport.verifyUserIntegrity(u);
            String decName = hmacSupport.decryptUserName(u);
            String decNo = hmacSupport.decryptUserNumberOrUsername(u);
            if (!kw.isEmpty()) {
                boolean hit = u.getUsername().toLowerCase(Locale.ROOT).contains(kw)
                        || u.getSubject().toLowerCase(Locale.ROOT).contains(kw)
                        || (decName != null && decName.toLowerCase(Locale.ROOT).contains(kw))
                        || (decNo != null && decNo.toLowerCase(Locale.ROOT).contains(kw))
                        || Objects.equals(blindKw, u.getNameLookupHmac())
                        || Objects.equals(blindKw, u.getNoLookupHmac())
                        || Objects.equals(blindKw, u.getPhoneLookupHmac());
                if (!hit) {
                    continue;
                }
            }
            matched.add(toUserAdminItem(actor, u, d, rolesById, allowedByDept.getOrDefault(d.getId(), List.of())));
        }

        int fromIdx = Math.min((page - 1) * pageSize, matched.size());
        int toIdx = Math.min(fromIdx + pageSize, matched.size());
        return new UserPageResult(matched.size(), page, pageSize, List.copyOf(matched.subList(fromIdx, toIdx)));
    }

    /**
     * 查询管辖部门子树内（或当前登录者本人）单个用户的完整档案、直接指派角色与部门准入角色清单。
     *
     * <p>职责：为用户管理详情抽屉提供完整的直接角色指派上下文。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param userId 目标用户主键 ID
     * @return 单用户管理详情视图
     */
    @Override
    @Transactional(readOnly = true)
    public UserAdminItem getUserDetail(long userId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserEntity user = requireVerifiedUser(userId);
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "用户归属部门不存在"));
        if (actor.userId() != user.getId()) {
            assertDepartmentInOperatorSubtree(actor, dept);
        }
        Map<Long, RoleEntity> rolesById = loadRolesMap();
        List<SimpleRoleRef> allowed = loadAllowedRoleRefsByDept(rolesById).getOrDefault(dept.getId(), List.of());
        return toUserAdminItem(actor, user, dept, rolesById, allowed);
    }

    /**
     * 在管辖范围内启用部门下新建用户账号，完成 BCrypt 72 字节校验、AES-256-GCM 盲索引加密与用户行 HMAC-SHA256 签名（{@code ID-04}）。
     *
     * <p>职责：从源头保证新用户无任何明文个人敏感资料落库且三表防篡改签名齐备。
     * <p>GRASP：创建者（Creator）。
     *
     * @param command 新建用户命令
     * @return 新建后的用户详情管理视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_CREATED", objectType = "USER")
    public UserAdminItem createUser(CreateUserCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String username = requireNonBlank(command.username(), "登录用户名不能为空");
        String name = requireNonBlank(command.name(), "用户真实姓名不能为空");
        DepartmentEntity dept = departmentRepo.findById(command.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        if (!"ENABLED".equals(dept.getStatus())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "目标归属部门已停用，禁止向其新建用户");
        }
        if (userRepo.findByUsername(username).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "登录用户名已存在: " + username);
        }

        String pwdHash = passwordCryptoPort.hashNewPassword(command.initialPassword());
        String subject = "usr-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        UserEntity user = new UserEntity();
        user.setSubject(subject);
        user.setUsername(username);
        user.setPasswordHash(pwdHash);
        applyEncryptedUserPii(user, name, blankToDefault(command.no(), username), trimToNull(command.phone()));
        user.setDepartmentId(dept.getId());
        user.setStatus("ACTIVE");
        user.setTokenVersion(1L);
        user.setUserRoleVersion(1L);
        user.setMustChangePassword(command.passwordPolicy() != PasswordChangePolicy.NO_FORCED_CHANGE);
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        user.setCreatedAt(now);
        hmacSupport.resignUserRow(user);
        user = userRepo.saveAndFlush(user);

        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(user.getId()),
                "新建用户账号 " + username,
                Map.of(),
                Map.of("username", username, "subject", subject, "departmentId", dept.getId()));
        return getUserDetail(user.getId());
    }

    /**
     * 更新管辖范围内用户的加密资料（姓名、学工号、手机号）及可选管理员重置密码，重签用户行 HMAC 并按需作废旧会话令牌。
     *
     * <p>职责：维持用户 PII 列级 AAD 密文、盲索引、行级签名与外部缓存的强一致。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param command 编辑用户命令
     * @return 更新后的用户详情管理视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_UPDATED", objectType = "USER")
    public UserAdminItem updateUser(UpdateUserCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String name = requireNonBlank(command.name(), "用户真实姓名不能为空");
        UserEntity user = userRepo.findByIdForUpdate(command.userId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "目标用户不存在"));
        if ("DELETED".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户已删除");
        }
        hmacSupport.verifyUserIntegrity(user);
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(user.getVersion(), command.expectedVersion(), "用户档案版本已过期，请刷新重试");

        String currentPhone = null;
        if (command.phone() != null && !command.phone().isBlank() && !command.phone().contains("*")) {
            currentPhone = command.phone().trim();
        } else if (user.getPhoneCiphertext() != null && !user.getPhoneCiphertext().isBlank()) {
            currentPhone = fieldEncryptionPort.decryptUserPii(
                    user.getSubject(), "phone", user.getPhoneCiphertext(), user.getPhoneNonce(), user.getPiiKeyVersion());
        }
        applyEncryptedUserPii(user, name, blankToDefault(command.no(), user.getUsername()), currentPhone);

        boolean passwordReset = command.resetPassword() != null && !command.resetPassword().isBlank();
        if (passwordReset) {
            user.setPasswordHash(passwordCryptoPort.hashNewPassword(command.resetPassword()));
            user.setMustChangePassword(command.passwordPolicy() != PasswordChangePolicy.NO_FORCED_CHANGE);
            user.setFailedLoginCount(0);
            user.setLockedUntil(null);
            user.setTokenVersion(user.getTokenVersion() + 1);
        } else if (command.passwordPolicy() != null) {
            user.setMustChangePassword(command.passwordPolicy() == PasswordChangePolicy.MUST_CHANGE_ON_NEXT_LOGIN);
        }

        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        if (passwordReset) {
            sessionRepo.revokeAllActiveByUserId(user.getId());
        }

        cacheEvictionSupport.evictCacheEntryAfterCommit(CACHE_USER_LOOKUP, user.getSubject());
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(user.getId()),
                "编辑用户档案 " + user.getUsername() + (passwordReset ? "（含重置口令）" : ""),
                Map.of(),
                Map.of("username", user.getUsername(), "passwordReset", passwordReset));
        return getUserDetail(user.getId());
    }

    /**
     * 恢复已停用或处于失败锁定期的用户账号为活跃状态，并清零连续失败计数。
     *
     * <p>职责：提供管理员解锁与账号恢复能力并重签用户防篡改签名。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param userId          目标用户主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 恢复后的用户详情管理视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_ENABLED", objectType = "USER")
    public UserAdminItem enableUser(long userId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserEntity user = userRepo.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "目标用户不存在"));
        if ("DELETED".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "已逻辑删除用户不可重新启用");
        }
        hmacSupport.verifyUserIntegrity(user);
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(user.getVersion(), expectedVersion, "用户状态版本已过期，请刷新重试");

        String prevStatus = user.getStatus();
        user.setStatus("ACTIVE");
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);

        cacheEvictionSupport.evictCacheEntryAfterCommit(CACHE_USER_LOOKUP, user.getSubject());
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(user.getId()),
                "启用/解锁用户账号 " + user.getUsername(),
                Map.of("status", prevStatus),
                Map.of("status", "ACTIVE"));
        return getUserDetail(user.getId());
    }

    /**
     * 停用管辖范围内的用户账号，递增 {@code tokenVersion} 并立即撤销其名下跨系统全部活跃会话（守护最后一位可操作超级管理员）。
     *
     * <p>职责：落实 {@code ID-04} 账号停用即时吊销存量访问凭证与超管底线防护。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param userId          目标用户主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 停用后的用户详情管理视图
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_DISABLED", objectType = "USER")
    public UserAdminItem disableUser(long userId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserEntity user = userRepo.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "目标用户不存在"));
        if ("DELETED".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户已删除");
        }
        hmacSupport.verifyUserIntegrity(user);
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(user.getVersion(), expectedVersion, "用户状态版本已过期，请刷新重试");

        String prevStatus = user.getStatus();
        user.setStatus("DISABLED");
        user.setTokenVersion(user.getTokenVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        sessionRepo.revokeAllActiveByUserId(user.getId());

        cacheEvictionSupport.evictCacheEntryAfterCommit(CACHE_USER_LOOKUP, user.getSubject());
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(user.getId()),
                "停用用户账号 " + user.getUsername(),
                Map.of("status", prevStatus),
                Map.of("status", "DISABLED"));
        return getUserDetail(user.getId());
    }

    /**
     * 逻辑删除用户账号，清空其直接角色指派、撤销全部活跃会话令牌、复核角色最少持有人数与最后超级管理员底线（{@code ID-04}）。
     *
     * <p>职责：保留不可变 {@code subject} 供历史审计追溯，同时彻底剥夺其身份凭证与角色占有。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param userId 待逻辑删除的用户主键 ID
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_DELETED", objectType = "USER")
    public void deleteUser(long userId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        UserEntity user = userRepo.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "目标用户不存在"));
        if ("DELETED".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户已删除");
        }
        hmacSupport.verifyUserIntegrity(user);
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);

        userRoleRepo.deleteByUserId(user.getId());
        user.setStatus("DELETED");
        user.setTokenVersion(user.getTokenVersion() + 1);
        user.setUserRoleVersion(user.getUserRoleVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        sessionRepo.revokeAllActiveByUserId(user.getId());

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                snapshotLoader.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        cacheEvictionSupport.evictCacheEntryAfterCommit(CACHE_USER_LOOKUP, user.getSubject());
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(user.getId()),
                "逻辑删除用户账号 " + user.getUsername(),
                Map.of("username", user.getUsername(), "status", "ACTIVE"),
                Map.of("status", "DELETED"));
    }

    /**
     * 跨部门调动用户至管辖范围内的另一启用部门，原子清空其原部门直接角色并作废全部旧会话与旧令牌（{@code ID-05}）。
     *
     * <p>职责：防止用户跨部门调岗后携原部门专属准入角色残留越权。
     * <p>GRASP：控制器/用例协调者（Controller）与信息专家（Information Expert）。
     *
     * @param userId             目标用户主键 ID
     * @param targetDepartmentId 目标新部门主键 ID
     * @param expectedVersion    预期乐观锁版本号
     * @return 调动后的用户详情管理视图
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_DEPARTMENT_MOVED", objectType = "USER")
    public UserAdminItem moveUserDepartment(long userId, long targetDepartmentId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        UserEntity user = userRepo.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "目标用户不存在"));
        if ("DELETED".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户已删除");
        }
        hmacSupport.verifyUserIntegrity(user);
        DepartmentEntity sourceDept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "原所属部门不存在"));
        DepartmentEntity targetDept = departmentRepo.findById(targetDepartmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标新部门不存在"));
        assertDepartmentInOperatorSubtree(actor, sourceDept);
        assertDepartmentInOperatorSubtree(actor, targetDept);
        if (!"ENABLED".equals(targetDept.getStatus())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "目标新部门已停用，禁止调入用户");
        }
        assertExpectedVersion(user.getVersion(), expectedVersion, "用户档案版本已过期，请刷新重试");

        if (sourceDept.getId().equals(targetDept.getId())) {
            auditRecorder.recordMutation(
                    String.valueOf(user.getId()),
                    "用户部门调动幂等保持 " + user.getUsername(),
                    Map.of("departmentId", sourceDept.getId()),
                    Map.of("departmentId", targetDept.getId()));
            return getUserDetail(user.getId());
        }

        userRoleRepo.deleteByUserId(user.getId());
        user.setDepartmentId(targetDept.getId());
        user.setTokenVersion(user.getTokenVersion() + 1);
        user.setUserRoleVersion(user.getUserRoleVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        sessionRepo.revokeAllActiveByUserId(user.getId());

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                snapshotLoader.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        cacheEvictionSupport.evictCacheEntryAfterCommit(CACHE_USER_LOOKUP, user.getSubject());
        cacheEvictionSupport.clearCacheAfterCommit(CACHE_DEPT_USERS);
        auditRecorder.recordMutation(
                String.valueOf(user.getId()),
                "跨部门调动用户 " + user.getUsername() + ": " + sourceDept.getName() + " -> " + targetDept.getName(),
                Map.of("departmentCode", sourceDept.getCode()),
                Map.of("departmentCode", targetDept.getCode(), "clearedDirectRoles", true));
        return getUserDetail(user.getId());
    }

    /**
     * 为管辖范围内的活跃用户单条新增一个直接角色指派（{@code ID-06}）。
     *
     * <p>职责：校验部门准入白名单、操作者委派上界与全系统静态用户-角色约束，签名写入 {@code sys_user_role}。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param userId 目标用户主键 ID
     * @param roleId 待指派角色主键 ID
     * @return 更新后的用户详情管理视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_ROLE_ASSIGNED", objectType = "USER_ROLE")
    public UserAdminItem assignUserDirectRole(long userId, long roleId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        UserEntity user = requireManageableUserForRoleChange(actor, userId, true);
        List<UserRoleEntity> existing = hmacSupport.loadVerifiedUserRoles(user.getId());
        Set<Long> targetSet = existing.stream()
                .map(UserRoleEntity::getRoleId)
                .collect(Collectors.toCollection(TreeSet::new));
        targetSet.add(roleId);
        applyUserDirectRoleReplacement(actor, user, existing, targetSet, "单条新增用户直接角色");
        return getUserDetail(userId);
    }

    /**
     * 单条撤销管辖范围内用户的指定直接角色指派，复核静态共现/人数下限与最后可操作超级管理员底线（{@code ID-06}）。
     *
     * <p>职责：语义单一地执行单角色回收并在被回收角色正被活跃会话使用时作废旧令牌以防残留授权。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param userId 目标用户主键 ID
     * @param roleId 待撤销角色主键 ID
     * @return 更新后的用户详情管理视图
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_ROLE_REVOKED", objectType = "USER_ROLE")
    public UserAdminItem revokeUserDirectRole(long userId, long roleId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        UserEntity user = requireManageableUserForRoleChange(actor, userId, false);
        List<UserRoleEntity> existing = hmacSupport.loadVerifiedUserRoles(user.getId());
        Set<Long> targetSet = existing.stream()
                .map(UserRoleEntity::getRoleId)
                .collect(Collectors.toCollection(TreeSet::new));
        if (!targetSet.remove(roleId)) {
            throw new BusinessException(BusinessErrorCode.NOT_FOUND, "该用户当前未直接持有目标角色: " + roleId);
        }
        applyUserDirectRoleReplacement(actor, user, existing, targetSet, "单条撤销用户直接角色");
        return getUserDetail(userId);
    }

    /**
     * 成套原子替换管辖范围内用户的全部直接角色集合（支持存在静态共现 {@code STATIC_CO} 绑定的角色组成套指派或撤销，{@code ID-06}）。
     *
     * <p>职责：在单事务内完成整套直接角色验签对比、准入白名单核验、上界校验、静态约束复核与重签落库。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param userId  目标用户主键 ID
     * @param roleIds 目标直接角色 ID 集合
     * @return 更新后的用户详情管理视图
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_ROLES_REPLACED", objectType = "USER_ROLE")
    public UserAdminItem replaceUserDirectRoles(long userId, Set<Long> roleIds) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        Set<Long> requested = roleIds == null ? Set.of() : new TreeSet<>(roleIds);
        UserEntity user = requireManageableUserForRoleChange(actor, userId, !requested.isEmpty());
        List<UserRoleEntity> existing = hmacSupport.loadVerifiedUserRoles(user.getId());
        applyUserDirectRoleReplacement(actor, user, existing, requested, "成套替换用户直接角色集合");
        return getUserDetail(userId);
    }

    /**
     * 查询管辖范围内指定用户在目标业务系统的有效角色闭包、多路径（含因停用断开路径）有效界面权限与推导接口集合（{@code ROLE-05}）。
     *
     * <p>职责：面向用户详情页与权限核查视图清晰呈现“该用户为何拥有或未生效某项界面与接口权限”。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param userId     目标用户主键 ID
     * @param systemCode 目标业务系统唯一编码
     * @return 用户在目标系统的多路径有效权限与推导接口视图
     */
    @Override
    @Transactional(readOnly = true)
    public UserEffectivePermissionsResult getUserEffectivePermissions(long userId, String systemCode) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        UserEntity user = requireVerifiedUser(userId);
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        if (actor.userId() != user.getId()) {
            assertDepartmentInOperatorSubtree(actor, dept);
        }
        SystemEntity sys = requireSystemByCode(systemCode);

        Map<Long, RoleEntity> rolesById = loadRolesMap();
        Set<Long> enabledRoleIds = rolesById.values().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();

        List<Long> directRoleIds = hmacSupport.loadVerifiedUserRoles(user.getId()).stream()
                .map(UserRoleEntity::getRoleId)
                .toList();
        List<SimpleRoleRef> directRefs = directRoleIds.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(this::toSimpleRoleRef)
                .toList();

        List<Long> enabledDirectSeeds = directRoleIds.stream()
                .filter(enabledRoleIds::contains)
                .toList();
        Set<Long> effectiveClosureIds = "ACTIVE".equals(user.getStatus()) && "ENABLED".equals(sys.getStatus())
                ? RbacDerivationAlgorithms.computeEnabledClosure(enabledDirectSeeds, enabledRoleIds, adj)
                : Set.of();
        List<SimpleRoleRef> effectiveRefs = effectiveClosureIds.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(this::toSimpleRoleRef)
                .toList();

        List<NodeProvenanceDetailItem> nodes = computeProvenanceNodes(
                sys, directRoleIds, "ACTIVE".equals(user.getStatus()), rolesById, enabledRoleIds, adj);
        Set<Long> effectiveUiIds = nodes.stream()
                .filter(NodeProvenanceDetailItem::effectivelyGranted)
                .map(NodeProvenanceDetailItem::uiResourceId)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Set<String> derivedOpIds = RbacDerivationAlgorithms.deriveEffectiveApiOperationIds(
                effectiveUiIds, snapshotLoader.loadSystemApiMappings(sys.getId()));
        List<BoundApiSummaryItem> derivedApis = apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId()).stream()
                .filter(a -> derivedOpIds.contains(a.getOperationId()))
                .map(this::toBoundApiSummary)
                .toList();

        return new UserEffectivePermissionsResult(
                user.getId(),
                user.getUsername(),
                hmacSupport.decryptUserName(user),
                sys.getCode(),
                directRefs,
                effectiveRefs,
                nodes,
                derivedApis);
    }

    /**
     * 查询指定角色在目标业务系统的全部有效继承路径、因中间角色停用而断开的继承路径以及各节点的关联 API 摘要。
     *
     * <p>职责：补齐角色赋权工作台右侧“权限来源（有效路径 vs 已断开路径）”与“自动推导的接口（只读）”抽屉所需的精细溯源数据。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param roleId     目标角色主键 ID
     * @param systemCode 目标业务系统唯一编码
     * @return 角色在目标系统的扩展多路径溯源详情
     */
    @Override
    @Transactional(readOnly = true)
    public RoleProvenanceDetailsResult getRoleProvenanceDetails(long roleId, String systemCode) {
        RoleEntity role = roleRepo.findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        SystemEntity sys = requireSystemByCode(systemCode);
        Map<Long, RoleEntity> rolesById = loadRolesMap();
        Set<Long> enabledRoleIds = rolesById.values().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();

        List<NodeProvenanceDetailItem> nodes = computeProvenanceNodes(
                sys, List.of(role.getId()), true, rolesById, enabledRoleIds, adj);
        return new RoleProvenanceDetailsResult(role.getId(), role.getCode(), role.getName(), sys.getCode(), nodes);
    }

    /**
     * 新建全局跨系统角色（初始 {@code ENABLED}、{@code closure_version = 1}，{@code ROLE-01}）。
     *
     * <p>职责：创建与单一业务系统解耦的全局角色身份单元。
     * <p>GRASP：创建者（Creator）。
     *
     * @param command 新建全局角色命令
     * @return 新建后的角色节点视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_CREATED", objectType = "ROLE")
    public RoleNodeItem createRole(CreateRoleCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        String code = requireNonBlank(command.code(), "角色编码不能为空");
        String name = requireNonBlank(command.name(), "角色中文名称不能为空");
        if (roleRepo.findByCode(code).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "全局角色编码已存在: " + code);
        }

        RoleEntity role = new RoleEntity();
        role.setCode(code);
        role.setName(name);
        role.setDescription(trimToNull(command.description()));
        role.setStatus("ENABLED");
        role.setBuiltin(false);
        role.setClosureVersion(1L);
        role = roleRepo.saveAndFlush(role);

        auditRecorder.recordMutation(
                String.valueOf(role.getId()),
                "新建全局角色 " + code + "（" + name + "）",
                Map.of(),
                Map.of("code", code, "name", name, "status", "ENABLED"));
        return toRoleNodeItem(role);
    }

    /**
     * 修改全局角色的名称与职责描述（触及内置 {@code SUPER_ADMIN} 角色时仅限有效超级管理员执行）。
     *
     * <p>职责：维护角色展示资料并校验乐观锁版本。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param command 更新全局角色命令
     * @return 更新后的角色节点视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_UPDATED", objectType = "ROLE")
    public RoleNodeItem updateRole(UpdateRoleCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        RoleEntity role = roleRepo.findById(command.roleId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, role.isBuiltin());
        assertExpectedVersion(role.getVersion(), command.expectedVersion(), "角色版本已过期，请刷新重试");

        String name = requireNonBlank(command.name(), "角色中文名称不能为空");
        String oldName = role.getName();
        role.setName(name);
        role.setDescription(trimToNull(command.description()));
        role = roleRepo.saveAndFlush(role);

        auditRecorder.recordMutation(
                String.valueOf(role.getId()),
                "更新全局角色 " + role.getCode(),
                Map.of("name", oldName),
                Map.of("name", name));
        return toRoleNodeItem(role);
    }

    /**
     * 恢复已停用的全局角色为启用态，复核操作者委派上界与全系统静态约束，并递增自身及上级祖先角色的 {@code closure_version}（{@code ROLE-01}）。
     *
     * <p>职责：恢复经过该角色的继承路径传导并驱动关联会话缓存键精确切换。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param roleId          目标角色主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 启用后的角色节点视图
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_ENABLED", objectType = "ROLE")
    public RoleNodeItem enableRole(long roleId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        RoleEntity role = roleRepo.findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        assertExpectedVersion(role.getVersion(), expectedVersion, "角色版本已过期，请刷新重试");

        role.setStatus("ENABLED");
        roleRepo.saveAndFlush(role);
        assertRoleWithinOperatorCeiling(actor, role);

        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();
        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                adj,
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);
        snapshotLoader.bumpAffectedRoleClosureVersions(List.of(roleId), adj);

        RoleEntity refreshed = roleRepo.findById(roleId).orElseThrow();
        auditRecorder.recordMutation(
                String.valueOf(roleId),
                "启用全局角色 " + refreshed.getCode(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED", "closureVersion", refreshed.getClosureVersion()));
        return toRoleNodeItem(refreshed);
    }

    /**
     * 停用非内置全局角色，自动截断经过该角色的继承路径，复核静态共现/人数下限与超管底线并递增受影响祖先闭包版本（{@code ROLE-01}）。
     *
     * <p>职责：支持角色生命周期无损停用而无需破坏已有 DAG 拓扑结构。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param roleId          目标角色主键 ID
     * @param expectedVersion 预期乐观锁版本号
     * @return 停用后的角色节点视图
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_DISABLED", objectType = "ROLE")
    public RoleNodeItem disableRole(long roleId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(actor, false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        RoleEntity role = roleRepo.findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        if (role.isBuiltin() || "SUPER_ADMIN".equals(role.getCode())) {
            throw new BusinessException(
                    BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "内置 SUPER_ADMIN 角色禁止停用");
        }
        assertExpectedVersion(role.getVersion(), expectedVersion, "角色版本已过期，请刷新重试");

        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();
        Set<Long> affected = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(List.of(roleId), adj);

        role.setStatus("DISABLED");
        roleRepo.saveAndFlush(role);

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                adj,
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);
        if (!affected.isEmpty()) {
            roleRepo.bumpClosureVersions(affected);
        }

        RoleEntity refreshed = roleRepo.findById(roleId).orElseThrow();
        auditRecorder.recordMutation(
                String.valueOf(roleId),
                "停用全局角色 " + refreshed.getCode(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED", "bumpedAncestorRoleIds", affected));
        return toRoleNodeItem(refreshed);
    }

    /**
     * 物理删除已停用且在全库（继承图、用户指派、角色系统授权、部门准入、约束成员、会话激活角色）均无引用的非内置角色（{@code ROLE-04}）。
     *
     * <p>职责：严格校验六处关联表零引用后才允许物理删除角色。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param roleId 待删除角色主键 ID
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_DELETED", objectType = "ROLE")
    public void deleteRole(long roleId) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        RoleEntity role = roleRepo.findById(roleId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "目标角色不存在"));
        if (role.isBuiltin() || "SUPER_ADMIN".equals(role.getCode())) {
            throw new BusinessException(BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN, "内置角色禁止删除");
        }
        if (!"DISABLED".equals(role.getStatus())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "请先停用该角色并确认无引用后再执行删除");
        }
        if (hierarchyRepo.existsByIdSeniorRoleIdOrIdJuniorRoleId(roleId, roleId)
                || userRoleRepo.existsByRoleId(roleId)
                || roleUiRepo.existsByIdRoleId(roleId)
                || departmentAllowedRoleRepo.existsByRoleId(roleId)
                || constraintRoleMemberRepo.existsByIdRoleId(roleId)
                || sessionActiveRoleRepo.existsByIdRoleId(roleId)) {
            throw new BusinessException(
                    BusinessErrorCode.CONFLICT, "该角色仍在继承图、用户授权、系统赋权、部门准入、约束或历史会话中存在引用，禁止删除");
        }

        roleRepo.delete(role);
        roleRepo.flush();
        auditRecorder.recordMutation(
                String.valueOf(roleId),
                "物理删除已停用无引用角色 " + role.getCode(),
                Map.of("code", role.getCode(), "name", role.getName()),
                Map.of());
    }

    /**
     * 编辑现有 RBAC2 约束规则的名称、说明、维度/种类/作用域、基数阈值与关联角色/权限成员集合（{@code CON-02}）。
     *
     * <p>职责：支持约束规则在线调整，对处于启用态的静态规则同步复核全库现存合规性，并推进 {@code system_grant_version}。
     * <p>GRASP：信息专家（Information Expert）与多态（Polymorphism，委托 {@link ConstraintRuleEngine} 校验定义）。
     *
     * @param command 编辑约束规则命令
     * @return 更新后的约束规则规约
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "CONSTRAINT_RULE_UPDATED", objectType = "CONSTRAINT_RULE")
    public ConstraintRuleSpec updateConstraintRule(UpdateConstraintCommand command) {
        ceilingPolicy.assertRootOperatorAndSuperAdminProtection(operatorProvider.requireCurrentOperator(), false);
        snapshotLoader.lockAndBumpGlobalGrantVersion();
        ConstraintRuleEntity entity = constraintRepo.findById(command.constraintId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.CONSTRAINT_NOT_FOUND, "目标约束规则不存在"));
        assertExpectedVersion(entity.getVersion(), command.expectedVersion(), "约束规则版本已过期，请刷新重试");
        SystemEntity sys = systemRepo.findById(entity.getSystemId()).orElseThrow();

        ConstraintDimension dim = parseDimension(command.dimension());
        ConstraintKind kind = parseKind(command.kind());
        String name = requireNonBlank(command.name(), "约束规则名称不能为空");
        String scope = requireNonBlank(command.scope(), "约束子作用域 scope 不能为空");

        ConstraintRuleSpec draft = new ConstraintRuleSpec(
                entity.getId(),
                sys.getId(),
                sys.getCode(),
                entity.getCode(),
                name,
                trimToNull(command.description()),
                dim,
                kind,
                scope,
                command.minCount(),
                command.maxCount(),
                "ENABLED".equals(entity.getStatus()),
                entity.getVersion(),
                command.targetRoleId(),
                command.memberRoleIds() == null ? Set.of() : Set.copyOf(command.memberRoleIds()),
                command.antecedentRoleId(),
                command.consequentRoleIds() == null ? Set.of() : Set.copyOf(command.consequentRoleIds()),
                command.targetUiResourceId(),
                command.memberUiResourceIds() == null ? Set.of() : Set.copyOf(command.memberUiResourceIds()),
                command.antecedentUiResourceId(),
                command.consequentUiResourceIds() == null ? Set.of() : Set.copyOf(command.consequentUiResourceIds()));

        constraintRuleEngine.validateRuleDefinition(draft);
        validateConstraintReferencedMembers(sys.getId(), draft);

        entity.setName(name);
        entity.setDescription(trimToNull(command.description()));
        entity.setDimension(dim.name());
        entity.setKind(kind.name());
        entity.setScope(scope);
        entity.setMinCount(command.minCount());
        entity.setMaxCount(command.maxCount());
        constraintRepo.saveAndFlush(entity);

        constraintRoleMemberRepo.deleteByConstraintId(entity.getId());
        constraintUiMemberRepo.deleteByConstraintId(entity.getId());
        persistConstraintMembers(entity.getId(), sys.getId(), draft);
        systemRepo.incrementSystemGrantVersion(sys.getId());

        if (draft.enabled() && constraintRuleEngine.getRequired(draft.key()).phase() == EnforcementPhase.STATIC_MUTATION) {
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

        ConstraintRuleEntity saved = constraintRepo.findById(entity.getId()).orElseThrow();
        ConstraintRuleSpec updatedSpec = snapshotLoader.toRuleSpec(
                sys.getCode(),
                saved,
                constraintRoleMemberRepo.findByIdConstraintId(saved.getId()),
                constraintUiMemberRepo.findByIdConstraintId(saved.getId()));
        auditRecorder.recordMutation(
                String.valueOf(saved.getId()),
                "编辑约束规则 " + saved.getCode() + " (" + scope + ")",
                Map.of(),
                Map.of("code", saved.getCode(), "name", name, "scope", scope, "status", saved.getStatus()));
        return updatedSpec;
    }

    // =========================================================================
    // 内部私有辅助方法（逐方法附完整职责与 GRASP 说明）
    // =========================================================================

    /**
     * 按系统唯一编码加载业务系统实体，不存在时抛出 {@code SYSTEM_NOT_FOUND}。
     *
     * <p>职责：集中处理系统编码空值防御与存在性核验（遵循本类的输入校验边界职责）。
     */
    private SystemEntity requireSystemByCode(String systemCode) {
        if (systemCode == null || systemCode.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "业务系统编码不能为空");
        }
        return systemRepo.findByCode(systemCode.trim())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + systemCode));
    }

    /**
     * 按用户主键加载非删除态用户并执行行级 HMAC-SHA256 验签。
     *
     * <p>职责：统一守住管理端读取用户的完整性校验防线（GRASP：信息专家）。
     */
    private UserEntity requireVerifiedUser(long userId) {
        UserEntity user = userRepo.findById(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在: " + userId));
        if ("DELETED".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户已逻辑删除: " + userId);
        }
        hmacSupport.verifyUserIntegrity(user);
        return user;
    }

    /**
     * 加悲观写锁加载待变更直接角色的用户，并校验管辖部门子树及新增角色时的活跃前置条件。
     *
     * <p>职责：串行化同一用户的并发角色指派（防并发互斥角色双写偏序，GRASP：信息专家）。
     */
    private UserEntity requireManageableUserForRoleChange(OperatorContext actor, long userId, boolean requiresActiveState) {
        UserEntity user = userRepo.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "目标用户不存在"));
        if ("DELETED".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户已删除");
        }
        hmacSupport.verifyUserIntegrity(user);
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "用户归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        if (requiresActiveState) {
            if (!"ACTIVE".equals(user.getStatus())) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "目标用户未处于活跃状态，禁止新增角色指派");
            }
            if (!"ENABLED".equals(dept.getStatus())) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "目标用户所属部门已停用，禁止新增角色指派");
            }
        }
        return user;
    }

    /**
     * 执行用户直接角色集合替换的核心核验、HMAC 签名写入、版本推进与静态约束合规复核。
     *
     * <p>职责：复用单条新增、单条撤销与成套替换三项用例的底层签名与约束守护闭环（GRASP：高内聚）。
     */
    private void applyUserDirectRoleReplacement(
            OperatorContext actor,
            UserEntity user,
            List<UserRoleEntity> existingRows,
            Set<Long> targetRoleIds,
            String actionSummaryZh) {
        Map<Long, UserRoleEntity> existingByRoleId = existingRows.stream()
                .collect(Collectors.toMap(UserRoleEntity::getRoleId, r -> r));
        Set<Long> beforeIds = new TreeSet<>(existingByRoleId.keySet());
        Set<Long> addedIds = new LinkedHashSet<>(targetRoleIds);
        addedIds.removeAll(beforeIds);
        Set<Long> removedIds = new LinkedHashSet<>(beforeIds);
        removedIds.removeAll(targetRoleIds);

        Map<Long, RoleEntity> rolesById = loadRolesMap();
        Set<Long> deptAllowedIds = departmentAllowedRoleRepo.findByDepartmentId(user.getDepartmentId()).stream()
                .map(DepartmentAllowedRoleEntity::getRoleId)
                .collect(Collectors.toSet());

        for (Long rid : targetRoleIds) {
            RoleEntity role = rolesById.get(rid);
            if (role == null) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + rid);
            }
            if (addedIds.contains(rid)) {
                if (!"ENABLED".equals(role.getStatus())) {
                    throw new BusinessException(BusinessErrorCode.CONFLICT, "已停用角色不能新增指派给用户: " + role.getCode());
                }
                if (role.isBuiltin() && !actor.isEffectiveSuperAdmin()) {
                    throw new BusinessException(BusinessErrorCode.FORBIDDEN, "内置 SUPER_ADMIN 角色仅限有效超级管理员指派");
                }
                if (!actor.isEffectiveSuperAdmin() && !deptAllowedIds.contains(rid)) {
                    throw new BusinessException(
                            BusinessErrorCode.FORBIDDEN, "角色「" + role.getName() + "」未列入目标用户所属部门的准入白名单");
                }
                assertRoleWithinOperatorCeiling(actor, role);
            }
        }
        for (Long remId : removedIds) {
            RoleEntity remRole = rolesById.get(remId);
            if (remRole != null && remRole.isBuiltin() && !actor.isEffectiveSuperAdmin()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "内置 SUPER_ADMIN 角色仅限有效超级管理员撤销");
            }
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        userRoleRepo.deleteByUserId(user.getId());
        for (Long rid : targetRoleIds) {
            UserRoleEntity prev = existingByRoleId.get(rid);
            if (prev != null) {
                userRoleRepo.save(hmacSupport.buildSignedUserRole(
                        user.getId(), rid, prev.getAssignedBy(), prev.getAssignedAt()));
            } else {
                userRoleRepo.save(hmacSupport.buildSignedUserRole(user.getId(), rid, actor.userId(), now));
            }
        }
        userRoleRepo.flush();

        user.setUserRoleVersion(user.getUserRoleVersion() + 1);
        if (!removedIds.isEmpty()) {
            user.setTokenVersion(user.getTokenVersion() + 1);
        }
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        if (!removedIds.isEmpty()) {
            sessionRepo.revokeAllActiveByUserId(user.getId());
        }

        compliancePolicy.assertAllEnabledSystemsCompliant(
                snapshotLoader.loadGlobalStaticComplianceSnapshot(),
                snapshotLoader.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        auditRecorder.recordMutation(
                String.valueOf(user.getId()),
                actionSummaryZh + " (" + user.getUsername() + ")",
                Map.of("beforeRoleIds", beforeIds),
                Map.of("afterRoleIds", targetRoleIds));
    }

    /**
     * 核验目标角色在全部启用业务系统展开的有效界面权限未超出当前非超管操作者的会话委派上界。
     *
     * <p>职责：将 {@link OperatorPrivilegeCeilingPolicy} 的按系统上界核验应用到用户指派角色、部门准入新增角色与角色启用路径。
     */
    private void assertRoleWithinOperatorCeiling(OperatorContext actor, RoleEntity targetRole) {
        if (actor.isEffectiveSuperAdmin()) {
            return;
        }
        Set<Long> enabledRoleIds = new LinkedHashSet<>(snapshotLoader.loadEnabledRoleIds());
        enabledRoleIds.add(targetRole.getId());
        Map<Long, Set<Long>> adj = snapshotLoader.loadGlobalAdjacency();
        Set<Long> roleClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                List.of(targetRole.getId()), enabledRoleIds, adj);
        for (SystemUiGrantSnapshot sys : snapshotLoader.loadEnabledSystemUiGrantSnapshots()) {
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long rid : roleClosure) {
                rawUi.addAll(sys.directGrantsByRole().getOrDefault(rid, Set.of()));
            }
            Set<Long> effectiveUi = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, sys.uiNodes());
            ceilingPolicy.assertDeltaUiWithinOperatorCeiling(actor, sys.systemCode(), effectiveUi);
        }
    }

    /**
     * 校验目标部门是否位于当前操作者的部门物化路径子树内。
     *
     * <p>职责：实施组织部门子树管理隔离（GRASP：信息专家）。
     */
    private static void assertDepartmentInOperatorSubtree(OperatorContext actor, DepartmentEntity targetDept) {
        if (targetDept.getPath() == null || !targetDept.getPath().startsWith(actor.departmentPath())) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标部门超出当前管理员的管辖部门子树范围");
        }
    }

    /**
     * 使用用户 {@code subject} 与各敏感列名绑定的 AAD 对姓名、学工号和手机号执行 AES-256-GCM 加密与盲索引回填。
     *
     * <p>职责：集中封装 {@link UserEntity} 加密列填充，消除新建与更新用户路径的重复代码（GRASP：高内聚）。
     */
    private void applyEncryptedUserPii(UserEntity user, String name, String no, String phone) {
        String keyVer = fieldEncryptionPort.currentKeyVersion();
        EncryptedField encName = fieldEncryptionPort.encryptUserPii(user.getSubject(), "name", name);
        user.setNameCiphertext(encName.ciphertextBase64());
        user.setNameNonce(encName.nonceBase64());
        user.setNameLookupHmac(encName.blindIndexHmac());

        if (no != null && !no.isBlank()) {
            EncryptedField encNo = fieldEncryptionPort.encryptUserPii(user.getSubject(), "no", no.trim());
            user.setNoCiphertext(encNo.ciphertextBase64());
            user.setNoNonce(encNo.nonceBase64());
            user.setNoLookupHmac(encNo.blindIndexHmac());
        } else {
            user.setNoCiphertext(null);
            user.setNoNonce(null);
            user.setNoLookupHmac(null);
        }

        if (phone != null && !phone.isBlank()) {
            EncryptedField encPhone = fieldEncryptionPort.encryptUserPii(user.getSubject(), "phone", phone.trim());
            user.setPhoneCiphertext(encPhone.ciphertextBase64());
            user.setPhoneNonce(encPhone.nonceBase64());
            user.setPhoneLookupHmac(encPhone.blindIndexHmac());
        } else {
            user.setPhoneCiphertext(null);
            user.setPhoneNonce(null);
            user.setPhoneLookupHmac(null);
        }
        user.setPiiKeyVersion(keyVer);
    }

    /**
     * 组装单个业务系统的完整 UI 权限树（含祖先停用推导与关联 API）及全部后端 API 操作目录。
     *
     * <p>职责：将 {@code sys_ui_resource}、{@code sys_api_operation} 与 {@code sys_ui_api_mapping} 聚合为双向可追溯目录视图（GRASP：信息专家）。
     */
    private SystemResourceCatalogResult assembleSystemResourceCatalog(SystemEntity sys) {
        List<UiResourceEntity> uiEntities = uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId());
        List<ApiOperationEntity> apiEntities = apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId());
        List<UiApiMappingEntity> mappings = uiApiMappingRepo.findByIdSystemId(sys.getId());

        Map<Long, UiResourceEntity> uiById = uiEntities.stream()
                .collect(Collectors.toMap(UiResourceEntity::getId, u -> u, (a, b) -> a, LinkedHashMap::new));
        Map<Long, ApiOperationEntity> apiById = apiEntities.stream()
                .collect(Collectors.toMap(ApiOperationEntity::getId, a -> a, (a, b) -> a, LinkedHashMap::new));

        Map<Long, List<BoundApiSummaryItem>> apisByUiId = new HashMap<>();
        Map<Long, List<Long>> uiIdsByApiId = new HashMap<>();
        for (UiApiMappingEntity m : mappings) {
            ApiOperationEntity api = apiById.get(m.getId().getApiOperationId());
            UiResourceEntity ui = uiById.get(m.getId().getUiResourceId());
            if (api != null && ui != null) {
                apisByUiId.computeIfAbsent(ui.getId(), k -> new ArrayList<>()).add(toBoundApiSummary(api));
                uiIdsByApiId.computeIfAbsent(api.getId(), k -> new ArrayList<>()).add(ui.getId());
            }
        }

        List<UiResourceCatalogItem> uiItems = new ArrayList<>(uiEntities.size());
        for (UiResourceEntity ui : uiEntities) {
            uiItems.add(new UiResourceCatalogItem(
                    ui.getId(),
                    ui.getParentId(),
                    ui.getType(),
                    ui.getCode(),
                    ui.getFrontendName(),
                    ui.getLabelZh(),
                    ui.getFrontendPath(),
                    ui.getDescriptionZh(),
                    ui.getStatus(),
                    hasDisabledAncestor(ui, uiById),
                    ui.isProtectedCore(),
                    ui.getVersion(),
                    List.copyOf(apisByUiId.getOrDefault(ui.getId(), List.of()))));
        }

        List<ApiOperationCatalogItem> apiItems = new ArrayList<>(apiEntities.size());
        for (ApiOperationEntity api : apiEntities) {
            List<Long> boundIds = uiIdsByApiId.getOrDefault(api.getId(), List.of()).stream().sorted().toList();
            List<String> boundCodes = boundIds.stream()
                    .map(uiById::get)
                    .filter(Objects::nonNull)
                    .map(UiResourceEntity::getCode)
                    .toList();
            apiItems.add(new ApiOperationCatalogItem(
                    api.getId(),
                    api.getOperationId(),
                    api.getMethod(),
                    api.getPathTemplate(),
                    api.getAccessPolicy(),
                    api.isEnabled(),
                    api.isProtectedCore(),
                    api.getVersion(),
                    "PROTECTED".equals(api.getAccessPolicy()),
                    boundIds,
                    boundCodes));
        }

        return new SystemResourceCatalogResult(
                sys.getId(),
                sys.getCode(),
                sys.getName(),
                sys.getStatus(),
                sys.getSystemGrantVersion(),
                List.copyOf(uiItems),
                List.copyOf(apiItems));
    }

    /**
     * 判断指定 UI 权限节点到根节点路径上是否存在处于 {@code DISABLED} 停用态的上级父节点。
     *
     * <p>职责：在目录树与角色赋权视图中明确标示因上级停用而被级联截断的子节点（GRASP：信息专家）。
     */
    private static boolean hasDisabledAncestor(UiResourceEntity node, Map<Long, UiResourceEntity> uiById) {
        Set<Long> visited = new HashSet<>();
        visited.add(node.getId());
        Long cursor = node.getParentId();
        while (cursor != null && visited.add(cursor)) {
            UiResourceEntity parent = uiById.get(cursor);
            if (parent == null) {
                return true;
            }
            if (!"ENABLED".equals(parent.getStatus())) {
                return true;
            }
            cursor = parent.getParentId();
        }
        return false;
    }

    /**
     * 校验新建或编辑 UI 节点时的父节点合法性：唯一 {@code LOGIN} 根、父节点同系统存在、父节点非 {@code BUTTON} 且不形成环路。
     *
     * <p>职责：守住单根有向树结构不变式（GRASP：信息专家）。
     */
    private static void validateParentForUiNode(
            long systemId,
            Long selfId,
            Long parentId,
            String type,
            String code,
            List<UiResourceEntity> existingNodes) {
        Map<Long, UiResourceEntity> byId = existingNodes.stream()
                .collect(Collectors.toMap(UiResourceEntity::getId, n -> n));
        if (parentId == null) {
            if (!"LOGIN".equals(code) || !"MENU".equals(type)) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "仅系统唯一根入口 LOGIN（MENU）允许无父节点");
            }
            boolean otherRootExists = existingNodes.stream()
                    .anyMatch(n -> n.getParentId() == null && !Objects.equals(n.getId(), selfId));
            if (otherRootExists) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "当前系统已存在顶层根权限节点");
            }
            return;
        }
        UiResourceEntity parent = byId.get(parentId);
        if (parent == null || parent.getSystemId() != systemId) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "指定的上级父权限节点不存在或不属于当前业务系统");
        }
        if ("BUTTON".equals(parent.getType())) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "按钮（BUTTON）为叶级操作节点，禁止在其下挂载子节点");
        }
        if (selfId != null) {
            Long cursor = parentId;
            Set<Long> seen = new HashSet<>();
            while (cursor != null && seen.add(cursor)) {
                if (Objects.equals(cursor, selfId)) {
                    throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "不能将节点或其下级后代设为自身父节点");
                }
                UiResourceEntity p = byId.get(cursor);
                cursor = p == null ? null : p.getParentId();
            }
        }
    }

    /**
     * 核验后端 API 与同系统 UI 权限节点的关联不变式：启用态 {@code PROTECTED} 接口至少绑定一个同系统 {@code MENU}/{@code BUTTON}，
     * 而 {@code PUBLIC} 或 {@code AUTHENTICATED} 接口不建立界面节点映射。
     *
     * <p>职责：在登记与编辑阶段阻断非法或悬空的接口映射（GRASP：信息专家）。
     */
    private void validateApiUiBindings(long systemId, String accessPolicy, boolean enabled, Set<Long> boundUiIds) {
        if (!"PROTECTED".equals(accessPolicy)) {
            if (!boundUiIds.isEmpty()) {
                throw new BusinessException(
                        BusinessErrorCode.INVALID_ARGUMENT,
                        "访问策略为 " + accessPolicy + " 的公开或仅需认证接口不适用界面权限映射，请清空绑定节点");
            }
            return;
        }
        if (enabled && boundUiIds.isEmpty()) {
            throw new BusinessException(
                    BusinessErrorCode.INVALID_ARGUMENT, "处于启用状态的受保护（PROTECTED）接口必须至少绑定一个同系统菜单或按钮节点");
        }
        Map<Long, UiResourceEntity> systemUi = uiResourceRepo.findBySystemIdOrderByIdAsc(systemId).stream()
                .collect(Collectors.toMap(UiResourceEntity::getId, u -> u));
        for (Long uiId : boundUiIds) {
            UiResourceEntity node = systemUi.get(uiId);
            if (node == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "绑定的 UI 权限节点不存在或不属于同一业务系统: " + uiId);
            }
            if ("DIRECTORY".equals(node.getType())) {
                throw new BusinessException(
                        BusinessErrorCode.INVALID_ARGUMENT, "目录（DIRECTORY）节点不可授权，不能作为接口的权限推导来源: " + node.getCode());
            }
        }
    }

    /**
     * 校验指定业务系统内全部启用态 {@code PROTECTED} 接口均仍保有至少一个可授权界面节点绑定。
     *
     * <p>职责：在从 UI 节点侧解绑或删除节点后做反向完备性复核（GRASP：信息专家）。
     */
    private void assertAllEnabledProtectedApisHaveGrantableBinding(long systemId) {
        Map<Long, UiResourceEntity> uiById = uiResourceRepo.findBySystemIdOrderByIdAsc(systemId).stream()
                .collect(Collectors.toMap(UiResourceEntity::getId, u -> u));
        Map<Long, Set<Long>> grantableUiByApi = new HashMap<>();
        for (UiApiMappingEntity m : uiApiMappingRepo.findByIdSystemId(systemId)) {
            UiResourceEntity ui = uiById.get(m.getId().getUiResourceId());
            if (ui != null && !"DIRECTORY".equals(ui.getType())) {
                grantableUiByApi.computeIfAbsent(m.getId().getApiOperationId(), k -> new HashSet<>()).add(ui.getId());
            }
        }
        for (ApiOperationEntity api : apiOperationRepo.findBySystemIdOrderByIdAsc(systemId)) {
            if (api.isEnabled() && "PROTECTED".equals(api.getAccessPolicy())) {
                if (grantableUiByApi.getOrDefault(api.getId(), Set.of()).isEmpty()) {
                    throw new BusinessException(
                            BusinessErrorCode.CONFLICT,
                            "操作将使启用中的受保护接口「" + api.getOperationId() + "」失去全部可授权菜单/按钮绑定，请先停用该接口或为其保留其他绑定");
                }
            }
        }
    }

    /**
     * 校验同系统内 {@code (method, pathTemplate)} 组合唯一。
     *
     * <p>职责：防止重复登记相同 HTTP 方法与路由模板导致路由守门歧义。
     */
    private void assertUniqueMethodAndPathInSystem(long systemId, Long excludeApiId, String method, String pathTemplate) {
        for (ApiOperationEntity existing : apiOperationRepo.findBySystemIdOrderByIdAsc(systemId)) {
            if (excludeApiId != null && Objects.equals(existing.getId(), excludeApiId)) {
                continue;
            }
            if (existing.getMethod().equalsIgnoreCase(method) && existing.getPathTemplate().equals(pathTemplate)) {
                throw new BusinessException(
                        BusinessErrorCode.CONFLICT, "同系统下已存在相同 HTTP 方法与路径模板的接口: " + method + " " + pathTemplate);
            }
        }
    }

    /**
     * 在零写库副作用下完整校验并生成系统资源清单导入的增改差异与冲突诊断报告。
     *
     * <p>职责：供只读预览接口与原子同步事务共用同一套确定性校验逻辑（GRASP：高内聚）。
     */
    private ManifestPreviewResult evaluateManifestPlan(SystemEntity sys, SystemManifestCommand command) {
        List<ManifestUiItem> uiList = command.uiResources() == null ? List.of() : command.uiResources();
        List<ManifestApiItem> apiList = command.apiOperations() == null ? List.of() : command.apiOperations();
        List<ManifestValidationIssue> issues = new ArrayList<>();

        Map<String, UiResourceEntity> existingUi = uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId()).stream()
                .collect(Collectors.toMap(UiResourceEntity::getCode, u -> u, (a, b) -> a, LinkedHashMap::new));
        Map<String, ApiOperationEntity> existingApi = apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId()).stream()
                .collect(Collectors.toMap(ApiOperationEntity::getOperationId, a -> a, (a, b) -> a, LinkedHashMap::new));

        Map<String, ManifestUiItem> declaredUiByCode = new LinkedHashMap<>();
        List<String> addedUi = new ArrayList<>();
        List<String> updatedUi = new ArrayList<>();
        List<String> unchangedUi = new ArrayList<>();

        for (ManifestUiItem item : uiList) {
            String code = item.code() == null ? "" : item.code().trim();
            if (code.isEmpty()) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", "(空编码)", "UI 节点 code 不能为空"));
                continue;
            }
            if (declaredUiByCode.putIfAbsent(code, item) != null) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "清单中存在重复的 UI 节点编码"));
                continue;
            }
            String type = item.type() == null ? "" : item.type().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_UI_TYPES.contains(type)) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "type 必须为 DIRECTORY、MENU 或 BUTTON"));
            }
            if (item.labelZh() == null || item.labelZh().isBlank()) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "labelZh 中文名称不能为空"));
            }
            String st = (item.status() == null || item.status().isBlank()) ? "ENABLED" : item.status().trim().toUpperCase(Locale.ROOT);
            if (!"ENABLED".equals(st) && !"DISABLED".equals(st)) {
                issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "status 必须为 ENABLED 或 DISABLED"));
            }
            UiResourceEntity old = existingUi.get(code);
            if (old == null) {
                addedUi.add(code);
            } else {
                if (old.isProtectedCore() && "DISABLED".equals(st)) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "核心保护节点禁止通过清单停用"));
                }
                if ("DIRECTORY".equals(type) && !"DIRECTORY".equals(old.getType()) && roleUiRepo.existsByIdUiResourceId(old.getId())) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", code, "该节点已存在角色直接授权，不能改为 DIRECTORY"));
                }
                boolean same = Objects.equals(old.getType(), type)
                        && Objects.equals(old.getLabelZh(), item.labelZh() == null ? "" : item.labelZh().trim())
                        && Objects.equals(old.getStatus(), st)
                        && Objects.equals(old.getFrontendPath(), trimToNull(item.frontendPath()));
                if (same) {
                    unchangedUi.add(code);
                } else {
                    updatedUi.add(code);
                }
            }
        }

        Map<String, String> effectiveTypeByCode = new HashMap<>();
        Map<String, String> parentByCode = new HashMap<>();
        existingUi.forEach((c, u) -> {
            effectiveTypeByCode.put(c, u.getType());
            if (u.getParentId() != null) {
                existingUi.values().stream()
                        .filter(p -> Objects.equals(p.getId(), u.getParentId()))
                        .findFirst()
                        .ifPresent(p -> parentByCode.put(c, p.getCode()));
            }
        });
        declaredUiByCode.forEach((c, item) -> {
            if (item.type() != null) {
                effectiveTypeByCode.put(c, item.type().trim().toUpperCase(Locale.ROOT));
            }
            String pCode = item.parentCode() == null ? "" : item.parentCode().trim();
            if (pCode.isEmpty()) {
                parentByCode.remove(c);
            } else {
                parentByCode.put(c, pCode);
            }
        });

        if (!effectiveTypeByCode.containsKey("LOGIN")) {
            issues.add(new ManifestValidationIssue("UI_RESOURCE", "LOGIN", "系统必须包含顶层 LOGIN 根权限节点"));
        }
        for (Map.Entry<String, ManifestUiItem> entry : declaredUiByCode.entrySet()) {
            String c = entry.getKey();
            String pCode = parentByCode.get(c);
            if (pCode == null) {
                if (!"LOGIN".equals(c)) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "非 LOGIN 节点必须指定上级 parentCode"));
                }
            } else {
                if ("LOGIN".equals(c)) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "顶层 LOGIN 根节点不能设置 parentCode"));
                } else if (!effectiveTypeByCode.containsKey(pCode)) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "引用的上级父节点不存在: " + pCode));
                } else if ("BUTTON".equals(effectiveTypeByCode.get(pCode))) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "上级父节点 " + pCode + " 为 BUTTON，不能挂载子节点"));
                }
            }
        }
        for (String c : declaredUiByCode.keySet()) {
            Set<String> seen = new HashSet<>();
            String cur = c;
            while (cur != null) {
                if (!seen.add(cur)) {
                    issues.add(new ManifestValidationIssue("UI_RESOURCE", c, "父子引用关系形成环路"));
                    break;
                }
                cur = parentByCode.get(cur);
            }
        }

        List<String> untouchedExistingUi = existingUi.keySet().stream()
                .filter(c -> !declaredUiByCode.containsKey(c))
                .toList();

        Set<String> seenOpIds = new HashSet<>();
        Set<String> seenRoutes = new HashSet<>();
        List<String> addedApi = new ArrayList<>();
        List<String> updatedApi = new ArrayList<>();
        int totalMappings = 0;

        for (ManifestApiItem api : apiList) {
            String opId = api.operationId() == null ? "" : api.operationId().trim();
            if (opId.isEmpty()) {
                issues.add(new ManifestValidationIssue("API_OPERATION", "(空operationId)", "operationId 不能为空"));
                continue;
            }
            if (!seenOpIds.add(opId)) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "清单中存在重复的 operationId"));
                continue;
            }
            String method = api.method() == null ? "" : api.method().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_HTTP_METHODS.contains(method)) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "HTTP 方法必须为 GET/POST/PUT/PATCH/DELETE"));
            }
            String path = api.pathTemplate() == null ? "" : api.pathTemplate().trim();
            if (path.isEmpty() || !path.startsWith("/")) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "pathTemplate 必须以 / 开头"));
            }
            if (!seenRoutes.add(method + " " + path)) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "清单内存在重复的 HTTP 方法与路径模板: " + method + " " + path));
            }
            String policy = api.accessPolicy() == null ? "" : api.accessPolicy().trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_ACCESS_POLICIES.contains(policy)) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "accessPolicy 必须为 PUBLIC、AUTHENTICATED 或 PROTECTED"));
            }
            boolean enabled = api.status() == null || api.status().isBlank() || "ENABLED".equalsIgnoreCase(api.status().trim());
            List<String> uiCodes = api.boundUiCodes() == null ? List.of() : api.boundUiCodes().stream()
                    .filter(c -> c != null && !c.isBlank())
                    .map(String::trim)
                    .distinct()
                    .toList();
            totalMappings += uiCodes.size();

            if (!"PROTECTED".equals(policy) && !uiCodes.isEmpty()) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, policy + " 接口不适用界面节点映射，boundUiCodes 须为空"));
            }
            if ("PROTECTED".equals(policy) && enabled && uiCodes.isEmpty()) {
                issues.add(new ManifestValidationIssue("API_OPERATION", opId, "启用态 PROTECTED 接口必须至少关联一个 MENU 或 BUTTON 节点"));
            }
            for (String uc : uiCodes) {
                String t = effectiveTypeByCode.get(uc);
                if (t == null) {
                    issues.add(new ManifestValidationIssue("API_OPERATION", opId, "关联的 UI 权限编码不存在: " + uc));
                } else if ("DIRECTORY".equals(t)) {
                    issues.add(new ManifestValidationIssue("API_OPERATION", opId, "关联的 UI 节点 " + uc + " 为 DIRECTORY，不可作为授权来源"));
                }
            }

            if (existingApi.containsKey(opId)) {
                updatedApi.add(opId);
            } else {
                addedApi.add(opId);
            }
        }

        return new ManifestPreviewResult(
                sys.getCode(),
                issues.isEmpty(),
                List.copyOf(addedUi),
                List.copyOf(updatedUi),
                List.copyOf(unchangedUi),
                List.copyOf(untouchedExistingUi),
                List.copyOf(addedApi),
                List.copyOf(updatedApi),
                totalMappings,
                List.copyOf(issues));
    }

    /**
     * 将清单声明的 UI 权限节点按“父节点先于子节点”拓扑排序，保证单事务自顶向下插入与解析 {@code parentId}。
     *
     * <p>职责：消除客户端清单 JSON 节点书写顺序对父键解析的影响（GRASP：纯虚构/算法辅助）。
     */
    private static List<ManifestUiItem> topologicalOrderManifestUi(
            List<ManifestUiItem> items,
            Set<String> preExistingCodes) {
        List<ManifestUiItem> ordered = new ArrayList<>(items.size());
        Set<String> resolved = new HashSet<>(preExistingCodes);
        Deque<ManifestUiItem> queue = new ArrayDeque<>(items);
        int guard = items.size() * items.size() + 10;
        while (!queue.isEmpty() && guard-- > 0) {
            ManifestUiItem cur = queue.pollFirst();
            String p = cur.parentCode() == null ? "" : cur.parentCode().trim();
            if (p.isEmpty() || resolved.contains(p)) {
                ordered.add(cur);
                resolved.add(cur.code().trim());
            } else {
                queue.addLast(cur);
            }
        }
        ordered.addAll(queue);
        return ordered;
    }

    /**
     * 计算指定角色或用户直接角色种子集合在目标系统的每个 UI 节点上的全部继承路径（区分有效路径与因停用断开的路径）及关联 API。
     *
     * <p>职责：统一承载角色赋权页右侧权限来源面板与用户有效权限页的多路径溯源计算（GRASP：信息专家）。
     */
    private List<NodeProvenanceDetailItem> computeProvenanceNodes(
            SystemEntity sys,
            Collection<Long> seedRoleIds,
            boolean subjectActive,
            Map<Long, RoleEntity> rolesById,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> adj) {
        Map<Long, List<List<Long>>> allPathsByRole = enumerateAllSimplePaths(seedRoleIds, adj);
        Map<Long, Set<Long>> directByRole = hmacSupport.loadVerifiedDirectGrantsBySystem(sys.getId());
        Set<Long> seedSet = new HashSet<>(seedRoleIds);

        Set<Long> enabledSeeds = seedRoleIds.stream()
                .filter(enabledRoleIds::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> enabledClosure = (subjectActive && "ENABLED".equals(sys.getStatus()))
                ? RbacDerivationAlgorithms.computeEnabledClosure(enabledSeeds, enabledRoleIds, adj)
                : Set.of();
        Set<Long> rawEnabledUnion = new LinkedHashSet<>();
        for (Long rid : enabledClosure) {
            rawEnabledUnion.addAll(directByRole.getOrDefault(rid, Set.of()));
        }
        Map<Long, UiNodeSpec> uiSpecs = snapshotLoader.loadSystemUiNodes(sys.getId());
        Set<Long> effectiveUiIds = (subjectActive && "ENABLED".equals(sys.getStatus()))
                ? RbacDerivationAlgorithms.computeEffectiveUiIds(rawEnabledUnion, uiSpecs)
                : Set.of();

        List<UiResourceEntity> uiEntities = uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId());
        Map<Long, UiResourceEntity> uiById = uiEntities.stream()
                .collect(Collectors.toMap(UiResourceEntity::getId, u -> u));
        Map<Long, ApiOperationEntity> apiById = apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId()).stream()
                .collect(Collectors.toMap(ApiOperationEntity::getId, a -> a));
        Map<Long, List<BoundApiSummaryItem>> apisByUi = new HashMap<>();
        for (UiApiMappingEntity m : uiApiMappingRepo.findByIdSystemId(sys.getId())) {
            ApiOperationEntity api = apiById.get(m.getId().getApiOperationId());
            if (api != null) {
                apisByUi.computeIfAbsent(m.getId().getUiResourceId(), k -> new ArrayList<>())
                        .add(toBoundApiSummary(api));
            }
        }

        List<NodeProvenanceDetailItem> result = new ArrayList<>(uiEntities.size());
        for (UiResourceEntity ui : uiEntities) {
            boolean ancestorDis = hasDisabledAncestor(ui, uiById);
            boolean directlyGranted = seedSet.stream()
                    .anyMatch(rid -> directByRole.getOrDefault(rid, Set.of()).contains(ui.getId()));
            boolean effectivelyGranted = effectiveUiIds.contains(ui.getId());

            List<ProvenancePathItem> pathItems = new ArrayList<>();
            for (Map.Entry<Long, List<List<Long>>> entry : allPathsByRole.entrySet()) {
                long holderRoleId = entry.getKey();
                if (!directByRole.getOrDefault(holderRoleId, Set.of()).contains(ui.getId())) {
                    continue;
                }
                for (List<Long> idPath : entry.getValue()) {
                    List<String> codes = new ArrayList<>(idPath.size());
                    String disabledRoleHint = null;
                    for (Long rid : idPath) {
                        RoleEntity r = rolesById.get(rid);
                        codes.add(r != null ? r.getCode() : String.valueOf(rid));
                        if (disabledRoleHint == null && (r == null || !"ENABLED".equals(r.getStatus()))) {
                            disabledRoleHint = "角色「" + (r != null ? r.getName() + " (" + r.getCode() + ")" : rid) + "」已停用";
                        }
                    }
                    String brokenReason = disabledRoleHint;
                    if (brokenReason == null && !subjectActive) {
                        brokenReason = "用户账号当前未处于活跃态";
                    }
                    if (brokenReason == null && !"ENABLED".equals(sys.getStatus())) {
                        brokenReason = "业务系统当前已停用";
                    }
                    if (brokenReason == null && !"ENABLED".equals(ui.getStatus())) {
                        brokenReason = "该权限节点自身已停用";
                    }
                    if (brokenReason == null && ancestorDis) {
                        brokenReason = "上级目录或父菜单已停用";
                    }
                    if (brokenReason == null && !effectivelyGranted) {
                        brokenReason = "缺少顶层 LOGIN 或上级父菜单有效授权";
                    }
                    pathItems.add(new ProvenancePathItem(List.copyOf(codes), brokenReason == null, brokenReason));
                }
            }

            result.add(new NodeProvenanceDetailItem(
                    ui.getId(),
                    ui.getParentId(),
                    ui.getType(),
                    ui.getCode(),
                    ui.getLabelZh(),
                    ui.getStatus(),
                    ancestorDis,
                    directlyGranted,
                    effectivelyGranted,
                    List.copyOf(pathItems),
                    List.copyOf(apisByUi.getOrDefault(ui.getId(), List.of()))));
        }
        return List.copyOf(result);
    }

    /**
     * 在全局角色继承有向图中枚举从起始角色集合出发的全部无环简单路径（包含途经已停用角色的路径以支持断路诊断）。
     *
     * <p>职责：纯内存深度优先遍历所有可达路径，使用当前栈集合防御异常环路。
     */
    private static Map<Long, List<List<Long>>> enumerateAllSimplePaths(
            Collection<Long> seedRoleIds,
            Map<Long, Set<Long>> adj) {
        Map<Long, List<List<Long>>> result = new LinkedHashMap<>();
        for (Long seed : seedRoleIds) {
            if (seed == null) {
                continue;
            }
            List<Long> stack = new ArrayList<>();
            Set<Long> onPath = new HashSet<>();
            dfsSimplePaths(seed, adj, stack, onPath, result);
        }
        return result;
    }

    /**
     * 深度优先递归收集从当前角色节点向下级角色的简单路径。
     *
     * <p>职责：本类的路径枚举递归辅助方法，不引入外部副作用。
     */
    private static void dfsSimplePaths(
            long current,
            Map<Long, Set<Long>> adj,
            List<Long> stack,
            Set<Long> onPath,
            Map<Long, List<List<Long>>> out) {
        if (!onPath.add(current)) {
            return;
        }
        stack.add(current);
        out.computeIfAbsent(current, k -> new ArrayList<>()).add(List.copyOf(stack));
        for (Long junior : adj.getOrDefault(current, Set.of())) {
            dfsSimplePaths(junior, adj, stack, onPath, out);
        }
        stack.remove(stack.size() - 1);
        onPath.remove(current);
    }

    /**
     * 计算部门准入角色白名单变更前后的增删差异及受联动回收影响的本部门在职成员明细。
     *
     * <p>职责：提供部门角色准入修改前的准确影响评估（GRASP：信息专家）。
     */
    private DepartmentAllowedRolesPreviewResult computeAllowedRolesPreview(
            DepartmentEntity dept,
            Set<Long> targetRoleIds) {
        Map<Long, RoleEntity> rolesById = loadRolesMap();
        Set<Long> currentIds = departmentAllowedRoleRepo.findByDepartmentId(dept.getId()).stream()
                .map(DepartmentAllowedRoleEntity::getRoleId)
                .collect(Collectors.toCollection(TreeSet::new));

        List<SimpleRoleRef> added = targetRoleIds.stream()
                .filter(id -> !currentIds.contains(id))
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(this::toSimpleRoleRef)
                .toList();
        Set<Long> removedIds = currentIds.stream()
                .filter(id -> !targetRoleIds.contains(id))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<SimpleRoleRef> removed = removedIds.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(this::toSimpleRoleRef)
                .toList();

        List<AffectedDepartmentMemberItem> affectedMembers = new ArrayList<>();
        if (!removedIds.isEmpty()) {
            for (UserEntity member : userRepo.findByDepartmentIdAndStatusNot(dept.getId(), "DELETED")) {
                hmacSupport.verifyUserIntegrity(member);
                List<String> revokedCodes = hmacSupport.loadVerifiedUserRoles(member.getId()).stream()
                        .map(UserRoleEntity::getRoleId)
                        .filter(removedIds::contains)
                        .map(rolesById::get)
                        .filter(Objects::nonNull)
                        .map(RoleEntity::getCode)
                        .toList();
                if (!revokedCodes.isEmpty()) {
                    affectedMembers.add(new AffectedDepartmentMemberItem(
                            member.getId(),
                            member.getUsername(),
                            hmacSupport.decryptUserName(member),
                            revokedCodes));
                }
            }
        }
        return new DepartmentAllowedRolesPreviewResult(
                dept.getId(), dept.getName(), added, removed, List.copyOf(affectedMembers));
    }

    /**
     * 组装完整单根部门树节点列表（含子部门数、活跃用户数、管辖标记与准入角色列表）。
     *
     * <p>职责：在内存中一次性聚合部门树统计信息，避免逐节点 N+1 SQL 查询。
     */
    private List<DepartmentTreeNodeItem> buildAllDepartmentTreeItems(OperatorContext actor) {
        List<DepartmentEntity> depts = departmentRepo.findAll().stream()
                .sorted(Comparator.comparing(DepartmentEntity::getId))
                .toList();
        Map<Long, Integer> childCounts = new HashMap<>();
        Map<Long, Integer> enabledChildCounts = new HashMap<>();
        for (DepartmentEntity d : depts) {
            if (d.getParentId() != null) {
                childCounts.merge(d.getParentId(), 1, Integer::sum);
                if ("ENABLED".equals(d.getStatus())) {
                    enabledChildCounts.merge(d.getParentId(), 1, Integer::sum);
                }
            }
        }
        Map<Long, Integer> activeUsersByDept = new HashMap<>();
        Map<Long, Integer> totalUsersByDept = new HashMap<>();
        for (UserEntity u : userRepo.findAll()) {
            totalUsersByDept.merge(u.getDepartmentId(), 1, Integer::sum);
            if ("ACTIVE".equals(u.getStatus())) {
                activeUsersByDept.merge(u.getDepartmentId(), 1, Integer::sum);
            }
        }
        Map<Long, RoleEntity> rolesById = loadRolesMap();
        Map<Long, List<SimpleRoleRef>> allowedByDept = loadAllowedRoleRefsByDept(rolesById);

        List<DepartmentTreeNodeItem> result = new ArrayList<>(depts.size());
        for (DepartmentEntity d : depts) {
            result.add(new DepartmentTreeNodeItem(
                    d.getId(),
                    d.getParentId(),
                    d.getCode(),
                    d.getName(),
                    d.getPath(),
                    d.getStatus(),
                    d.getVersion(),
                    childCounts.getOrDefault(d.getId(), 0),
                    enabledChildCounts.getOrDefault(d.getId(), 0),
                    activeUsersByDept.getOrDefault(d.getId(), 0),
                    totalUsersByDept.getOrDefault(d.getId(), 0),
                    d.getPath() != null && d.getPath().startsWith(actor.departmentPath()),
                    allowedByDept.getOrDefault(d.getId(), List.of())));
        }
        return List.copyOf(result);
    }

    /**
     * 校验约束规则草稿引用的全部角色 ID 与同系统非 {@code DIRECTORY} UI 资源 ID 真实存在。
     *
     * <p>职责：在编辑约束规则落库前做引用完整性快检（GRASP：信息专家）。
     */
    private void validateConstraintReferencedMembers(long systemId, ConstraintRuleSpec spec) {
        Map<Long, RoleEntity> roles = loadRolesMap();
        Set<Long> referencedRoles = new LinkedHashSet<>();
        if (spec.targetRoleId() != null) {
            referencedRoles.add(spec.targetRoleId());
        }
        if (spec.antecedentRoleId() != null) {
            referencedRoles.add(spec.antecedentRoleId());
        }
        referencedRoles.addAll(spec.memberRoleIds());
        referencedRoles.addAll(spec.consequentRoleIds());
        for (Long rid : referencedRoles) {
            if (!roles.containsKey(rid)) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "约束引用的角色不存在: " + rid);
            }
        }

        Map<Long, UiNodeSpec> uiNodes = snapshotLoader.loadSystemUiNodes(systemId);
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

    /**
     * 持久化约束规则的角色成员子表与 UI 资源成员子表记录。
     *
     * <p>职责：封装约束成员子表行构建与落盘（GRASP：创建者）。
     */
    private void persistConstraintMembers(long constraintId, long systemId, ConstraintRuleSpec spec) {
        if (spec.targetRoleId() != null) {
            constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, spec.targetRoleId(), "TARGET"));
        }
        if (spec.antecedentRoleId() != null) {
            constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, spec.antecedentRoleId(), "ANTECEDENT"));
        }
        for (Long rid : spec.memberRoleIds()) {
            constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, rid, "MEMBER"));
        }
        for (Long rid : spec.consequentRoleIds()) {
            constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(constraintId, rid, "CONSEQUENT"));
        }
        if (spec.targetUiResourceId() != null) {
            constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, spec.targetUiResourceId(), "TARGET"));
        }
        if (spec.antecedentUiResourceId() != null) {
            constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, spec.antecedentUiResourceId(), "ANTECEDENT"));
        }
        for (Long uid : spec.memberUiResourceIds()) {
            constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, uid, "MEMBER"));
        }
        for (Long uid : spec.consequentUiResourceIds()) {
            constraintUiMemberRepo.save(new ConstraintUiMemberEntity(constraintId, systemId, uid, "CONSEQUENT"));
        }
        constraintRoleMemberRepo.flush();
        constraintUiMemberRepo.flush();
    }

    /**
     * 将业务系统实体与其资源计数、六类约束开关聚合为 {@link SystemSummaryItem}。
     *
     * <p>职责：遵循本类的只读数据视图组装职责。
     */
    private SystemSummaryItem toSystemSummary(SystemEntity sys) {
        Map<String, Boolean> switches = new LinkedHashMap<>();
        for (SystemConstraintSwitchEntity sw : switchRepo.findByIdSystemId(sys.getId())) {
            switches.put(sw.getId().getCategory(), sw.isEnabled());
        }
        return new SystemSummaryItem(
                sys.getId(),
                sys.getCode(),
                sys.getName(),
                sys.getStatus(),
                sys.getSystemGrantVersion(),
                sys.getVersion(),
                uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId()).size(),
                apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId()).size(),
                constraintRepo.findBySystemIdOrderByIdAsc(sys.getId()).size(),
                Map.copyOf(switches));
    }

    /**
     * 将已验签用户实体转换为面向管理工作台的脱敏 {@link UserAdminItem}。
     *
     * <p>职责：遵循本类的解密脱敏边界投影职责。
     */
    private UserAdminItem toUserAdminItem(
            OperatorContext actor,
            UserEntity user,
            DepartmentEntity dept,
            Map<Long, RoleEntity> rolesById,
            List<SimpleRoleRef> deptAllowedRoles) {
        List<SimpleRoleRef> directRoles = hmacSupport.loadVerifiedUserRoles(user.getId()).stream()
                .map(UserRoleEntity::getRoleId)
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(this::toSimpleRoleRef)
                .toList();
        return new UserAdminItem(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                hmacSupport.decryptUserName(user),
                hmacSupport.decryptUserNumberOrUsername(user),
                hmacSupport.decryptMaskedUserPhone(user),
                dept.getId(),
                dept.getCode(),
                dept.getName(),
                dept.getPath(),
                user.getStatus(),
                user.isMustChangePassword(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                user.getVersion(),
                user.getCreatedAt(),
                dept.getPath() != null && dept.getPath().startsWith(actor.departmentPath()),
                directRoles,
                deptAllowedRoles);
    }

    /**
     * 按主键重新提取单个 UI 节点目录视图。
     *
     * <p>职责：供写操作完成后返回带最新祖先状态与绑定 API 的单节点视图。
     */
    private UiResourceCatalogItem findUiCatalogItemOrThrow(SystemEntity sys, long resourceId) {
        return assembleSystemResourceCatalog(sys).uiNodes().stream()
                .filter(n -> n.id() == resourceId)
                .findFirst()
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "UI 权限节点不存在"));
    }

    /**
     * 按主键重新提取单个后端 API 操作目录视图。
     *
     * <p>职责：供写操作完成后返回带最新绑定列表的单接口视图。
     */
    private ApiOperationCatalogItem findApiCatalogItemOrThrow(SystemEntity sys, long apiId) {
        return assembleSystemResourceCatalog(sys).apiOperations().stream()
                .filter(a -> a.id() == apiId)
                .findFirst()
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.NOT_FOUND, "后端 API 操作不存在"));
    }

    /**
     * 加载按主键升序排列的角色映射表。
     *
     * <p>职责：遵循本类的批量预加载辅助职责。
     */
    private Map<Long, RoleEntity> loadRolesMap() {
        return roleRepo.findAllByOrderByIdAsc().stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> r, (a, b) -> a, LinkedHashMap::new));
    }

    /**
     * 批量加载全部部门的准入角色引用列表映射。
     *
     * <p>职责：消除部门树与用户列表查询中的逐部门准入查询。
     */
    private Map<Long, List<SimpleRoleRef>> loadAllowedRoleRefsByDept(Map<Long, RoleEntity> rolesById) {
        Map<Long, List<SimpleRoleRef>> map = new HashMap<>();
        for (DepartmentAllowedRoleEntity row : departmentAllowedRoleRepo.findAll()) {
            RoleEntity role = rolesById.get(row.getRoleId());
            if (role != null) {
                map.computeIfAbsent(row.getDepartmentId(), k -> new ArrayList<>()).add(toSimpleRoleRef(role));
            }
        }
        return map;
    }

    /** 将角色实体映射为简要引用项（边界投影辅助方法）。 */
    private SimpleRoleRef toSimpleRoleRef(RoleEntity r) {
        return new SimpleRoleRef(r.getId(), r.getCode(), r.getName(), r.getStatus());
    }

    /** 将角色实体映射为全局角色节点项（边界投影辅助方法）。 */
    private static RoleNodeItem toRoleNodeItem(RoleEntity r) {
        return new RoleNodeItem(
                r.getId(), r.getCode(), r.getName(), r.getDescription(),
                r.getStatus(), r.isBuiltin(), r.getClosureVersion(), r.getVersion());
    }

    /** 将后端 API 实体映射为绑定摘要项（边界投影辅助方法）。 */
    private BoundApiSummaryItem toBoundApiSummary(ApiOperationEntity a) {
        return new BoundApiSummaryItem(
                a.getId(), a.getOperationId(), a.getMethod(), a.getPathTemplate(), a.getAccessPolicy(), a.isEnabled());
    }

    /** 校验非空白字符串并返回去首尾空白结果（快检辅助方法）。 */
    private static String requireNonBlank(String val, String errZh) {
        if (val == null || val.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, errZh);
        }
        return val.trim();
    }

    /** 将空白字符串规范化为 {@code null}（字符串清洗辅助方法）。 */
    private static String trimToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }

    /** 当字符串为空白时返回默认值（字符串清洗辅助方法）。 */
    private static String blankToDefault(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    /** 规范化并校验有限字符串取值集合（快检辅助方法）。 */
    private static String normalizeEnumValue(String raw, Set<String> allowed, String errZh) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, errZh);
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(up)) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, errZh);
        }
        return up;
    }

    /** 规范化后端 API 路径模板并确保以 {@code /} 开头（快检辅助方法）。 */
    private static String normalizePathTemplate(String raw) {
        String p = requireNonBlank(raw, "接口路径模板 pathTemplate 不能为空").replaceAll("/+", "/");
        if (!p.startsWith("/")) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "接口路径模板必须以 / 开头");
        }
        if (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /** 核对实体当前乐观锁版本与客户端提交的预期版本号（并发保护辅助方法）。 */
    private static void assertExpectedVersion(long actual, long expected, String errZh) {
        if (actual != expected) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, errZh);
        }
    }

    /** 解析约束维度枚举（快检辅助方法）。 */
    private static ConstraintDimension parseDimension(String raw) {
        try {
            return ConstraintDimension.valueOf(requireNonBlank(raw, "约束维度不能为空").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束维度: " + raw);
        }
    }

    /** 解析约束种类枚举（快检辅助方法）。 */
    private static ConstraintKind parseKind(String raw) {
        try {
            return ConstraintKind.valueOf(requireNonBlank(raw, "约束种类不能为空").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "非法约束种类: " + raw);
        }
    }
}
