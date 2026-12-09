package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentAllowedRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.GrantVersionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleUiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiApiMappingEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.AuditLogJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRoleMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintUiMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleHierarchyJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiApiMappingJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentAllowedRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.GrantVersionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserRoleJpaRepository;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.AuditLogViewEntry;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.ApiMappingSpec;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.RowIntegrityMacPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 共享基础设施持久化底座（遵循 {@code shared-controller-backends}：基础设施底座共享，上层业务职责分配独立）：
 * <ul>
 *   <li>对 {@code sys_user}、{@code sys_user_role}、{@code sys_role_ui_resource} 执行强制 HMAC-SHA256 验签与重签；</li>
 *   <li>管理三级作用域并发锁（单行乐观锁 / 角色或会话行悲观锁 / 全局继承图与超管底线 {@code sys_grant_version} 协调锁）；</li>
 *   <li>组装 RBAC2 统一评估上下文快照、守护最后一位有效可操作 {@code SUPER_ADMIN}、同事务写 {@code sys_audit_log} 及 {@code afterCommit} 缓存精确淘汰。</li>
 * </ul>
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SharedRbacPersistenceSupport {

    private final SystemJpaRepository systemRepo;
    private final SystemConstraintSwitchJpaRepository switchRepo;
    private final DepartmentJpaRepository departmentRepo;
    private final DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo;
    private final UserJpaRepository userRepo;
    private final UserRoleJpaRepository userRoleRepo;
    private final RoleJpaRepository roleRepo;
    private final RoleHierarchyJpaRepository hierarchyRepo;
    private final RoleUiResourceJpaRepository roleUiRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintRoleMemberJpaRepository constraintRoleMemberRepo;
    private final ConstraintUiMemberJpaRepository constraintUiMemberRepo;
    private final SessionJpaRepository sessionRepo;
    private final SessionActiveRoleJpaRepository sessionActiveRoleRepo;
    private final UiResourceJpaRepository uiResourceRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final UiApiMappingJpaRepository uiApiMappingRepo;
    private final TokenRevocationJpaRepository tokenRevocationRepo;
    private final GrantVersionJpaRepository grantVersionRepo;
    private final AuditLogJpaRepository auditLogRepo;
    private final FieldEncryptionPort fieldEncryptionPort;
    private final RowIntegrityMacPort rowIntegrityMacPort;
    private final ConstraintEvaluatorRegistry constraintEvaluatorRegistry;
    private final ScopedAuthzSnapshotCacheAdapter snapshotCache;
    private final OperationalLogPort operationalLogPort;
    private final CurrentOperatorProvider operatorProvider;
    private final CacheManager cacheManager;
    private final ObjectMapper objectMapper;

    public SharedRbacPersistenceSupport(
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            DepartmentJpaRepository departmentRepo,
            DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo,
            UserJpaRepository userRepo,
            UserRoleJpaRepository userRoleRepo,
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            TokenRevocationJpaRepository tokenRevocationRepo,
            GrantVersionJpaRepository grantVersionRepo,
            AuditLogJpaRepository auditLogRepo,
            FieldEncryptionPort fieldEncryptionPort,
            RowIntegrityMacPort rowIntegrityMacPort,
            ConstraintEvaluatorRegistry constraintEvaluatorRegistry,
            ScopedAuthzSnapshotCacheAdapter snapshotCache,
            OperationalLogPort operationalLogPort,
            CurrentOperatorProvider operatorProvider,
            CacheManager cacheManager,
            ObjectMapper objectMapper) {
        this.systemRepo = systemRepo;
        this.switchRepo = switchRepo;
        this.departmentRepo = departmentRepo;
        this.departmentAllowedRoleRepo = departmentAllowedRoleRepo;
        this.userRepo = userRepo;
        this.userRoleRepo = userRoleRepo;
        this.roleRepo = roleRepo;
        this.hierarchyRepo = hierarchyRepo;
        this.roleUiRepo = roleUiRepo;
        this.constraintRepo = constraintRepo;
        this.constraintRoleMemberRepo = constraintRoleMemberRepo;
        this.constraintUiMemberRepo = constraintUiMemberRepo;
        this.sessionRepo = sessionRepo;
        this.sessionActiveRoleRepo = sessionActiveRoleRepo;
        this.uiResourceRepo = uiResourceRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.uiApiMappingRepo = uiApiMappingRepo;
        this.tokenRevocationRepo = tokenRevocationRepo;
        this.grantVersionRepo = grantVersionRepo;
        this.auditLogRepo = auditLogRepo;
        this.fieldEncryptionPort = fieldEncryptionPort;
        this.rowIntegrityMacPort = rowIntegrityMacPort;
        this.constraintEvaluatorRegistry = constraintEvaluatorRegistry;
        this.snapshotCache = snapshotCache;
        this.operationalLogPort = operationalLogPort;
        this.operatorProvider = operatorProvider;
        this.cacheManager = cacheManager;
        this.objectMapper = objectMapper;
    }

    public SystemJpaRepository systemRepo() { return systemRepo; }
    public SystemConstraintSwitchJpaRepository switchRepo() { return switchRepo; }
    public DepartmentJpaRepository departmentRepo() { return departmentRepo; }
    public DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo() { return departmentAllowedRoleRepo; }

    public void lockAndBumpGlobalGrantVersionIfPresentOrInsert(GrantVersionEntity seed) {
        if (!grantVersionRepo.existsById((short) 1)) {
            grantVersionRepo.save(seed);
        }
    }

    public void saveDepartmentAllowedRole(DepartmentAllowedRoleEntity entity) {
        departmentAllowedRoleRepo.save(entity);
    }
    public UserJpaRepository userRepo() { return userRepo; }
    public UserRoleJpaRepository userRoleRepo() { return userRoleRepo; }
    public RoleJpaRepository roleRepo() { return roleRepo; }
    public RoleHierarchyJpaRepository hierarchyRepo() { return hierarchyRepo; }
    public RoleUiResourceJpaRepository roleUiRepo() { return roleUiRepo; }
    public ConstraintRuleJpaRepository constraintRepo() { return constraintRepo; }
    public ConstraintRoleMemberJpaRepository constraintRoleMemberRepo() { return constraintRoleMemberRepo; }
    public ConstraintUiMemberJpaRepository constraintUiMemberRepo() { return constraintUiMemberRepo; }
    public SessionJpaRepository sessionRepo() { return sessionRepo; }
    public SessionActiveRoleJpaRepository sessionActiveRoleRepo() { return sessionActiveRoleRepo; }
    public UiResourceJpaRepository uiResourceRepo() { return uiResourceRepo; }
    public ApiOperationJpaRepository apiOperationRepo() { return apiOperationRepo; }
    public UiApiMappingJpaRepository uiApiMappingRepo() { return uiApiMappingRepo; }
    public TokenRevocationJpaRepository tokenRevocationRepo() { return tokenRevocationRepo; }
    public AuditLogJpaRepository auditLogRepo() { return auditLogRepo; }
    public FieldEncryptionPort fieldEncryptionPort() { return fieldEncryptionPort; }
    public RowIntegrityMacPort rowIntegrityMacPort() { return rowIntegrityMacPort; }
    public ConstraintEvaluatorRegistry constraintEvaluatorRegistry() { return constraintEvaluatorRegistry; }
    public ScopedAuthzSnapshotCacheAdapter snapshotCache() { return snapshotCache; }

    /**
     * 责任：获取 L3 全局继承图与最后超管底线短事务协调锁（{@code SELECT ... FROM sys_grant_version WHERE id=1 FOR UPDATE}）。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。仅在跨角色继承图变迁、系统级静态约束启用或超管缩权时调用，避免普通写操作全局串行。
     */
    public long lockAndBumpGlobalGrantVersion() {
        GrantVersionEntity row = grantVersionRepo.lockSingleton()
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE, "sys_grant_version(id=1) 未初始化"));
        row.setVersion(row.getVersion() + 1);
        grantVersionRepo.saveAndFlush(row);
        return row.getVersion();
    }

    /** 责任：对用户行执行强制 HMAC-SHA256 完整性验签，失配立即 503 Fail-closed。 */
    public void verifyUserIntegrity(UserEntity user) {
        rowIntegrityMacPort.verifyUserRowOrFailClosed(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                user.getPasswordHash(),
                user.getNameCiphertext(),
                user.getNameNonce(),
                user.getNoCiphertext(),
                user.getNoNonce(),
                user.getPhoneCiphertext(),
                user.getPhoneNonce(),
                user.getPiiKeyVersion(),
                user.getDepartmentId(),
                user.getStatus(),
                user.getTokenVersion(),
                user.getUserRoleVersion(),
                user.isMustChangePassword(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                user.getCreatedAt(),
                user.getIntegrityMac(),
                user.getMacKeyVersion());
    }

    /** 责任：重算并回填用户行的 HMAC-SHA256 签名。 */
    public void resignUserRow(UserEntity user) {
        String keyVer = rowIntegrityMacPort.currentMacKeyVersion();
        user.setMacKeyVersion(keyVer);
        user.setIntegrityMac(rowIntegrityMacPort.signUserRow(
                user.getSubject(),
                user.getUsername(),
                user.getPasswordHash(),
                user.getNameCiphertext(),
                user.getNameNonce(),
                user.getNoCiphertext(),
                user.getNoNonce(),
                user.getPhoneCiphertext(),
                user.getPhoneNonce(),
                user.getPiiKeyVersion(),
                user.getDepartmentId(),
                user.getStatus(),
                user.getTokenVersion(),
                user.getUserRoleVersion(),
                user.isMustChangePassword(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                user.getCreatedAt(),
                keyVer));
    }

    /** 责任：加载指定用户的直接角色关系并逐行校验 HMAC-SHA256 防篡改签名。 */
    public List<UserRoleEntity> loadVerifiedUserRoles(long userId) {
        List<UserRoleEntity> rows = userRoleRepo.findByUserId(userId);
        for (UserRoleEntity r : rows) {
            rowIntegrityMacPort.verifyUserRoleOrFailClosed(
                    r.getUserId(), r.getRoleId(), r.getAssignedBy(), r.getAssignedAt(),
                    r.getIntegrityMac(), r.getMacKeyVersion());
        }
        return rows;
    }

    /** 责任：加载指定系统的全部角色直接 UI 授权关系并逐行校验 HMAC-SHA256 签名。 */
    public Map<Long, Set<Long>> loadVerifiedDirectGrantsBySystem(long systemId) {
        List<RoleUiResourceEntity> rows = roleUiRepo.findByIdSystemId(systemId);
        Map<Long, Set<Long>> byRole = new HashMap<>();
        for (RoleUiResourceEntity g : rows) {
            rowIntegrityMacPort.verifyRoleUiGrantOrFailClosed(
                    g.getId().getSystemId(),
                    g.getId().getRoleId(),
                    g.getId().getUiResourceId(),
                    g.getGrantedAt(),
                    g.getIntegrityMac(),
                    g.getMacKeyVersion());
            byRole.computeIfAbsent(g.getId().getRoleId(), k -> new LinkedHashSet<>())
                    .add(g.getId().getUiResourceId());
        }
        return byRole;
    }

    /** 责任：读取全局角色继承邻接表（senior -> Set<junior>）。 */
    public Map<Long, Set<Long>> loadGlobalAdjacency() {
        Map<Long, Set<Long>> adj = new HashMap<>();
        for (RoleHierarchyEntity edge : hierarchyRepo.findAll()) {
            adj.computeIfAbsent(edge.getId().getSeniorRoleId(), k -> new LinkedHashSet<>())
                    .add(edge.getId().getJuniorRoleId());
        }
        return adj;
    }

    /** 责任：读取指定系统已开启的约束类别集合（{@code USER_ROLE_CARDINALITY} 等 6 类）。 */
    public Set<String> loadEnabledSwitchCategories(long systemId) {
        return switchRepo.findByIdSystemId(systemId).stream()
                .filter(SystemConstraintSwitchEntity::isEnabled)
                .map(s -> s.getId().getCategory())
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 责任：将持久化约束规则及角色/UI 成员表记录组装为纯领域规约 {@link ConstraintRuleSpec}。 */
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
        for (ConstraintRuleEntity r : rules) {
            specs.add(toRuleSpec(
                    system.getCode(),
                    r,
                    roleMembers.getOrDefault(r.getId(), List.of()),
                    uiMembers.getOrDefault(r.getId(), List.of())));
        }
        return List.copyOf(specs);
    }

    public ConstraintRuleSpec toRuleSpec(
            String systemCode,
            ConstraintRuleEntity r,
            List<ConstraintRoleMemberEntity> rMembers,
            List<ConstraintUiMemberEntity> uMembers) {
        Long targetRole = null;
        Set<Long> memberRoles = new LinkedHashSet<>();
        Long antecedentRole = null;
        Set<Long> consequentRoles = new LinkedHashSet<>();
        for (ConstraintRoleMemberEntity m : rMembers) {
            long rid = m.getId().getRoleId();
            if ("TARGET".equals(m.getMemberRole())) targetRole = rid;
            else if ("MEMBER".equals(m.getMemberRole())) memberRoles.add(rid);
            else if ("ANTECEDENT".equals(m.getMemberRole())) antecedentRole = rid;
            else if ("CONSEQUENT".equals(m.getMemberRole())) consequentRoles.add(rid);
        }
        Long targetUi = null;
        Set<Long> memberUis = new LinkedHashSet<>();
        Long antecedentUi = null;
        Set<Long> consequentUis = new LinkedHashSet<>();
        for (ConstraintUiMemberEntity m : uMembers) {
            long uid = m.getId().getUiResourceId();
            if ("TARGET".equals(m.getMemberRole())) targetUi = uid;
            else if ("MEMBER".equals(m.getMemberRole())) memberUis.add(uid);
            else if ("ANTECEDENT".equals(m.getMemberRole())) antecedentUi = uid;
            else if ("CONSEQUENT".equals(m.getMemberRole())) consequentUis.add(uid);
        }
        return new ConstraintRuleSpec(
                r.getId(),
                r.getSystemId(),
                systemCode,
                r.getCode(),
                r.getName(),
                r.getDescription(),
                ConstraintDimension.valueOf(r.getDimension()),
                ConstraintKind.valueOf(r.getKind()),
                r.getScope(),
                r.getMinCount(),
                r.getMaxCount(),
                "ENABLED".equals(r.getStatus()),
                r.getVersion(),
                targetRole,
                Set.copyOf(memberRoles),
                antecedentRole,
                Set.copyOf(consequentRoles),
                targetUi,
                Set.copyOf(memberUis),
                antecedentUi,
                Set.copyOf(consequentUis));
    }

    /** 责任：读取指定系统的 UI 节点映射表。 */
    public Map<Long, UiNodeSpec> loadSystemUiNodes(long systemId) {
        Map<Long, UiNodeSpec> map = new LinkedHashMap<>();
        for (UiResourceEntity e : uiResourceRepo.findBySystemIdOrderByIdAsc(systemId)) {
            map.put(e.getId(), new UiNodeSpec(
                    e.getId(), e.getParentId(), e.getType(), e.getCode(), e.getStatus(), e.isProtectedCore()));
        }
        return map;
    }

    /** 责任：读取指定系统受控 API 及 UI-API 映射集合。 */
    public List<ApiMappingSpec> loadSystemApiMappings(long systemId) {
        List<ApiOperationEntity> apis = apiOperationRepo.findBySystemIdOrderByIdAsc(systemId);
        Map<Long, Set<Long>> uiByApi = new HashMap<>();
        for (UiApiMappingEntity m : uiApiMappingRepo.findByIdSystemId(systemId)) {
            uiByApi.computeIfAbsent(m.getId().getApiOperationId(), k -> new LinkedHashSet<>())
                    .add(m.getId().getUiResourceId());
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
     * 责任：针对候选继承图 {@code candidateAdjacency} 与候选直接 UI 授权覆写，构建目标系统的完整静态约束评估上下文，
     * 并对全部已启用静态用户-角色约束与角色-权限约束执行多态合规校验。
     *
     * <p>若存在任何违规，立即抛出携带具体规则编码与中文名称的 {@code 409} 业务异常导致事务回滚。
     */
    public void assertAllEnabledSystemsStaticAndRolePermCompliant(
            Map<Long, Set<Long>> candidateAdjacency,
            Long overrideSystemId,
            Long overrideRoleId,
            Set<Long> overrideDirectUiIds,
            BusinessErrorCode violationCode) {
        List<RoleEntity> allRoles = roleRepo.findAllByOrderByIdAsc();
        Set<Long> enabledRoleIds = allRoles.stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Set<Long> allRoleIds = allRoles.stream().map(RoleEntity::getId).collect(Collectors.toUnmodifiableSet());

        // 加载全部非 DELETED 用户的经 HMAC 验签直接角色指派
        List<UserEntity> nonDeletedUsers = userRepo.findByStatusNot("DELETED");
        Map<Long, Set<Long>> staticUserClosures = new HashMap<>();
        Map<Long, Set<Long>> staticRoleHolders = new HashMap<>();
        for (UserEntity u : nonDeletedUsers) {
            verifyUserIntegrity(u);
            Set<Long> directRoles = loadVerifiedUserRoles(u.getId()).stream()
                    .map(UserRoleEntity::getRoleId)
                    .collect(Collectors.toSet());
            Set<Long> enabledClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                    directRoles, enabledRoleIds, candidateAdjacency);
            staticUserClosures.put(u.getId(), enabledClosure);
            // ROLE_HOLDER_COUNT 规则：目标角色自身 DISABLED 时仍保留其静态直接持有人计数，防恢复时超额
            Set<Long> holderClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                    directRoles, allRoleIds, candidateAdjacency);
            for (Long heldRoleId : holderClosure) {
                staticRoleHolders.computeIfAbsent(heldRoleId, k -> new HashSet<>()).add(u.getId());
            }
        }

        for (SystemEntity system : systemRepo.findAll()) {
            if (!"ENABLED".equals(system.getStatus())) {
                continue;
            }
            Set<String> enabledSwitches = loadEnabledSwitchCategories(system.getId());
            List<ConstraintRuleSpec> specs = loadSystemConstraintSpecs(system);
            if (specs.isEmpty()) {
                continue;
            }
            Map<Long, UiNodeSpec> uiNodes = loadSystemUiNodes(system.getId());
            Map<Long, Set<Long>> directGrants = new HashMap<>(loadVerifiedDirectGrantsBySystem(system.getId()));
            if (Objects.equals(overrideSystemId, system.getId()) && overrideRoleId != null) {
                directGrants.put(overrideRoleId, overrideDirectUiIds == null ? Set.of() : overrideDirectUiIds);
            }
            Map<Long, Set<Long>> roleEffectiveUi = new HashMap<>();
            for (Long roleId : enabledRoleIds) {
                Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                        List.of(roleId), enabledRoleIds, candidateAdjacency);
                Set<Long> rawUnion = new LinkedHashSet<>();
                for (Long r : closure) {
                    rawUnion.addAll(directGrants.getOrDefault(r, Set.of()));
                }
                roleEffectiveUi.put(roleId, RbacDerivationAlgorithms.computeEffectiveUiIds(rawUnion, uiNodes));
            }
            ConstraintEvaluationContext evalCtx = new ConstraintEvaluationContext(
                    system.getCode(),
                    enabledRoleIds,
                    staticUserClosures,
                    staticRoleHolders,
                    roleEffectiveUi,
                    Set.of(),
                    Set.of());
            List<ConstraintViolationDetail> violations = constraintEvaluatorRegistry.evaluateRules(
                    enabledSwitches, specs, EnforcementPhase.STATIC_MUTATION, evalCtx);
            if (!violations.isEmpty()) {
                ConstraintViolationDetail first = violations.get(0);
                throw new BusinessException(
                        violationCode,
                        first.messageZh(),
                        Map.of(
                                "systemCode", system.getCode(),
                                "ruleCode", first.ruleCode(),
                                "ruleName", first.ruleName(),
                                "scope", first.key().scope()));
            }
        }
    }

    /**
     * 责任：核验当前事务拟提交后，全系统至少仍保留一名有效且可正常操作 {@code rbac-center} 核心管理后台的 {@code SUPER_ADMIN}。
     *
     * <p>同时检查：① {@code ACTIVE} 状态且行 HMAC 有效；② 归属根部门 {@code /1/}；③ 在 {@code rbac-center} 可通过某个直接角色子集激活
     * {@code SUPER_ADMIN}、覆盖 {@code LOGIN} 根菜单且不违反 {@code rbac-center} 任何已开启的动态会话约束（DSD/DYNAMIC_CO/SESSION_ROLE_COUNT）。
     */
    public void assertAtLeastOneOperableSuperAdminRemains() {
        Optional<SystemEntity> centerOpt = systemRepo.findByCode("rbac-center");
        Optional<RoleEntity> superRoleOpt = roleRepo.findByCode("SUPER_ADMIN");
        if (centerOpt.isEmpty() || !"ENABLED".equals(centerOpt.get().getStatus())
                || superRoleOpt.isEmpty() || !"ENABLED".equals(superRoleOpt.get().getStatus())) {
            throw new BusinessException(BusinessErrorCode.LAST_SUPER_ADMIN, "必须保留启用态 rbac-center 与内置 SUPER_ADMIN 角色");
        }
        SystemEntity center = centerOpt.get();
        long superRoleId = superRoleOpt.get().getId();
        Map<Long, Set<Long>> adj = loadGlobalAdjacency();
        Set<Long> enabledRoles = roleRepo.findAllByOrderByIdAsc().stream()
                .filter(r -> "ENABLED".equals(r.getStatus()))
                .map(RoleEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
        Map<Long, UiNodeSpec> centerUi = loadSystemUiNodes(center.getId());
        Map<Long, Set<Long>> centerGrants = loadVerifiedDirectGrantsBySystem(center.getId());
        Long loginRootId = centerUi.values().stream()
                .filter(n -> n.parentId() == null && "LOGIN".equals(n.code()) && n.isEnabled())
                .map(UiNodeSpec::id)
                .findFirst()
                .orElse(null);
        if (loginRootId == null) {
            throw new BusinessException(BusinessErrorCode.LAST_SUPER_ADMIN, "rbac-center 顶层 LOGIN 根菜单不可失效");
        }
        Set<String> centerSwitches = loadEnabledSwitchCategories(center.getId());
        List<ConstraintRuleSpec> centerRules = loadSystemConstraintSpecs(center);

        Map<Long, DepartmentEntity> deptMap = departmentRepo.findAll().stream()
                .collect(Collectors.toMap(DepartmentEntity::getId, d -> d));
        for (UserEntity user : userRepo.findByStatusNot("DELETED")) {
            if (!"ACTIVE".equals(user.getStatus())) {
                continue;
            }
            verifyUserIntegrity(user);
            DepartmentEntity dept = deptMap.get(user.getDepartmentId());
            if (dept == null || !"/1/".equals(dept.getPath())) {
                continue;
            }
            List<Long> directEnabled = loadVerifiedUserRoles(user.getId()).stream()
                    .map(UserRoleEntity::getRoleId)
                    .filter(enabledRoles::contains)
                    .toList();
            // 检查是否存在单个直接指派角色（或全集）其闭包包含 SUPER_ADMIN 与 LOGIN 根且通过全部动态约束
            for (Long directRole : directEnabled) {
                Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                        List.of(directRole), enabledRoles, adj);
                if (!closure.contains(superRoleId)) {
                    continue;
                }
                Set<Long> rawUi = new LinkedHashSet<>();
                for (Long r : closure) {
                    rawUi.addAll(centerGrants.getOrDefault(r, Set.of()));
                }
                Set<Long> effUi = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, centerUi);
                if (!effUi.contains(loginRootId)) {
                    continue;
                }
                ConstraintEvaluationContext dynCtx = new ConstraintEvaluationContext(
                        "rbac-center", enabledRoles, Map.of(), Map.of(), Map.of(), Set.of(directRole), closure);
                if (constraintEvaluatorRegistry.evaluateRules(
                        centerSwitches, centerRules, EnforcementPhase.DYNAMIC_SESSION, dynCtx).isEmpty()) {
                    return; // 找到至少一名合法可操作的 SUPER_ADMIN！
                }
            }
        }
        throw new BusinessException(
                BusinessErrorCode.LAST_SUPER_ADMIN,
                "操作被拒绝：系统必须至少保留一名根部门可正常激活登录的超级管理员（SUPER_ADMIN）");
    }

    /**
     * 责任：读取并构建指定会话在目标系统的一致性授权快照（优先命中作用域版本化 Redis 缓存，未命中则从权威关系库验签计算并回填缓存）。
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
        verifyUserIntegrity(user);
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
            RoleEntity r = rolesById.get(rid);
            activeRoleClosureVersions.put(rid, r != null ? r.getClosureVersion() : -1L);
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
        Map<Long, Set<Long>> directGrants = loadVerifiedDirectGrantsBySystem(system.getId());

        Set<Long> directAssignedEnabled = loadVerifiedUserRoles(user.getId()).stream()
                .map(UserRoleEntity::getRoleId)
                .filter(enabledRoleIds::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        // 计算目标系统可激活直接角色集 R_activatable(u, S)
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

        // 仅仍属于直接指派启用角色的激活项参与生效
        Set<Long> validActiveDirect = activeDirectRoleIds.stream()
                .filter(directAssignedEnabled::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> effectiveRoleIds = RbacDerivationAlgorithms.computeEnabledClosure(
                validActiveDirect, enabledRoleIds, adj);

        // 动态会话约束校验（后台变更可能令存量活动会话进入 SESSION_ROLE_CONFLICT）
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

        String decryptedName = fieldEncryptionPort.decryptUserPii(
                user.getSubject(), "name", user.getNameCiphertext(), user.getNameNonce(), user.getPiiKeyVersion());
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

    /**
     * 责任：计算当前会话操作者在全部启用系统的有效 UI 授权委派上界 {@code systemCode -> Set<uiResourceId>}。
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
            Map<Long, Set<Long>> directGrants = loadVerifiedDirectGrantsBySystem(sys.getId());
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long rid : sessionEffectiveRoleIds) {
                rawUi.addAll(directGrants.getOrDefault(rid, Set.of()));
            }
            ceilings.put(sys.getCode(), RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, uiNodes));
        }
        return Map.copyOf(ceilings);
    }

    /**
     * 责任：递增受变更影响的角色及其全部上级祖先角色的 {@code closure_version}，使关联会话自动切换新缓存键而无关角色保持命中。
     */
    public Set<Long> bumpAffectedRoleClosureVersions(Collection<Long> changedRoleIds, Map<Long, Set<Long>> adjacency) {
        Set<Long> affected = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(changedRoleIds, adjacency);
        if (!affected.isEmpty()) {
            roleRepo.bumpClosureVersions(affected);
        }
        return affected;
    }

    /**
     * 责任：在当前数据库写事务提交后（{@code afterCommit}）精确清理对应的 Spring Cache 分区或键。
     */
    public void evictCacheAfterCommit(String cacheName, Object keyOrNullForClear) {
        Runnable action = () -> {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                if (keyOrNullForClear == null) {
                    cache.clear();
                } else {
                    cache.evict(keyOrNullForClear);
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    /**
     * 责任：在当前数据库事务内写入本地 {@code SUCCESS} 业务审计至 {@code sys_audit_log}，并在 {@code afterCommit} 投递至 MongoDB。
     */
    public void writeLocalSuccessAuditInCurrentTx(
            String eventType,
            String objectType,
            String objectId,
            String targetSummary,
            Map<String, Object> before,
            Map<String, Object> after) {
        OperatorContext actor = operatorProvider.currentOperatorOrNull();
        String requestId = UUID.randomUUID().toString();
        String traceId = MDC.get("traceId");
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        Instant now = Instant.now();
        AuditLogEntity entity = new AuditLogEntity();
        entity.setRequestId(requestId);
        entity.setSourceSystemCode(actor != null ? actor.audienceSystemCode() : "rbac-center");
        entity.setOrigin("INTERNAL");
        if (actor != null) {
            entity.setActorId(actor.userId());
            entity.setActorSubject(actor.subject());
            EncryptedField encName = fieldEncryptionPort.encryptAuditActorName(requestId, actor.decryptedName());
            if (encName != null) {
                entity.setActorNameCiphertext(encName.ciphertextBase64());
                entity.setActorNameNonce(encName.nonceBase64());
                entity.setPiiKeyVersion(encName.keyVersion());
            }
            entity.setActorRolesJson(toJson(actor.effectiveRoleCodes()));
        } else {
            entity.setActorRolesJson("[]");
        }
        entity.setEventType(eventType);
        entity.setObjectType(objectType);
        entity.setObjectId(objectId);
        entity.setTarget(targetSummary == null ? eventType : targetSummary);
        entity.setBeforeJson(before == null ? null : toJson(before));
        entity.setAfterJson(after == null ? null : toJson(after));
        entity.setResult("SUCCESS");
        entity.setTraceId(traceId);
        entity.setPayloadHash(sha256Hex(eventType + "|" + objectId + "|" + entity.getAfterJson()));
        entity.setOccurredAt(now);

        AuditLogEntity saved = auditLogRepo.save(entity);
        evictCacheAfterCommit(ServletJpaAndSpringCacheConfig.CACHE_SYSTEM_META, null);

        AuditLogViewEntry mongoView = new AuditLogViewEntry(
                requestId,
                saved.getId(),
                saved.getSourceSystemCode(),
                actor != null ? actor.userId() : null,
                actor != null ? actor.subject() : null,
                actor != null ? actor.decryptedName() : null,
                actor != null ? actor.effectiveRoleCodes() : List.of(),
                eventType,
                objectType,
                objectId,
                null,
                null,
                null,
                entity.getTarget(),
                before,
                after,
                "SUCCESS",
                traceId,
                now);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    operationalLogPort.projectAuditViewAfterCommit(mongoView);
                }
            });
        } else {
            operationalLogPort.projectAuditViewAfterCommit(mongoView);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
