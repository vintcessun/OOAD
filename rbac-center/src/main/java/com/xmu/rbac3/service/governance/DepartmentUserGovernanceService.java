package com.xmu.rbac3.service.governance;

import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.DepartmentRecord;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.NewEncryptedUserSpec;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ProvenanceSystemSnapshot;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ResetUserPasswordSpec;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.RoleSummaryRecord;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ScopedUserSearchSpec;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.UpdateUserProfileSpec;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.VerifiedUserRecord;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.VerifiedUserRoleGrant;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.BoundApiSummaryItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.NodeProvenanceDetailItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.SimpleRoleRef;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SystemUiGrantSnapshot;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
 * 单根组织部门树、角色准入白名单、加密用户档案及细粒度三级锁（L1/L2/L3）用户角色指派应用服务（零基础设施直接依赖）。
 *
 * <p>并发锁策略设计（严格对齐 {@code NFR-02} 与 {@code database-rbac3-final.adoc} 第 8 章）：
 * <ul>
 *   <li>单用户普通角色指派/撤销/整组替换：**仅锁定目标用户行（L2 {@code sys_user FOR UPDATE}）**，
 *       并在变更的角色闭包对称差集命中启用态 {@code ROLE_HOLDER_COUNT} 人数约束时**按角色 ID 升序加锁受影响角色行（L2 {@code sys_role FOR UPDATE}）**，
 *       不同普通用户的并发角色赋权互不阻塞；</li>
 *   <li>仅当被修改用户当前有效持有内置 {@code SUPER_ADMIN} 且操作可能缩减超管持有人数（撤权、整组替换、停用、删除、跨部门调动）时，
 *       严格按 {@code L3(sys_grant_version) -> L2(sys_user) -> L2(sys_role 升序)} 死锁免疫顺序前置申请 L3 全局协调锁。</li>
 * </ul>
 */
public class DepartmentUserGovernanceService implements DepartmentUserGovernanceUseCase {

    private final DepartmentUserPersistencePort persistencePort;
    private final PasswordCryptoPort passwordCryptoPort;
    private final OperatorPrivilegeCeilingPolicy ceilingPolicy;
    private final StaticConstraintCompliancePolicy compliancePolicy;
    private final CurrentOperatorProvider operatorProvider;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配部门与用户窄持久化端口、口令哈希端口、操作者委派上界策略、静态合规策略、当前操作者提供方与审计登记端口。
     *
     * <p>职责：聚焦组织树、用户加密档案与细粒度锁角色指派业务协调，不耦合系统 UI/API 清单或底层 JPA 实体。
     * <p>GRASP：控制器/用例协调者（Controller）、高内聚（High Cohesion）与低耦合（Low Coupling）。
     *
     * @param persistencePort    部门与用户窄持久化端口
     * @param passwordCryptoPort BCrypt 口令哈希与 72 字节边界守卫端口
     * @param ceilingPolicy      操作者各系统授权委派上界策略
     * @param compliancePolicy   全局静态用户-角色约束合规策略
     * @param operatorProvider   当前请求操作者提供方
     * @param auditRecorder      同事务变更审计登记端口
     */
    public DepartmentUserGovernanceService(
            DepartmentUserPersistencePort persistencePort,
            PasswordCryptoPort passwordCryptoPort,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        this.persistencePort = persistencePort;
        this.passwordCryptoPort = passwordCryptoPort;
        this.ceilingPolicy = ceilingPolicy;
        this.compliancePolicy = compliancePolicy;
        this.operatorProvider = operatorProvider;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 查询单根组织部门树、各节点子部门/成员计数、操作者管辖范围标记与准入角色白名单。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public List<DepartmentTreeNodeItem> getDepartmentTree() {
        return persistencePort.assembleDepartmentTree(operatorProvider.requireCurrentOperator());
    }

    /**
     * 在管辖范围内处于启用态的父部门下新建子部门并生成物化路径（{@code ORG-01}）。
     *
     * <p>GRASP：创建者（Creator）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_CREATED", objectType = "DEPARTMENT")
    public DepartmentTreeNodeItem createDepartment(CreateDepartmentCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String code = requireNonBlank(command.code(), "部门编码不能为空");
        String name = requireNonBlank(command.name(), "部门名称不能为空");
        DepartmentRecord parent = persistencePort.findDepartmentById(command.parentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "父部门不存在"));
        assertDepartmentInOperatorSubtree(actor, parent);
        if (!"ENABLED".equals(parent.status())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "父部门处于停用状态，禁止在其下新建子部门");
        }
        if (persistencePort.findDepartmentByCode(code).isPresent()) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "部门编码已存在: " + code);
        }
        DepartmentRecord created = persistencePort.insertSubDepartment(parent.id(), parent.path(), code, name);
        auditRecorder.recordMutation(
                String.valueOf(created.id()),
                "新建部门 " + code + "（" + name + "）",
                Map.of(),
                Map.of("code", code, "name", name, "parentId", parent.id(), "path", created.path()));
        return findDepartmentTreeItem(actor, created.id());
    }

    /**
     * 修改管辖子树内指定部门的中文名称并核对乐观锁版本。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_UPDATED", objectType = "DEPARTMENT")
    public DepartmentTreeNodeItem updateDepartment(UpdateDepartmentCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String name = requireNonBlank(command.name(), "部门名称不能为空");
        DepartmentRecord dept = persistencePort.findDepartmentById(command.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(dept.version(), command.expectedVersion(), "部门版本已过期，请刷新重试");

        persistencePort.updateDepartmentName(dept.id(), name);
        auditRecorder.recordMutation(
                String.valueOf(dept.id()),
                "修改部门名称 " + dept.code(),
                Map.of("name", dept.name()),
                Map.of("name", name));
        return findDepartmentTreeItem(actor, dept.id());
    }

    /**
     * 恢复已停用子部门为启用态（自顶向下要求直接父部门已处于启用态，{@code ORG-02}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_ENABLED", objectType = "DEPARTMENT")
    public DepartmentTreeNodeItem enableDepartment(long departmentId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        DepartmentRecord dept = persistencePort.findDepartmentById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(dept.version(), expectedVersion, "部门版本已过期，请刷新重试");
        if (dept.parentId() != null) {
            DepartmentRecord parent = persistencePort.findDepartmentById(dept.parentId())
                    .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "上级父部门不存在"));
            if (!"ENABLED".equals(parent.status())) {
                throw new BusinessException(BusinessErrorCode.CONFLICT, "上级父部门仍处于停用状态，请先启用父部门");
            }
        }
        persistencePort.markDepartmentEnabled(dept.id());
        auditRecorder.recordMutation(
                String.valueOf(dept.id()),
                "启用部门 " + dept.code(),
                Map.of("status", "DISABLED"),
                Map.of("status", "ENABLED"));
        return findDepartmentTreeItem(actor, dept.id());
    }

    /**
     * 自底向上停用管辖子树内无启用子部门的叶部门（禁止停用根部门，{@code ORG-02}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_DISABLED", objectType = "DEPARTMENT")
    public DepartmentTreeNodeItem disableDepartment(long departmentId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        DepartmentRecord dept = persistencePort.findDepartmentById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        if (dept.parentId() == null || "/1/".equals(dept.path())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "根部门禁止停用");
        }
        assertExpectedVersion(dept.version(), expectedVersion, "部门版本已过期，请刷新重试");
        if (persistencePort.hasEnabledChildDepartments(dept.id())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该部门仍存在启用态下级子部门，须先自底向上停用子部门");
        }
        persistencePort.markDepartmentDisabled(dept.id());
        auditRecorder.recordMutation(
                String.valueOf(dept.id()),
                "停用叶部门 " + dept.code(),
                Map.of("status", "ENABLED"),
                Map.of("status", "DISABLED"));
        return findDepartmentTreeItem(actor, dept.id());
    }

    /**
     * 物理删除已停用、无任何子部门且无任何现存或历史逻辑删除用户的空叶部门（{@code ORG-03}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "DEPARTMENT_DELETED", objectType = "DEPARTMENT")
    public void deleteDepartment(long departmentId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        DepartmentRecord dept = persistencePort.findDepartmentById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        if (dept.parentId() == null || "/1/".equals(dept.path())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "根部门禁止删除");
        }
        if (!"DISABLED".equals(dept.status())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "请先停用该叶部门后再执行删除");
        }
        if (persistencePort.hasAnyChildDepartments(dept.id())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该部门仍存在下级子部门，禁止删除");
        }
        if (persistencePort.hasAnyUsersInDepartment(departmentId)) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "该部门下存在现存或历史逻辑删除用户记录，禁止物理删除");
        }
        persistencePort.deleteEmptyDepartment(departmentId);
        auditRecorder.recordMutation(
                String.valueOf(departmentId),
                "物理删除已停用空叶部门 " + dept.code(),
                Map.of("code", dept.code(), "name", dept.name()),
                Map.of());
    }

    /**
     * 只读预览更新指定部门准入角色白名单将新增/移除的角色及受影响成员清单（{@code ORG-04}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public DepartmentAllowedRolesPreviewResult previewDepartmentAllowedRoles(long departmentId, Set<Long> roleIds) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        DepartmentRecord dept = persistencePort.findDepartmentById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        return persistencePort.computeAllowedRolesPreview(dept, roleIds == null ? Set.of() : new TreeSet<>(roleIds));
    }

    /**
     * 整组替换部门准入角色白名单并同事务联动回收被移出白名单的成员直接角色、重签用户行与复核静态合规（{@code ORG-04}）。
     *
     * <p>GRASP：控制器/用例协调者（Controller）与信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "DEPARTMENT_ALLOWED_ROLES_REPLACED", objectType = "DEPARTMENT_ALLOWED_ROLE")
    public DepartmentTreeNodeItem replaceDepartmentAllowedRoles(long departmentId, Set<Long> roleIds) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        persistencePort.acquireGlobalCoordinationLock();
        DepartmentRecord dept = persistencePort.findDepartmentById(departmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);

        Set<Long> requested = roleIds == null ? Set.of() : new TreeSet<>(roleIds);
        Map<Long, RoleSummaryRecord> rolesById = persistencePort.loadAllRolesMap();
        Set<Long> currentAllowed = persistencePort.loadDepartmentAllowedRoleIds(departmentId);

        Set<Long> newlyAdded = new LinkedHashSet<>(requested);
        newlyAdded.removeAll(currentAllowed);
        for (Long rid : requested) {
            RoleSummaryRecord role = rolesById.get(rid);
            if (role == null) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "准入角色不存在: " + rid);
            }
            if (newlyAdded.contains(rid)) {
                assertRoleWithinOperatorCeiling(actor, role.id());
            }
        }

        Set<Long> removedRoles = new LinkedHashSet<>(currentAllowed);
        removedRoles.removeAll(requested);
        int affectedUsers = persistencePort.replaceAllowedRolesAndRevokeRemovedFromMembers(
                departmentId, requested, removedRoles);

        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                persistencePort.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        auditRecorder.recordMutation(
                String.valueOf(departmentId),
                "更新部门角色准入白名单 " + dept.code(),
                Map.of("previousRoleIds", currentAllowed),
                Map.of("newRoleIds", requested, "affectedMemberCount", affectedUsers));
        return findDepartmentTreeItem(actor, departmentId);
    }

    /**
     * 在当前操作者管辖部门子树内通过数据库下推条件与分页检索用户列表（{@code ID-04}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public UserPageResult searchUsers(UserSearchQuery query) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        int page = Math.max(1, query.page());
        int pageSize = Math.min(100, Math.max(1, query.pageSize()));

        String targetDeptPrefix = actor.departmentPath();
        Long exactDeptId = null;
        if (query.departmentId() != null) {
            DepartmentRecord filterDept = persistencePort.findDepartmentById(query.departmentId())
                    .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "筛选部门不存在"));
            assertDepartmentInOperatorSubtree(actor, filterDept);
            if (query.scopeMode() == DepartmentScopeMode.EXACT_DEPARTMENT) {
                exactDeptId = filterDept.id();
            } else {
                targetDeptPrefix = filterDept.path();
            }
        }

        String kw = query.keyword() == null ? "" : query.keyword().trim().toLowerCase(Locale.ROOT);
        String statusFilter = (query.status() == null || query.status().isBlank())
                ? null
                : query.status().trim().toUpperCase(Locale.ROOT);
        return persistencePort.searchScopedUsers(actor, new ScopedUserSearchSpec(
                actor.departmentPath(), targetDeptPrefix, exactDeptId, statusFilter, kw, page, pageSize));
    }

    /**
     * 查询管辖部门子树内（或本人）单个用户的完整详情、直接角色与当前部门准入角色清单。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public UserAdminItem getUserDetail(long userId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        VerifiedUserRecord user = persistencePort.findVerifiedUserById(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在: " + userId));
        DepartmentRecord dept = persistencePort.findDepartmentById(user.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "用户归属部门不存在"));
        if (actor.userId() != user.id()) {
            assertDepartmentInOperatorSubtree(actor, dept);
        }
        return persistencePort.assembleUserDetail(actor, user, dept);
    }

    /**
     * 在管辖范围内启用部门下新建加密签名完备的用户账号（{@code ID-04}）。
     *
     * <p>GRASP：创建者（Creator）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_CREATED", objectType = "USER")
    public UserAdminItem createUser(CreateUserCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String username = requireNonBlank(command.username(), "登录用户名不能为空");
        String name = requireNonBlank(command.name(), "用户真实姓名不能为空");
        DepartmentRecord dept = persistencePort.findDepartmentById(command.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        if (!"ENABLED".equals(dept.status())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "目标归属部门已停用，禁止向其新建用户");
        }
        if (persistencePort.existsUserByUsername(username)) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "登录用户名已存在: " + username);
        }

        String pwdHash = passwordCryptoPort.hashNewPassword(command.initialPassword());
        String subject = "usr-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        PasswordChangePolicy policy = command.passwordPolicy() == null
                ? PasswordChangePolicy.MUST_CHANGE_ON_NEXT_LOGIN
                : command.passwordPolicy();

        long userId = persistencePort.insertEncryptedSignedUser(new NewEncryptedUserSpec(
                subject,
                username,
                pwdHash,
                name,
                blankToDefault(command.no(), username),
                trimToNull(command.phone()),
                dept.id(),
                policy,
                now));
        auditRecorder.recordMutation(
                String.valueOf(userId),
                "新建用户账号 " + username,
                Map.of(),
                Map.of("username", username, "subject", subject, "departmentId", dept.id()));
        return getUserDetail(userId);
    }

    /**
     * 更新管辖范围内用户的加密个人资料，仅申请目标用户 L2 行锁。
     *
     * <p>GRASP 信息专家。由持有原档案的服务识别空白或脱敏手机号，避免覆盖原值。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_UPDATED", objectType = "USER")
    public UserAdminItem updateUser(UpdateUserCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String name = requireNonBlank(command.name(), "用户真实姓名不能为空");
        VerifiedUserRecord user = requireLockedManageableUser(actor, command.userId());
        assertExpectedVersion(user.version(), command.expectedVersion(), "用户档案版本已过期，请刷新重试");

        String currentPhone = (command.phone() != null && !command.phone().isBlank() && !command.phone().contains("*"))
                ? command.phone().trim()
                : user.decryptedPhoneOrNull();
        String plainNo = blankToDefault(command.no(), user.username());
        persistencePort.saveUpdatedUserProfile(new UpdateUserProfileSpec(user.id(), name, plainNo, currentPhone));
        auditRecorder.recordMutation(
                String.valueOf(user.id()),
                "编辑用户档案 " + user.username(),
                Map.of(),
                Map.of("username", user.username()));
        return getUserDetail(user.id());
    }

    /**
     * 管理员重置用户口令并撤销原有会话。审计只记录账号及下次登录改密要求。
     *
     * <p>GRASP 控制器。在目标用户 L2 行锁内核对管辖范围与版本，再协调摘要生成、持久化和审计。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_PASSWORD_RESET", objectType = "USER")
    public UserAdminItem resetUserPassword(ResetUserPasswordCommand command) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        VerifiedUserRecord user = requireLockedManageableUser(actor, command.userId());
        assertExpectedVersion(user.version(), command.expectedVersion(), "用户档案版本已过期，请刷新重试");

        String newHash = passwordCryptoPort.hashNewPassword(command.newPassword());
        persistencePort.resetUserPasswordAndRevokeSessions(new ResetUserPasswordSpec(
                user.id(), newHash, command.passwordPolicy()));
        auditRecorder.recordMutation(
                String.valueOf(user.id()),
                "重置用户密码 " + user.username(),
                Map.of(),
                Map.of("username", user.username(), "mustChangePassword",
                        command.passwordPolicy() != PasswordChangePolicy.NO_FORCED_CHANGE));
        return getUserDetail(user.id());
    }

    /**
     * 恢复已停用或锁定的用户账号为活跃态并清零连续失败计数（仅申请目标用户 L2 行锁）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_ENABLED", objectType = "USER")
    public UserAdminItem enableUser(long userId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        VerifiedUserRecord user = requireLockedNonDeletedUser(userId);
        DepartmentRecord dept = persistencePort.findDepartmentById(user.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(user.version(), expectedVersion, "用户状态版本已过期，请刷新重试");

        persistencePort.markUserEnabledAndUnlocked(user.id());
        auditRecorder.recordMutation(
                String.valueOf(user.id()),
                "启用/解锁用户账号 " + user.username(),
                Map.of("status", user.status()),
                Map.of("status", "ACTIVE"));
        return getUserDetail(user.id());
    }

    /**
     * 停用管辖范围内的用户账号并立即吊销全部活跃会话；若目标用户持有 {@code SUPER_ADMIN}，严格按 {@code L3 -> L2} 加锁防并发停用最后两位超管写偏斜。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_DISABLED", objectType = "USER")
    public UserAdminItem disableUser(long userId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        boolean acquiredGlobalLock = acquireGlobalLockIfUserHoldsSuperAdmin(userId);
        VerifiedUserRecord user = requireLockedNonDeletedUser(userId);
        ensureSuperAdminDidNotAppearWithoutGlobalLock(user.id(), acquiredGlobalLock);
        DepartmentRecord dept = persistencePort.findDepartmentById(user.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        assertExpectedVersion(user.version(), expectedVersion, "用户状态版本已过期，请刷新重试");

        persistencePort.markUserDisabledAndRevokeSessions(user.id());
        auditRecorder.recordMutation(
                String.valueOf(user.id()),
                "停用用户账号 " + user.username(),
                Map.of("status", user.status()),
                Map.of("status", "DISABLED"));
        return getUserDetail(user.id());
    }

    /**
     * 逻辑删除用户账号：仅在持有 {@code SUPER_ADMIN} 时申请 L3 锁，否则申请 L2 用户锁 + 命中的 {@code ROLE_HOLDER_COUNT} 角色升序行锁。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_DELETED", objectType = "USER")
    public void deleteUser(long userId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        boolean acquiredGlobalLock = acquireGlobalLockIfUserHoldsSuperAdmin(userId);
        VerifiedUserRecord user = requireLockedNonDeletedUser(userId);
        ensureSuperAdminDidNotAppearWithoutGlobalLock(user.id(), acquiredGlobalLock);
        DepartmentRecord dept = persistencePort.findDepartmentById(user.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);

        lockAffectedRoleHolderCountTargets(user.id(), Set.of());
        persistencePort.markUserDeletedAndClearRoles(user.id());

        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                persistencePort.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        auditRecorder.recordMutation(
                String.valueOf(user.id()),
                "逻辑删除用户账号 " + user.username(),
                Map.of("username", user.username(), "status", user.status()),
                Map.of("status", "DELETED"));
    }

    /**
     * 跨部门调动用户至另一启用部门，清空原部门直接角色并作废旧会话（按细粒度 {@code L3(仅超管) -> L2(user) -> L2(role 升序)} 加锁）。
     *
     * <p>GRASP：控制器/用例协调者（Controller）与信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_DEPARTMENT_MOVED", objectType = "USER")
    public UserAdminItem moveUserDepartment(long userId, long targetDepartmentId, long expectedVersion) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        boolean acquiredGlobalLock = acquireGlobalLockIfUserHoldsSuperAdmin(userId);
        VerifiedUserRecord user = requireLockedNonDeletedUser(userId);
        ensureSuperAdminDidNotAppearWithoutGlobalLock(user.id(), acquiredGlobalLock);
        DepartmentRecord sourceDept = persistencePort.findDepartmentById(user.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "原所属部门不存在"));
        DepartmentRecord targetDept = persistencePort.findDepartmentById(targetDepartmentId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "目标新部门不存在"));
        assertDepartmentInOperatorSubtree(actor, sourceDept);
        assertDepartmentInOperatorSubtree(actor, targetDept);
        if (!"ENABLED".equals(targetDept.status())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "目标新部门已停用，禁止调入用户");
        }
        assertExpectedVersion(user.version(), expectedVersion, "用户档案版本已过期，请刷新重试");

        if (sourceDept.id() == targetDept.id()) {
            auditRecorder.recordMutation(
                    String.valueOf(user.id()),
                    "用户部门调动幂等保持 " + user.username(),
                    Map.of("departmentId", sourceDept.id()),
                    Map.of("departmentId", targetDept.id()));
            return getUserDetail(user.id());
        }

        lockAffectedRoleHolderCountTargets(user.id(), Set.of());
        persistencePort.moveUserToDepartmentAndClearRoles(user.id(), targetDept.id());

        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                persistencePort.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        auditRecorder.recordMutation(
                String.valueOf(user.id()),
                "跨部门调动用户 " + user.username() + ": " + sourceDept.name() + " -> " + targetDept.name(),
                Map.of("departmentCode", sourceDept.code()),
                Map.of("departmentCode", targetDept.code(), "clearedDirectRoles", true));
        return getUserDetail(user.id());
    }

    /**
     * 为管辖范围内的活跃用户单条新增一个直接角色指派（{@code ID-06}）：
     * 对普通用户**绝不申请 L3 全局锁**，仅锁定目标用户行（L2）并在命中 {@code ROLE_HOLDER_COUNT} 时按角色 ID 升序锁定受影响角色行（L2）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "USER_ROLE_ASSIGNED", objectType = "USER_ROLE")
    public UserAdminItem assignUserDirectRole(long userId, long roleId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        acquireGlobalLockIfUserHoldsSuperAdmin(userId);
        VerifiedUserRecord user = requireLockedActiveUserInEnabledDepartment(actor, userId);
        List<VerifiedUserRoleGrant> existing = persistencePort.loadVerifiedUserDirectRoles(user.id());
        Set<Long> targetSet = existing.stream()
                .map(VerifiedUserRoleGrant::roleId)
                .collect(Collectors.toCollection(TreeSet::new));
        targetSet.add(roleId);
        applyUserDirectRoleReplacement(actor, user, existing, targetSet, "单条新增用户直接角色");
        return getUserDetail(userId);
    }

    /**
     * 单条撤销管辖范围内用户的指定直接角色指派（{@code ID-06}）：
     * 仅当目标用户当前持有 {@code SUPER_ADMIN} 时前置申请 L3 全局锁，否则仅使用 L2 用户行锁 + 按需 L2 角色升序行锁。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_ROLE_REVOKED", objectType = "USER_ROLE")
    public UserAdminItem revokeUserDirectRole(long userId, long roleId) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        boolean acquiredGlobalLock = acquireGlobalLockIfUserHoldsSuperAdmin(userId);
        VerifiedUserRecord user = requireLockedManageableUser(actor, userId);
        ensureSuperAdminDidNotAppearWithoutGlobalLock(user.id(), acquiredGlobalLock);
        List<VerifiedUserRoleGrant> existing = persistencePort.loadVerifiedUserDirectRoles(user.id());
        Set<Long> targetSet = existing.stream()
                .map(VerifiedUserRoleGrant::roleId)
                .collect(Collectors.toCollection(TreeSet::new));
        if (!targetSet.remove(roleId)) {
            throw new BusinessException(BusinessErrorCode.NOT_FOUND, "该用户当前未直接持有目标角色: " + roleId);
        }
        applyUserDirectRoleReplacement(actor, user, existing, targetSet, "单条撤销用户直接角色");
        return getUserDetail(userId);
    }

    /**
     * 成套原子替换管辖范围内用户的全部直接角色集合（支持 {@code STATIC_CO} 共现角色组成套指派或撤销，{@code ID-06}）：
     * 严格遵循细粒度 {@code L3(仅超管缩权) -> L2(sys_user) -> L2(ROLE_HOLDER_COUNT 目标 sys_role 升序)} 并发隔离策略。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "USER_ROLES_REPLACED", objectType = "USER_ROLE")
    public UserAdminItem replaceUserDirectRoles(long userId, Set<Long> roleIds) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        boolean acquiredGlobalLock = acquireGlobalLockIfUserHoldsSuperAdmin(userId);
        Set<Long> requested = roleIds == null ? Set.of() : new TreeSet<>(roleIds);
        VerifiedUserRecord user = requested.isEmpty()
                ? requireLockedManageableUser(actor, userId)
                : requireLockedActiveUserInEnabledDepartment(actor, userId);
        ensureSuperAdminDidNotAppearWithoutGlobalLock(user.id(), acquiredGlobalLock);
        List<VerifiedUserRoleGrant> existing = persistencePort.loadVerifiedUserDirectRoles(user.id());
        applyUserDirectRoleReplacement(actor, user, existing, requested, "成套替换用户直接角色集合");
        return getUserDetail(userId);
    }

    /**
     * 查询管辖范围内指定用户在目标业务系统的有效角色闭包、多路径（含断路）有效界面权限与推导接口集合（{@code ROLE-05}）。
     *
     * <p>GRASP：信息专家（Information Expert）。
     */
    @Override
    @Transactional(readOnly = true)
    public UserEffectivePermissionsResult getUserEffectivePermissions(long userId, String systemCode) {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        VerifiedUserRecord user = persistencePort.findVerifiedUserById(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在: " + userId));
        DepartmentRecord dept = persistencePort.findDepartmentById(user.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        if (actor.userId() != user.id()) {
            assertDepartmentInOperatorSubtree(actor, dept);
        }
        String cleanSysCode = requireNonBlank(systemCode, "业务系统编码不能为空");
        ProvenanceSystemSnapshot sysSnap = persistencePort.loadProvenanceSystemSnapshot(cleanSysCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + cleanSysCode));

        Map<Long, RoleSummaryRecord> rolesById = persistencePort.loadAllRolesMap();
        Set<Long> enabledRoleIds = persistencePort.loadEnabledRoleIds();
        Map<Long, Set<Long>> adj = persistencePort.loadGlobalAdjacency();

        List<Long> directRoleIds = persistencePort.loadVerifiedUserDirectRoles(user.id()).stream()
                .map(VerifiedUserRoleGrant::roleId)
                .toList();
        List<SimpleRoleRef> directRefs = directRoleIds.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(DepartmentUserGovernanceService::toSimpleRoleRef)
                .toList();

        boolean userActive = "ACTIVE".equals(user.status());
        List<Long> enabledDirectSeeds = directRoleIds.stream()
                .filter(enabledRoleIds::contains)
                .toList();
        Set<Long> effectiveClosureIds = (userActive && "ENABLED".equals(sysSnap.systemStatus()))
                ? RbacDerivationAlgorithms.computeEnabledClosure(enabledDirectSeeds, enabledRoleIds, adj)
                : Set.of();
        List<SimpleRoleRef> effectiveRefs = effectiveClosureIds.stream()
                .map(rolesById::get)
                .filter(Objects::nonNull)
                .map(DepartmentUserGovernanceService::toSimpleRoleRef)
                .toList();

        List<NodeProvenanceDetailItem> nodes = ProvenanceAssemblerSupport.computeProvenanceNodes(
                sysSnap, directRoleIds, userActive, rolesById, enabledRoleIds, adj);
        Set<Long> effectiveUiIds = nodes.stream()
                .filter(NodeProvenanceDetailItem::effectivelyGranted)
                .map(NodeProvenanceDetailItem::uiResourceId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> derivedOpIds = RbacDerivationAlgorithms.deriveEffectiveApiOperationIds(
                effectiveUiIds, sysSnap.apiMappings());
        List<BoundApiSummaryItem> derivedApis = sysSnap.allSystemApis().stream()
                .filter(a -> derivedOpIds.contains(a.operationId()))
                .toList();

        return new UserEffectivePermissionsResult(
                user.id(),
                user.username(),
                user.decryptedName(),
                sysSnap.systemCode(),
                directRefs,
                effectiveRefs,
                nodes,
                derivedApis);
    }

    /**
     * 执行用户直接角色替换的准入核验、上界核验、{@code ROLE_HOLDER_COUNT} 目标角色升序行锁获取、HMAC 关系落盘与静态合规复核。
     */
    private void applyUserDirectRoleReplacement(
            OperatorContext actor,
            VerifiedUserRecord user,
            List<VerifiedUserRoleGrant> existingRows,
            Set<Long> targetRoleIds,
            String actionSummaryZh) {
        Set<Long> beforeIds = existingRows.stream()
                .map(VerifiedUserRoleGrant::roleId)
                .collect(Collectors.toCollection(TreeSet::new));
        Set<Long> addedIds = new LinkedHashSet<>(targetRoleIds);
        addedIds.removeAll(beforeIds);
        Set<Long> removedIds = new LinkedHashSet<>(beforeIds);
        removedIds.removeAll(targetRoleIds);

        Map<Long, RoleSummaryRecord> rolesById = persistencePort.loadAllRolesMap();
        Set<Long> deptAllowedIds = persistencePort.loadDepartmentAllowedRoleIds(user.departmentId());

        for (Long rid : targetRoleIds) {
            RoleSummaryRecord role = rolesById.get(rid);
            if (role == null) {
                throw new BusinessException(BusinessErrorCode.ROLE_NOT_FOUND, "角色不存在: " + rid);
            }
            if (addedIds.contains(rid)) {
                if (!"ENABLED".equals(role.status())) {
                    throw new BusinessException(BusinessErrorCode.CONFLICT, "已停用角色不能新增指派给用户: " + role.code());
                }
                if (role.builtin() && !actor.isEffectiveSuperAdmin()) {
                    throw new BusinessException(BusinessErrorCode.FORBIDDEN, "内置 SUPER_ADMIN 角色仅限有效超级管理员指派");
                }
                if (!actor.isEffectiveSuperAdmin() && !deptAllowedIds.contains(rid)) {
                    throw new BusinessException(
                            BusinessErrorCode.FORBIDDEN, "角色「" + role.name() + "」未列入目标用户所属部门的准入白名单");
                }
                assertRoleWithinOperatorCeiling(actor, role.id());
            }
        }
        for (Long remId : removedIds) {
            RoleSummaryRecord remRole = rolesById.get(remId);
            if (remRole != null && remRole.builtin() && !actor.isEffectiveSuperAdmin()) {
                throw new BusinessException(BusinessErrorCode.FORBIDDEN, "内置 SUPER_ADMIN 角色仅限有效超级管理员撤销");
            }
        }

        // 在已持有 L2 用户行锁的前提下，对变更闭包对称差集中命中 ROLE_HOLDER_COUNT 的角色按主键升序申请 L2 角色行锁
        lockAffectedRoleHolderCountTargets(beforeIds, targetRoleIds);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (removedIds.isEmpty()) {
            persistencePort.replaceUserDirectRoleRowsWithoutRevokingSessions(
                    user.id(), actor.userId(), existingRows, targetRoleIds, now);
        } else {
            persistencePort.replaceUserDirectRoleRowsAndRevokeSessions(
                    user.id(), actor.userId(), existingRows, targetRoleIds, now);
        }

        compliancePolicy.assertAllEnabledSystemsCompliant(
                persistencePort.loadGlobalStaticComplianceSnapshot(),
                persistencePort.loadGlobalAdjacency(),
                null,
                null,
                null,
                BusinessErrorCode.CONSTRAINT_VIOLATION);

        auditRecorder.recordMutation(
                String.valueOf(user.id()),
                actionSummaryZh + " (" + user.username() + ")",
                Map.of("beforeRoleIds", beforeIds),
                Map.of("afterRoleIds", targetRoleIds));
    }

    /**
     * 若目标用户当前有效持有内置 {@code SUPER_ADMIN}，则在申请任何 L2 行锁之前先申请 L3 全局协调锁。
     */
    private boolean acquireGlobalLockIfUserHoldsSuperAdmin(long userId) {
        if (persistencePort.doesUserCurrentlyHoldSuperAdmin(userId)) {
            persistencePort.acquireGlobalCoordinationLock();
            return true;
        }
        return false;
    }

    /**
     * 在未申请 L3 锁但已获取 L2 用户行锁后，复核该用户在加锁窗口内未并发获得 {@code SUPER_ADMIN}；若发生竞态变化则快速返回版本冲突重试。
     */
    private void ensureSuperAdminDidNotAppearWithoutGlobalLock(long userId, boolean acquiredGlobalLock) {
        if (!acquiredGlobalLock && persistencePort.doesUserCurrentlyHoldSuperAdmin(userId)) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, "用户超级管理员授权状态刚刚并发变更，请重试");
        }
    }

    /**
     * 按用户现有直接角色计算与目标角色集合的闭包对称差集，并对其中命中启用态 {@code ROLE_HOLDER_COUNT} 规则的角色按升序申请 L2 行锁。
     */
    private void lockAffectedRoleHolderCountTargets(long userId, Set<Long> targetDirectRoleIds) {
        Set<Long> beforeIds = persistencePort.loadVerifiedUserDirectRoles(userId).stream()
                .map(VerifiedUserRoleGrant::roleId)
                .collect(Collectors.toCollection(TreeSet::new));
        lockAffectedRoleHolderCountTargets(beforeIds, targetDirectRoleIds);
    }

    /**
     * 计算变更前后有效角色闭包的对称差集，与当前启用 {@code ROLE_HOLDER_COUNT} 目标角色取交集后按主键升序加锁。
     */
    private void lockAffectedRoleHolderCountTargets(Set<Long> beforeDirectIds, Set<Long> afterDirectIds) {
        Set<Long> constrainedRoleIds = persistencePort.loadActiveRoleHolderCountTargetRoleIds();
        if (constrainedRoleIds.isEmpty()) {
            return;
        }
        Set<Long> enabledRoleIds = persistencePort.loadEnabledRoleIds();
        Map<Long, Set<Long>> adj = persistencePort.loadGlobalAdjacency();
        List<Long> beforeEnabled = beforeDirectIds.stream().filter(enabledRoleIds::contains).toList();
        List<Long> afterEnabled = afterDirectIds.stream().filter(enabledRoleIds::contains).toList();
        Set<Long> beforeClosure = RbacDerivationAlgorithms.computeEnabledClosure(beforeEnabled, enabledRoleIds, adj);
        Set<Long> afterClosure = RbacDerivationAlgorithms.computeEnabledClosure(afterEnabled, enabledRoleIds, adj);

        Set<Long> changedClosureRoles = new TreeSet<>();
        for (Long r : beforeClosure) {
            if (!afterClosure.contains(r) && constrainedRoleIds.contains(r)) {
                changedClosureRoles.add(r);
            }
        }
        for (Long r : afterClosure) {
            if (!beforeClosure.contains(r) && constrainedRoleIds.contains(r)) {
                changedClosureRoles.add(r);
            }
        }
        if (!changedClosureRoles.isEmpty()) {
            persistencePort.lockRolesInAscendingOrder(changedClosureRoles);
        }
    }

    /** 加 L2 悲观写锁读取非删除用户。 */
    private VerifiedUserRecord requireLockedNonDeletedUser(long userId) {
        return persistencePort.lockAndVerifyUserById(userId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "目标用户不存在或已删除"));
    }

    /** GRASP 信息专家。锁定未删除用户后核对所属部门，供档案、密码与角色写入共用。 */
    private VerifiedUserRecord requireLockedManageableUser(OperatorContext actor, long userId) {
        VerifiedUserRecord user = requireLockedNonDeletedUser(userId);
        DepartmentRecord dept = persistencePort.findDepartmentById(user.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "用户归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        return user;
    }

    /** 加 L2 悲观写锁读取位于管辖子树内且账号与部门均处于活跃启用态的用户（供新增角色指派使用）。 */
    private VerifiedUserRecord requireLockedActiveUserInEnabledDepartment(OperatorContext actor, long userId) {
        VerifiedUserRecord user = requireLockedNonDeletedUser(userId);
        DepartmentRecord dept = persistencePort.findDepartmentById(user.departmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "用户归属部门不存在"));
        assertDepartmentInOperatorSubtree(actor, dept);
        if (!"ACTIVE".equals(user.status())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "目标用户未处于活跃状态，禁止新增角色指派");
        }
        if (!"ENABLED".equals(dept.status())) {
            throw new BusinessException(BusinessErrorCode.CONFLICT, "目标用户所属部门已停用，禁止新增角色指派");
        }
        return user;
    }

    /** 校验目标角色在全部启用业务系统展开的有效 UI 权限均未超出当前操作者的会话委派上界。 */
    private void assertRoleWithinOperatorCeiling(OperatorContext actor, long targetRoleId) {
        if (actor.isEffectiveSuperAdmin()) {
            return;
        }
        Set<Long> enabledRoleIds = new LinkedHashSet<>(persistencePort.loadEnabledRoleIds());
        enabledRoleIds.add(targetRoleId);
        Map<Long, Set<Long>> adj = persistencePort.loadGlobalAdjacency();
        Set<Long> roleClosure = RbacDerivationAlgorithms.computeEnabledClosure(
                List.of(targetRoleId), enabledRoleIds, adj);
        for (SystemUiGrantSnapshot sys : persistencePort.loadEnabledSystemUiGrantSnapshots()) {
            Set<Long> rawUi = new LinkedHashSet<>();
            for (Long rid : roleClosure) {
                rawUi.addAll(sys.directGrantsByRole().getOrDefault(rid, Set.of()));
            }
            Set<Long> effectiveUi = RbacDerivationAlgorithms.computeEffectiveUiIds(rawUi, sys.uiNodes());
            ceilingPolicy.assertDeltaUiWithinOperatorCeiling(actor, sys.systemCode(), effectiveUi);
        }
    }

    /** 按部门主键从最新组装的组织树中提取单节点视图。 */
    private DepartmentTreeNodeItem findDepartmentTreeItem(OperatorContext actor, long departmentId) {
        return persistencePort.assembleDepartmentTree(actor).stream()
                .filter(d -> d.id() == departmentId)
                .findFirst()
                .orElseThrow();
    }

    /** 校验目标部门位于当前操作者的管辖部门物化路径子树内。 */
    private static void assertDepartmentInOperatorSubtree(OperatorContext actor, DepartmentRecord targetDept) {
        if (targetDept.path() == null || !targetDept.path().startsWith(actor.departmentPath())) {
            throw new BusinessException(BusinessErrorCode.FORBIDDEN, "目标部门超出当前管理员的管辖部门子树范围");
        }
    }

    /** 将角色摘要记录转换为公共简要角色引用项。 */
    private static SimpleRoleRef toSimpleRoleRef(RoleSummaryRecord r) {
        return new SimpleRoleRef(r.id(), r.code(), r.name(), r.status());
    }

    /** 校验非空白字符串并返回去空白结果。 */
    private static String requireNonBlank(String val, String errZh) {
        if (val == null || val.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, errZh);
        }
        return val.trim();
    }

    /** 将空白字符串规范化为 {@code null}。 */
    private static String trimToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }

    /** 字符串为空白时返回默认值。 */
    private static String blankToDefault(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    /** 核对实体当前乐观锁版本与客户端提交的预期版本。 */
    private static void assertExpectedVersion(long actual, long expected, String errZh) {
        if (actual != expected) {
            throw new BusinessException(BusinessErrorCode.VERSION_CONFLICT, errZh);
        }
    }
}
