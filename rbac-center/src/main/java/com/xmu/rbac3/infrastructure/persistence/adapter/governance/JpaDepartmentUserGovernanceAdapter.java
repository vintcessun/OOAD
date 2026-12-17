package com.xmu.rbac3.infrastructure.persistence.adapter.governance;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.AfterCommitCacheEvictionSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentAllowedRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiApiMappingEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiApiMappingJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentAllowedRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserRoleJpaRepository;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.AffectedDepartmentMemberItem;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.DepartmentAllowedRolesPreviewResult;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.DepartmentTreeNodeItem;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.PasswordChangePolicy;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UserAdminItem;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase.UserPageResult;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.BoundApiSummaryItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.SimpleRoleRef;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.cache.RbacCacheNames;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

/**
 * 组织部门树、角色准入、数据库下推用户分页查询与细粒度 L2/L3 锁用户角色指派 JPA 持久化适配器
 * （单一职责实现 {@link DepartmentUserPersistencePort}，零业务策略与零约束引擎耦合）。
 */
public class JpaDepartmentUserGovernanceAdapter implements DepartmentUserPersistencePort {

    private final DepartmentJpaRepository departmentRepo;
    private final DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo;
    private final UserJpaRepository userRepo;
    private final UserRoleJpaRepository userRoleRepo;
    private final RoleJpaRepository roleRepo;
    private final SessionJpaRepository sessionRepo;
    private final SystemJpaRepository systemRepo;
    private final UiResourceJpaRepository uiResourceRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final UiApiMappingJpaRepository uiApiMappingRepo;
    private final FieldEncryptionPort fieldEncryptionPort;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;
    private final AfterCommitCacheEvictionSupport cacheEvictionSupport;

    /**
     * 装配部门、用户、角色、会话与系统资源表仓储，以及 AES-256-GCM 盲索引加密、HMAC 验签签名与提交后清缓存组件。
     *
     * <p>职责：收拢组织用户与角色指派的底层 SQL 下推分页、悲观行锁获取、三表签名与缓存失效实现。
     * <p>GRASP：保护变化（Protected Variations）与高内聚（High Cohesion）。
     */
    public JpaDepartmentUserGovernanceAdapter(
            DepartmentJpaRepository departmentRepo,
            DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo,
            UserJpaRepository userRepo,
            UserRoleJpaRepository userRoleRepo,
            RoleJpaRepository roleRepo,
            SessionJpaRepository sessionRepo,
            SystemJpaRepository systemRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            FieldEncryptionPort fieldEncryptionPort,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            AfterCommitCacheEvictionSupport cacheEvictionSupport) {
        this.departmentRepo = departmentRepo;
        this.departmentAllowedRoleRepo = departmentAllowedRoleRepo;
        this.userRepo = userRepo;
        this.userRoleRepo = userRoleRepo;
        this.roleRepo = roleRepo;
        this.sessionRepo = sessionRepo;
        this.systemRepo = systemRepo;
        this.uiResourceRepo = uiResourceRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.uiApiMappingRepo = uiApiMappingRepo;
        this.fieldEncryptionPort = fieldEncryptionPort;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
        this.cacheEvictionSupport = cacheEvictionSupport;
    }

    /** 获取 L3 全局协调悲观锁并推进协调序号。 */
    @Override
    public long acquireGlobalCoordinationLock() {
        return snapshotLoader.lockAndBumpGlobalGrantVersion();
    }

    /** 无锁预判指定用户当前有效角色闭包是否包含内置 {@code SUPER_ADMIN}（不提前装载 {@link UserEntity} 进一级缓存，确保后续 {@code findByIdForUpdate} 读取锁后最新实体状态）。 */
    @Override
    public boolean doesUserCurrentlyHoldSuperAdmin(long userId) {
        Optional<RoleEntity> superOpt = roleRepo.findByCode("SUPER_ADMIN");
        if (superOpt.isEmpty() || !"ENABLED".equals(superOpt.get().getStatus())) {
            return false;
        }
        long superId = superOpt.get().getId();
        Set<Long> enabledRoles = snapshotLoader.loadEnabledRoleIds();
        List<Long> directEnabled = hmacSupport.loadVerifiedUserRoles(userId).stream()
                .map(UserRoleEntity::getRoleId)
                .filter(enabledRoles::contains)
                .toList();
        if (directEnabled.isEmpty()) {
            return false;
        }
        Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                directEnabled, enabledRoles, snapshotLoader.loadGlobalAdjacency());
        return closure.contains(superId);
    }

    /** 对指定用户施加 L2 行级悲观写锁并执行 HMAC 验签。 */
    @Override
    public Optional<VerifiedUserRecord> lockAndVerifyUserById(long userId) {
        return userRepo.findByIdForUpdate(userId)
                .filter(u -> !"DELETED".equals(u.getStatus()))
                .map(this::verifyAndToUserRecord);
    }

    /** 按角色主键升序依次申请 L2 角色行级悲观写锁，杜绝多角色并发加锁死锁。 */
    @Override
    public void lockRolesInAscendingOrder(Collection<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return;
        }
        for (Long rid : new TreeSet<>(roleIds)) {
            roleRepo.findByIdForUpdate(rid)
                    .orElseThrow(() -> new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + rid));
        }
    }

    /** 查询全部启用业务系统中当前处于生效态的 {@code ROLE_HOLDER_COUNT} 规则目标角色 ID 升序集合。 */
    @Override
    public Set<Long> loadActiveRoleHolderCountTargetRoleIds() {
        Set<Long> targets = new TreeSet<>();
        for (SystemEntity sys : systemRepo.findAll()) {
            if (!"ENABLED".equals(sys.getStatus())) {
                continue;
            }
            Set<String> switches = snapshotLoader.loadEnabledSwitchCategories(sys.getId());
            if (!switches.contains("USER_ROLE_CARDINALITY")) {
                continue;
            }
            for (ConstraintRuleSpec spec : snapshotLoader.loadSystemConstraintSpecs(sys)) {
                if (spec.enabled() && "ROLE_HOLDER_COUNT".equals(spec.scope()) && spec.targetRoleId() != null) {
                    targets.add(spec.targetRoleId());
                }
            }
        }
        return Set.copyOf(targets);
    }

    /** 无锁读取非删除态用户并执行行级 HMAC 验签。 */
    @Override
    public Optional<VerifiedUserRecord> findVerifiedUserById(long userId) {
        return userRepo.findById(userId)
                .filter(u -> !"DELETED".equals(u.getStatus()))
                .map(this::verifyAndToUserRecord);
    }

    /** 判断登录用户名是否已存在。 */
    @Override
    public boolean existsUserByUsername(String username) {
        return userRepo.findByUsername(username).isPresent();
    }

    /** 读取并逐行验签指定用户的全部直接角色关系记录。 */
    @Override
    public List<VerifiedUserRoleGrant> loadVerifiedUserDirectRoles(long userId) {
        return hmacSupport.loadVerifiedUserRoles(userId).stream()
                .map(ur -> new VerifiedUserRoleGrant(ur.getRoleId(), ur.getAssignedBy(), ur.getAssignedAt()))
                .toList();
    }

    /** 读取按主键升序排列的全部全局角色摘要映射。 */
    @Override
    public Map<Long, RoleSummaryRecord> loadAllRolesMap() {
        Map<Long, RoleSummaryRecord> map = new LinkedHashMap<>();
        for (RoleEntity r : roleRepo.findAllByOrderByIdAsc()) {
            map.put(r.getId(), new RoleSummaryRecord(r.getId(), r.getCode(), r.getName(), r.getStatus(), r.isBuiltin()));
        }
        return Map.copyOf(map);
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

    /** 加载全局静态合规评估快照。 */
    @Override
    public GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot() {
        return snapshotLoader.loadGlobalStaticComplianceSnapshot();
    }

    /** 使用数据库聚合分组计数组装单根组织部门树（消除 {@code userRepo.findAll()} 全表加载）。 */
    @Override
    public List<DepartmentTreeNodeItem> assembleDepartmentTree(OperatorContext actor) {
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
        for (Object[] row : userRepo.countUsersGroupedByDepartmentAndStatus()) {
            long deptId = ((Number) row[0]).longValue();
            String status = (String) row[1];
            int count = ((Number) row[2]).intValue();
            totalUsersByDept.merge(deptId, count, Integer::sum);
            if ("ACTIVE".equals(status)) {
                activeUsersByDept.merge(deptId, count, Integer::sum);
            }
        }
        Map<Long, RoleEntity> rolesById = loadRoleEntitiesMap();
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

    /** 按主键查询部门记录。 */
    @Override
    public Optional<DepartmentRecord> findDepartmentById(long departmentId) {
        return departmentRepo.findById(departmentId).map(JpaDepartmentUserGovernanceAdapter::toDeptRecord);
    }

    /** 按唯一部门编码查询部门记录。 */
    @Override
    public Optional<DepartmentRecord> findDepartmentByCode(String code) {
        return departmentRepo.findByCode(code).map(JpaDepartmentUserGovernanceAdapter::toDeptRecord);
    }

    /** 判断是否存在启用态直接子部门。 */
    @Override
    public boolean hasEnabledChildDepartments(long departmentId) {
        return !departmentRepo.findParentIdsHavingEnabledChildren(List.of(departmentId)).isEmpty();
    }

    /** 判断是否存在任何直接子部门（通过 {@code existsByParentId} 下推数据库索引，避免全表加载部门）。 */
    @Override
    public boolean hasAnyChildDepartments(long departmentId) {
        return departmentRepo.existsByParentId(departmentId);
    }

    /** 判断指定部门下是否存在现存或历史逻辑删除用户。 */
    @Override
    public boolean hasAnyUsersInDepartment(long departmentId) {
        return userRepo.existsByDepartmentId(departmentId);
    }

    /** 插入新建启用子部门并生成物化路径，提交后淘汰部门分页缓存。 */
    @Override
    public DepartmentRecord insertSubDepartment(long parentId, String parentPath, String code, String name) {
        DepartmentEntity dept = new DepartmentEntity();
        dept.setParentId(parentId);
        dept.setCode(code);
        dept.setName(name);
        dept.setStatus("ENABLED");
        dept.setPath(parentPath);
        dept = departmentRepo.saveAndFlush(dept);
        dept.setPath(parentPath + dept.getId() + "/");
        dept = departmentRepo.saveAndFlush(dept);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.DEPT_PAGE);
        return toDeptRecord(dept);
    }

    /** 更新部门中文名称并在提交后淘汰部门与部门用户缓存。 */
    @Override
    public void updateDepartmentName(long departmentId, String newName) {
        DepartmentEntity dept = departmentRepo.findById(departmentId).orElseThrow();
        dept.setName(newName);
        departmentRepo.saveAndFlush(dept);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.DEPT_PAGE);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.DEPT_USERS);
    }

    /** 将部门设为启用态并在提交后淘汰部门与部门用户缓存。 */
    @Override
    public void markDepartmentEnabled(long departmentId) {
        updateDepartmentStatus(departmentId, "ENABLED");
    }

    /** 将部门设为停用态并在提交后淘汰部门与部门用户缓存。 */
    @Override
    public void markDepartmentDisabled(long departmentId) {
        updateDepartmentStatus(departmentId, "DISABLED");
    }

    /** 物理删除已停用空叶部门及其准入白名单。 */
    @Override
    public void deleteEmptyDepartment(long departmentId) {
        DepartmentEntity dept = departmentRepo.findById(departmentId).orElseThrow();
        departmentAllowedRoleRepo.deleteByDepartmentId(departmentId);
        departmentRepo.delete(dept);
        departmentRepo.flush();
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.DEPT_PAGE);
    }

    /** 查询指定部门当前配置的准入角色 ID 集合。 */
    @Override
    public Set<Long> loadDepartmentAllowedRoleIds(long departmentId) {
        return departmentAllowedRoleRepo.findByDepartmentId(departmentId).stream()
                .map(DepartmentAllowedRoleEntity::getRoleId)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** 计算部门准入角色白名单变更前后的增删差异及受影响本部门成员明细。 */
    @Override
    public DepartmentAllowedRolesPreviewResult computeAllowedRolesPreview(DepartmentRecord dept, Set<Long> targetRoleIds) {
        Map<Long, RoleEntity> rolesById = loadRoleEntitiesMap();
        Set<Long> currentIds = loadDepartmentAllowedRoleIds(dept.id());

        List<SimpleRoleRef> added = targetRoleIds.stream()
                .filter(id -> !currentIds.contains(id))
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(JpaDepartmentUserGovernanceAdapter::toSimpleRoleRef)
                .toList();
        Set<Long> removedIds = currentIds.stream()
                .filter(id -> !targetRoleIds.contains(id))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<SimpleRoleRef> removed = removedIds.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(JpaDepartmentUserGovernanceAdapter::toSimpleRoleRef)
                .toList();

        List<AffectedDepartmentMemberItem> affectedMembers = new ArrayList<>();
        if (!removedIds.isEmpty()) {
            for (UserEntity member : userRepo.findByDepartmentIdAndStatusNot(dept.id(), "DELETED")) {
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
                dept.id(), dept.name(), added, removed, List.copyOf(affectedMembers));
    }

    /** 整组替换部门准入角色白名单并同事务联动回收被移出白名单的本部门成员直接角色。 */
    @Override
    public int replaceAllowedRolesAndRevokeRemovedFromMembers(
            long departmentId, Set<Long> requestedRoleIds, Set<Long> removedRoleIds) {
        departmentAllowedRoleRepo.deleteByDepartmentId(departmentId);
        for (Long rid : requestedRoleIds) {
            DepartmentAllowedRoleEntity allow = new DepartmentAllowedRoleEntity();
            allow.setDepartmentId(departmentId);
            allow.setRoleId(rid);
            departmentAllowedRoleRepo.save(allow);
        }
        departmentAllowedRoleRepo.flush();

        int affectedUsers = 0;
        if (!removedRoleIds.isEmpty()) {
            for (UserEntity member : userRepo.findByDepartmentIdAndStatusNot(departmentId, "DELETED")) {
                hmacSupport.verifyUserIntegrity(member);
                List<UserRoleEntity> direct = hmacSupport.loadVerifiedUserRoles(member.getId());
                boolean hadRemoved = direct.stream().anyMatch(ur -> removedRoleIds.contains(ur.getRoleId()));
                if (hadRemoved) {
                    for (Long remId : removedRoleIds) {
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
        return affectedUsers;
    }

    /**
     * 执行数据库下推过滤与分页检索用户列表（无关键词或命中登录名/主体/盲索引时直接由 SQL {@code Pageable} 分页并仅解密当前页记录；
     * 仅在加密中文姓名部分子串检索未命中精确盲索引时，在已下推过滤的管辖部门与状态子集内做有界子串匹配）。
     */
    @Override
    public UserPageResult searchScopedUsers(OperatorContext actor, ScopedUserSearchSpec spec) {
        Map<Long, DepartmentEntity> deptMap = departmentRepo.findAll().stream()
                .collect(Collectors.toMap(DepartmentEntity::getId, d -> d));
        Map<Long, RoleEntity> rolesById = loadRoleEntitiesMap();
        Map<Long, List<SimpleRoleRef>> allowedByDept = loadAllowedRoleRefsByDept(rolesById);
        PageRequest pageable = PageRequest.of(spec.page() - 1, spec.pageSize());

        if (spec.normalizedKeywordLower().isEmpty()) {
            Page<UserEntity> dbPage = userRepo.findScopedUsersPaged(
                    spec.targetDeptPathPrefix(),
                    spec.exactDepartmentId(),
                    spec.normalizedStatusOrNull(),
                    pageable);
            List<UserAdminItem> items = new ArrayList<>(dbPage.getNumberOfElements());
            for (UserEntity u : dbPage.getContent()) {
                hmacSupport.verifyUserIntegrity(u);
                DepartmentEntity d = deptMap.get(u.getDepartmentId());
                items.add(toUserAdminItem(actor, u, d, rolesById, allowedByDept.getOrDefault(d.getId(), List.of())));
            }
            return new UserPageResult(dbPage.getTotalElements(), spec.page(), spec.pageSize(), List.copyOf(items));
        }

        String kw = spec.normalizedKeywordLower();
        String blindHmac = fieldEncryptionPort.computeBlindIndex(kw);
        Page<UserEntity> indexedPage = userRepo.searchScopedUsersByIndexedKeywordPaged(
                spec.targetDeptPathPrefix(),
                spec.exactDepartmentId(),
                spec.normalizedStatusOrNull(),
                kw,
                blindHmac,
                pageable);
        if (indexedPage.getTotalElements() > 0) {
            List<UserAdminItem> items = new ArrayList<>(indexedPage.getNumberOfElements());
            for (UserEntity u : indexedPage.getContent()) {
                hmacSupport.verifyUserIntegrity(u);
                DepartmentEntity d = deptMap.get(u.getDepartmentId());
                items.add(toUserAdminItem(actor, u, d, rolesById, allowedByDept.getOrDefault(d.getId(), List.of())));
            }
            return new UserPageResult(indexedPage.getTotalElements(), spec.page(), spec.pageSize(), List.copyOf(items));
        }

        // 有界回退：仅对数据库已按管辖路径前缀、精确部门与状态筛选后的候选集做解密模糊子串检索（如仅输入姓氏单字“张”）
        List<UserEntity> scopedCandidates = userRepo.findScopedUsers(
                spec.targetDeptPathPrefix(), spec.exactDepartmentId(), spec.normalizedStatusOrNull());
        List<UserAdminItem> matched = new ArrayList<>();
        for (UserEntity u : scopedCandidates) {
            hmacSupport.verifyUserIntegrity(u);
            String decName = hmacSupport.decryptUserName(u);
            String decNo = hmacSupport.decryptUserNumberOrUsername(u);
            if ((decName != null && decName.toLowerCase(Locale.ROOT).contains(kw))
                    || (decNo != null && decNo.toLowerCase(Locale.ROOT).contains(kw))) {
                DepartmentEntity d = deptMap.get(u.getDepartmentId());
                matched.add(toUserAdminItem(actor, u, d, rolesById, allowedByDept.getOrDefault(d.getId(), List.of())));
            }
        }
        int fromIdx = Math.min((spec.page() - 1) * spec.pageSize(), matched.size());
        int toIdx = Math.min(fromIdx + spec.pageSize(), matched.size());
        return new UserPageResult(matched.size(), spec.page(), spec.pageSize(), List.copyOf(matched.subList(fromIdx, toIdx)));
    }

    /** 组装单个已验签用户的完整管理详情视图。 */
    @Override
    public UserAdminItem assembleUserDetail(OperatorContext actor, VerifiedUserRecord user, DepartmentRecord dept) {
        UserEntity entity = userRepo.findById(user.id()).orElseThrow();
        hmacSupport.verifyUserIntegrity(entity);
        DepartmentEntity deptEntity = departmentRepo.findById(dept.id()).orElseThrow();
        Map<Long, RoleEntity> rolesById = loadRoleEntitiesMap();
        List<SimpleRoleRef> allowed = loadAllowedRoleRefsByDept(rolesById).getOrDefault(dept.id(), List.of());
        return toUserAdminItem(actor, entity, deptEntity, rolesById, allowed);
    }

    /** 插入新建的加密签名用户并在提交后淘汰部门用户缓存。 */
    @Override
    public long insertEncryptedSignedUser(NewEncryptedUserSpec spec) {
        UserEntity user = new UserEntity();
        user.setSubject(spec.subject());
        user.setUsername(spec.username());
        user.setPasswordHash(spec.passwordHash());
        applyEncryptedUserPii(user, spec.plainName(), spec.plainNo(), spec.plainPhoneOrNull());
        user.setDepartmentId(spec.departmentId());
        user.setStatus("ACTIVE");
        user.setTokenVersion(1L);
        user.setUserRoleVersion(1L);
        user.setMustChangePassword(spec.passwordPolicy() != PasswordChangePolicy.NO_FORCED_CHANGE);
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        user.setCreatedAt(spec.createdAt());
        hmacSupport.resignUserRow(user);
        user = userRepo.saveAndFlush(user);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.DEPT_USERS);
        return user.getId();
    }

    /** 更新用户加密个人资料并重签用户行（不重置口令）。 */
    @Override
    public void saveUpdatedUserProfile(UpdateUserProfileSpec spec) {
        UserEntity user = userRepo.findById(spec.userId()).orElseThrow();
        applyEncryptedUserPii(user, spec.plainName(), spec.plainNo(), spec.plainPhoneOrNull());
        if (spec.optionalPasswordPolicy() != null) {
            user.setMustChangePassword(spec.optionalPasswordPolicy() == PasswordChangePolicy.MUST_CHANGE_ON_NEXT_LOGIN);
        }
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        evictUserCaches(user.getSubject());
    }

    /** 更新用户加密个人资料并重置口令、递增 {@code tokenVersion} 与撤销全部活跃会话。 */
    @Override
    public void saveUpdatedUserWithPasswordReset(UpdateUserWithPasswordResetSpec spec) {
        UserEntity user = userRepo.findById(spec.userId()).orElseThrow();
        applyEncryptedUserPii(user, spec.plainName(), spec.plainNo(), spec.plainPhoneOrNull());
        user.setPasswordHash(spec.newPasswordHash());
        user.setMustChangePassword(spec.passwordPolicy() != PasswordChangePolicy.NO_FORCED_CHANGE);
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        user.setTokenVersion(user.getTokenVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        sessionRepo.revokeAllActiveByUserId(user.getId());
        evictUserCaches(user.getSubject());
    }

    /** 将用户账号恢复为活跃态并清零失败锁定计数。 */
    @Override
    public void markUserEnabledAndUnlocked(long userId) {
        UserEntity user = userRepo.findById(userId).orElseThrow();
        user.setStatus("ACTIVE");
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        evictUserCaches(user.getSubject());
    }

    /** 将用户账号设为停用态、递增 {@code tokenVersion} 并撤销全部活跃会话。 */
    @Override
    public void markUserDisabledAndRevokeSessions(long userId) {
        UserEntity user = userRepo.findById(userId).orElseThrow();
        user.setStatus("DISABLED");
        user.setTokenVersion(user.getTokenVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        sessionRepo.revokeAllActiveByUserId(user.getId());
        evictUserCaches(user.getSubject());
    }

    /** 逻辑删除用户账号并清空直接角色、撤销活跃会话。 */
    @Override
    public void markUserDeletedAndClearRoles(long userId) {
        UserEntity user = userRepo.findById(userId).orElseThrow();
        userRoleRepo.deleteByUserId(user.getId());
        user.setStatus("DELETED");
        user.setTokenVersion(user.getTokenVersion() + 1);
        user.setUserRoleVersion(user.getUserRoleVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        sessionRepo.revokeAllActiveByUserId(user.getId());
        evictUserCaches(user.getSubject());
    }

    /** 跨部门调动用户并清空原部门直接角色、撤销旧会话。 */
    @Override
    public void moveUserToDepartmentAndClearRoles(long userId, long targetDepartmentId) {
        UserEntity user = userRepo.findById(userId).orElseThrow();
        userRoleRepo.deleteByUserId(user.getId());
        user.setDepartmentId(targetDepartmentId);
        user.setTokenVersion(user.getTokenVersion() + 1);
        user.setUserRoleVersion(user.getUserRoleVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        sessionRepo.revokeAllActiveByUserId(user.getId());
        evictUserCaches(user.getSubject());
    }

    /** 原子替换用户的直接角色集合（纯增量指派，不吊销存量会话）。 */
    @Override
    public void replaceUserDirectRoleRowsWithoutRevokingSessions(
            long userId,
            long operatorUserId,
            List<VerifiedUserRoleGrant> existingRows,
            Set<Long> targetRoleIds,
            Instant assignedAt) {
        rewriteSignedUserRoleRows(userId, operatorUserId, existingRows, targetRoleIds, assignedAt);
        UserEntity user = userRepo.findById(userId).orElseThrow();
        user.setUserRoleVersion(user.getUserRoleVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
    }

    /** 原子替换用户的直接角色集合（含角色移除，同步推进 {@code tokenVersion} 并撤销活跃会话）。 */
    @Override
    public void replaceUserDirectRoleRowsAndRevokeSessions(
            long userId,
            long operatorUserId,
            List<VerifiedUserRoleGrant> existingRows,
            Set<Long> targetRoleIds,
            Instant assignedAt) {
        rewriteSignedUserRoleRows(userId, operatorUserId, existingRows, targetRoleIds, assignedAt);
        UserEntity user = userRepo.findById(userId).orElseThrow();
        user.setUserRoleVersion(user.getUserRoleVersion() + 1);
        user.setTokenVersion(user.getTokenVersion() + 1);
        hmacSupport.resignUserRow(user);
        userRepo.saveAndFlush(user);
        sessionRepo.revokeAllActiveByUserId(userId);
    }

    /** 加载目标业务系统用于多路径有效权限溯源的完整资源与角色直接授权快照。 */
    @Override
    public Optional<ProvenanceSystemSnapshot> loadProvenanceSystemSnapshot(String systemCode) {
        return systemRepo.findByCode(systemCode).map(sys -> assembleProvenanceSystemSnapshot(
                sys, snapshotLoader, hmacSupport, uiResourceRepo, apiOperationRepo, uiApiMappingRepo));
    }

    /**
     * 包内共享静态组装器：将指定系统的 UI 树、API 列表、{@code UI <-> API} 映射及经 HMAC 验签的角色直接赋权打包为不可变溯源快照。
     */
    static ProvenanceSystemSnapshot assembleProvenanceSystemSnapshot(
            SystemEntity sys,
            RbacSnapshotPersistenceLoader snapshotLoader,
            HmacIntegrityPersistenceSupport hmacSupport,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo) {
        List<UiResourceEntity> uiEntities = uiResourceRepo.findBySystemIdOrderByIdAsc(sys.getId());
        List<ApiOperationEntity> apiEntities = apiOperationRepo.findBySystemIdOrderByIdAsc(sys.getId());
        Map<Long, ApiOperationEntity> apiById = apiEntities.stream()
                .collect(Collectors.toMap(ApiOperationEntity::getId, a -> a));
        Map<Long, List<BoundApiSummaryItem>> apisByUi = new HashMap<>();
        for (UiApiMappingEntity m : uiApiMappingRepo.findByIdSystemId(sys.getId())) {
            ApiOperationEntity api = apiById.get(m.getId().getApiOperationId());
            if (api != null) {
                apisByUi.computeIfAbsent(m.getId().getUiResourceId(), k -> new ArrayList<>())
                        .add(new BoundApiSummaryItem(
                                api.getId(), api.getOperationId(), api.getMethod(),
                                api.getPathTemplate(), api.getAccessPolicy(), api.isEnabled()));
            }
        }
        List<ProvenanceUiMeta> uiOrdered = uiEntities.stream()
                .map(u -> new ProvenanceUiMeta(u.getId(), u.getParentId(), u.getType(), u.getCode(), u.getLabelZh(), u.getStatus()))
                .toList();
        List<BoundApiSummaryItem> allApis = apiEntities.stream()
                .map(a -> new BoundApiSummaryItem(
                        a.getId(), a.getOperationId(), a.getMethod(),
                        a.getPathTemplate(), a.getAccessPolicy(), a.isEnabled()))
                .toList();
        return new ProvenanceSystemSnapshot(
                sys.getId(),
                sys.getCode(),
                sys.getStatus(),
                snapshotLoader.loadSystemUiNodes(sys.getId()),
                uiOrdered,
                Map.copyOf(apisByUi),
                snapshotLoader.loadSystemApiMappings(sys.getId()),
                allApis,
                hmacSupport.loadVerifiedDirectGrantsBySystem(sys.getId()));
    }

    /** 重写并逐行签名用户直接角色关联行。 */
    private void rewriteSignedUserRoleRows(
            long userId,
            long operatorUserId,
            List<VerifiedUserRoleGrant> existingRows,
            Set<Long> targetRoleIds,
            Instant assignedAt) {
        Map<Long, VerifiedUserRoleGrant> existingByRoleId = existingRows.stream()
                .collect(Collectors.toMap(VerifiedUserRoleGrant::roleId, r -> r));
        userRoleRepo.deleteByUserId(userId);
        for (Long rid : targetRoleIds) {
            VerifiedUserRoleGrant prev = existingByRoleId.get(rid);
            if (prev != null) {
                userRoleRepo.save(hmacSupport.buildSignedUserRole(userId, rid, prev.assignedBy(), prev.assignedAt()));
            } else {
                userRoleRepo.save(hmacSupport.buildSignedUserRole(userId, rid, operatorUserId, assignedAt));
            }
        }
        userRoleRepo.flush();
    }

    /** 更新部门状态字面值并清理缓存。 */
    private void updateDepartmentStatus(long departmentId, String statusLiteral) {
        DepartmentEntity dept = departmentRepo.findById(departmentId).orElseThrow();
        dept.setStatus(statusLiteral);
        departmentRepo.saveAndFlush(dept);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.DEPT_PAGE);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.DEPT_USERS);
    }

    /** 事务提交后精确淘汰目标用户查找缓存并清理部门用户列表缓存。 */
    private void evictUserCaches(String subject) {
        cacheEvictionSupport.evictCacheEntryAfterCommit(RbacCacheNames.USER_LOOKUP, subject);
        cacheEvictionSupport.clearCacheAfterCommit(RbacCacheNames.DEPT_USERS);
    }

    /** 对用户实体执行行级 HMAC 验签并提取解密快照。 */
    private VerifiedUserRecord verifyAndToUserRecord(UserEntity user) {
        hmacSupport.verifyUserIntegrity(user);
        String phone = null;
        if (user.getPhoneCiphertext() != null && !user.getPhoneCiphertext().isBlank()) {
            phone = fieldEncryptionPort.decryptUserPii(
                    user.getSubject(), "phone", user.getPhoneCiphertext(), user.getPhoneNonce(), user.getPiiKeyVersion());
        }
        return new VerifiedUserRecord(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                hmacSupport.decryptUserName(user),
                phone,
                user.getDepartmentId(),
                user.getStatus(),
                user.getTokenVersion(),
                user.getUserRoleVersion(),
                user.isMustChangePassword(),
                user.getVersion());
    }

    /** 对用户 PII 字段执行按列绑定 AAD 的 AES-256-GCM 加密与盲索引写入。 */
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

    /** 将已验签用户实体映射为管理工作台脱敏视图。 */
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
                .map(JpaDepartmentUserGovernanceAdapter::toSimpleRoleRef)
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

    /** 加载按主键升序排列的角色实体映射。 */
    private Map<Long, RoleEntity> loadRoleEntitiesMap() {
        return roleRepo.findAllByOrderByIdAsc().stream()
                .collect(Collectors.toMap(RoleEntity::getId, r -> r, (a, b) -> a, LinkedHashMap::new));
    }

    /** 批量加载各部门准入角色引用列表。 */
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

    /** 部门实体转纯记录。 */
    private static DepartmentRecord toDeptRecord(DepartmentEntity d) {
        return new DepartmentRecord(d.getId(), d.getParentId(), d.getCode(), d.getName(), d.getPath(), d.getStatus(), d.getVersion());
    }

    /** 角色实体转简要引用项。 */
    private static SimpleRoleRef toSimpleRoleRef(RoleEntity r) {
        return new SimpleRoleRef(r.getId(), r.getCode(), r.getName(), r.getStatus());
    }
}
