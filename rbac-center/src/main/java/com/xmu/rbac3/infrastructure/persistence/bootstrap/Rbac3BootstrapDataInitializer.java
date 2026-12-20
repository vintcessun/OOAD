package com.xmu.rbac3.infrastructure.persistence.bootstrap;

import com.xmu.rbac3.service.shared.constraint.ConstraintOwnership;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentAllowedRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.GrantVersionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiApiMappingEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRoleMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleHierarchyJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiApiMappingJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentAllowedRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.GrantVersionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserRoleJpaRepository;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * RBAC3 权威演示与契约审查基线数据初始化器。
 *
 * <p>在空库启动时自动写入完整满足 BCrypt、AES-256-GCM 盲索引与三表 HMAC-SHA256 签名一致性的两套真实系统：
 * <ol>
 *   <li>{@code rbac-center}：含 {@code LOGIN} 根菜单、核心受保护 UI 树与全部管理端 {@code /api/v1/*} 路由映射；</li>
 *   <li>{@code course-project-management}：对齐上游 {@code AuthorityCodes}（{@code TC/TE/CV/CR/CC/AV/UL}）与前端菜单/按钮短码；</li>
 *   <li>菱形跨系统继承图：{@code COLLEGE_DEAN -> {COURSE_AUDITOR, COURSE_LEADER} -> teacher}；</li>
 *   <li>预置 DSD 动态职责分离规则（{@code COURSE_AUDITOR} 与 {@code COURSE_SUBMITTER} 同一会话最多激活 1 个）。</li>
 * </ol>
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.bootstrap.enabled", havingValue = "true", matchIfMissing = true)
public class Rbac3BootstrapDataInitializer implements ApplicationRunner {

    private static final List<String> SIX_SWITCH_CATEGORIES = List.of(
            "USER_ROLE_CARDINALITY",
            "USER_ROLE_MUTUAL_EXCLUSION",
            "USER_ROLE_CO_OCCURRENCE",
            "ROLE_PERMISSION_CARDINALITY",
            "ROLE_PERMISSION_MUTUAL_EXCLUSION",
            "ROLE_PERMISSION_CO_OCCURRENCE");

    @Value("${app.bootstrap.admin-password:Rbac3@2026}")
    private String adminPassword;
    @Value("${app.bootstrap.teacher-password:Rbac3@2026}")
    private String teacherPassword;
    @Value("${app.bootstrap.dual-password:Rbac3@2026}")
    private String dualPassword;
    @Value("${app.bootstrap.student-password:Rbac3@2026}")
    private String studentPassword;

    private final GrantVersionJpaRepository grantVersionRepo;
    private final SystemJpaRepository systemRepo;
    private final SystemConstraintSwitchJpaRepository switchRepo;
    private final DepartmentJpaRepository departmentRepo;
    private final DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo;
    private final RoleJpaRepository roleRepo;
    private final RoleHierarchyJpaRepository hierarchyRepo;
    private final UiResourceJpaRepository uiResourceRepo;
    private final ApiOperationJpaRepository apiOperationRepo;
    private final UiApiMappingJpaRepository uiApiMappingRepo;
    private final RoleUiResourceJpaRepository roleUiRepo;
    private final ConstraintRuleJpaRepository constraintRepo;
    private final ConstraintRoleMemberJpaRepository constraintRoleMemberRepo;
    private final UserJpaRepository userRepo;
    private final UserRoleJpaRepository userRoleRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final FieldEncryptionPort fieldEncryptionPort;
    private final PasswordCryptoPort passwordCryptoPort;

    /**
     * 装配基线种子数据自举所需的各表 JPA 仓储、行签名组件及密码学端口。
     *
     * <p>职责：在空库首次启动或契约测试重置后直接初始化自举表数据，不再借道宽泛的共享业务支持类暴露仓储 getter。
     * <p>GRASP：创建者（Creator）与纯虚构（Pure Fabrication）。专职负责开发与测试环境基线种子的加密签名落库，与运行期业务处理完全分离。
     *
     * @param grantVersionRepo          全局协调版本号表仓储
     * @param systemRepo                业务系统表仓储
     * @param switchRepo                系统约束开关表仓储
     * @param departmentRepo            组织部门表仓储
     * @param departmentAllowedRoleRepo 部门角色准入表仓储
     * @param roleRepo                  角色主表仓储
     * @param hierarchyRepo             角色继承关系表仓储
     * @param uiResourceRepo            UI 资源树表仓储
     * @param apiOperationRepo          API 操作登记表仓储
     * @param uiApiMappingRepo          UI-API 映射表仓储
     * @param roleUiRepo                角色直接 UI 授权表仓储
     * @param constraintRepo            约束规则主表仓储
     * @param constraintRoleMemberRepo  约束角色成员表仓储
     * @param userRepo                  用户主表仓储
     * @param userRoleRepo              用户直接角色关系表仓储
     * @param hmacSupport               三表 HMAC 签名辅助组件
     * @param fieldEncryptionPort       用户 PII AES-256-GCM 加密端口
     * @param passwordCryptoPort        BCrypt 口令哈希端口
     */
    public Rbac3BootstrapDataInitializer(
            GrantVersionJpaRepository grantVersionRepo,
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            DepartmentJpaRepository departmentRepo,
            DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo,
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            UserJpaRepository userRepo,
            UserRoleJpaRepository userRoleRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            FieldEncryptionPort fieldEncryptionPort,
            PasswordCryptoPort passwordCryptoPort) {
        this.grantVersionRepo = grantVersionRepo;
        this.systemRepo = systemRepo;
        this.switchRepo = switchRepo;
        this.departmentRepo = departmentRepo;
        this.departmentAllowedRoleRepo = departmentAllowedRoleRepo;
        this.roleRepo = roleRepo;
        this.hierarchyRepo = hierarchyRepo;
        this.uiResourceRepo = uiResourceRepo;
        this.apiOperationRepo = apiOperationRepo;
        this.uiApiMappingRepo = uiApiMappingRepo;
        this.roleUiRepo = roleUiRepo;
        this.constraintRepo = constraintRepo;
        this.constraintRoleMemberRepo = constraintRoleMemberRepo;
        this.userRepo = userRepo;
        this.userRoleRepo = userRoleRepo;
        this.hmacSupport = hmacSupport;
        this.fieldEncryptionPort = fieldEncryptionPort;
        this.passwordCryptoPort = passwordCryptoPort;
    }

    /**
     * Spring Boot 应用启动完成回调：若数据库尚无业务系统记录则自动写入完整基线种子数据。
     *
     * <p>职责：幂等触发空库自举。
     *
     * @param args 启动命令行参数
     */
    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (systemRepo.count() > 0) {
            return;
        }
        seedBaselineData();
    }

    /**
     * 在单事务内幂等写入两套接入系统、单根部门树、跨系统菱形角色继承图、UI-API 映射、DSD 约束与 4 名加密验签基线用户。
     *
     * <p>职责：供启动自举及三范式等价契约测试在清库后重建字节级一致的权威加密签名种子。
     * <p>GRASP：创建者（Creator）。统一保障每条种子记录同时满足外键约束、AES-GCM AAD 绑定与三表 HMAC 签名一致性。
     */
    @Transactional
    public void seedBaselineData() {
        systemRepo.flush();
        if (systemRepo.count() > 0) {
            return;
        }
        Instant now = Instant.parse("2026-12-08T08:00:00Z");

        if (!grantVersionRepo.existsById((short) 1)) {
            grantVersionRepo.save(new GrantVersionEntity((short) 1, 1L));
        }

        // V3 在空库上执行时已经写入全局归属与开关，不重复写入或覆盖管理员设置。
        var globalSwitches = switchRepo.findByIdSystemId(ConstraintOwnership.GLOBAL_ID);
        if (globalSwitches.isEmpty()) {
            switchRepo.insertOwner(ConstraintOwnership.GLOBAL_ID, null);
        }
        for (String category : SIX_SWITCH_CATEGORIES) {
            if (!category.startsWith("USER_ROLE_")
                    || globalSwitches.stream().anyMatch(sw -> category.equals(sw.getId().getCategory()))) continue;
            SystemConstraintSwitchEntity sw = new SystemConstraintSwitchEntity();
            sw.setId(new SystemConstraintSwitchEntity.IdKey(ConstraintOwnership.GLOBAL_ID, category));
            sw.setEnabled(true);
            switchRepo.save(sw);
        }

        SystemEntity rbacSys = createSystem("rbac-center", "统一身份与权限中心");
        SystemEntity cpmSys = createSystem("course-project-management", "课程项目管理系统");

        DepartmentEntity rootDept = createDept(null, "XMU", "厦门大学", "ENABLED", "/1/");
        DepartmentEntity infoDept = createDept(rootDept.getId(), "XMU-INFO", "信息学院", "ENABLED", "/1/2/");
        infoDept.setPath("/1/" + infoDept.getId() + "/");
        departmentRepo.save(infoDept);
        DepartmentEntity seDept = createDept(infoDept.getId(), "XMU-SE", "软件工程系", "ENABLED", "/1/2/3/");
        seDept.setPath(infoDept.getPath() + seDept.getId() + "/");
        departmentRepo.save(seDept);
        DepartmentEntity disabledLeaf = createDept(infoDept.getId(), "XMU-LEGACY", "历史归档教研室", "DISABLED", "/1/2/4/");
        disabledLeaf.setPath(infoDept.getPath() + disabledLeaf.getId() + "/");
        departmentRepo.save(disabledLeaf);

        RoleEntity superAdmin = createRole("SUPER_ADMIN", "超级管理员", "内置全局最高权限角色", "ENABLED", true);
        RoleEntity collegeDean = createRole("COLLEGE_DEAN", "学院教学院长", "跨系统菱形继承顶点角色", "ENABLED", false);
        RoleEntity courseAuditor = createRole("COURSE_AUDITOR", "学院课程审核员", "负责课程立项终审", "ENABLED", false);
        RoleEntity courseLeader = createRole("COURSE_LEADER", "课程组长角色", "负责课程维护与复制", "ENABLED", false);
        RoleEntity teacherBase = createRole("teacher", "任课教师", "基础教师角色", "ENABLED", false);
        RoleEntity courseSubmitter = createRole("COURSE_SUBMITTER", "课程申报制单员", "与课程审核员构成 DSD 动态职责分离", "ENABLED", false);
        RoleEntity studentRole = createRole("student", "选课学生", "课程项目学生角色", "ENABLED", false);
        RoleEntity courseAdmin = createRole("admin", "课程系统管理员", "课程项目管理系统管理员角色", "ENABLED", false);

        addEdge(collegeDean.getId(), courseAuditor.getId());
        addEdge(collegeDean.getId(), courseLeader.getId());
        addEdge(courseAuditor.getId(), teacherBase.getId());
        addEdge(courseLeader.getId(), teacherBase.getId());

        allowDeptRole(rootDept.getId(), superAdmin.getId());
        allowDeptRole(rootDept.getId(), collegeDean.getId());
        allowDeptRole(rootDept.getId(), courseAdmin.getId());
        allowDeptRole(rootDept.getId(), courseAuditor.getId());
        allowDeptRole(rootDept.getId(), courseLeader.getId());
        allowDeptRole(rootDept.getId(), teacherBase.getId());
        allowDeptRole(infoDept.getId(), teacherBase.getId());
        allowDeptRole(infoDept.getId(), courseLeader.getId());
        allowDeptRole(infoDept.getId(), courseAuditor.getId());
        allowDeptRole(infoDept.getId(), courseSubmitter.getId());
        allowDeptRole(seDept.getId(), teacherBase.getId());
        allowDeptRole(seDept.getId(), studentRole.getId());

        UiResourceEntity rbacLogin = createUi(rbacSys.getId(), null, "MENU", "LOGIN", "登录权限中心", "/login", true);

        UiResourceEntity rbacDirOrg = createUi(rbacSys.getId(), rbacLogin.getId(), "DIRECTORY", "DIR_ORG", "用户与部门", null, false);
        UiResourceEntity rbacMenuUser = createUi(rbacSys.getId(), rbacDirOrg.getId(), "MENU", "USER_VIEW", "用户管理", "/users", false);
        UiResourceEntity rbacBtnUserEdit = createUi(rbacSys.getId(), rbacMenuUser.getId(), "BUTTON", "USER_EDIT", "新建编辑与调动用户", null, false);
        UiResourceEntity rbacBtnUserRole = createUi(rbacSys.getId(), rbacMenuUser.getId(), "BUTTON", "USER_ROLE_EDIT", "维护用户角色指派", null, false);
        UiResourceEntity rbacMenuDept = createUi(rbacSys.getId(), rbacDirOrg.getId(), "MENU", "DEPT_VIEW", "部门与角色准入", "/departments", false);
        UiResourceEntity rbacBtnDeptEdit = createUi(rbacSys.getId(), rbacMenuDept.getId(), "BUTTON", "DEPT_EDIT", "维护部门与角色准入", null, false);

        UiResourceEntity rbacDirGov = createUi(rbacSys.getId(), rbacLogin.getId(), "DIRECTORY", "DIR_GOV", "角色与授权治理", null, true);
        UiResourceEntity rbacMenuHier = createUi(rbacSys.getId(), rbacDirGov.getId(), "MENU", "ROLE_HIER_VIEW", "角色与系统授权", "/roles", true);
        UiResourceEntity rbacBtnRoleManage = createUi(rbacSys.getId(), rbacMenuHier.getId(), "BUTTON", "ROLE_MANAGE", "新建编辑与启停角色", null, false);
        UiResourceEntity rbacBtnEdgeAdd = createUi(rbacSys.getId(), rbacMenuHier.getId(), "BUTTON", "ROLE_EDGE_ADD", "添加角色继承边", null, true);
        UiResourceEntity rbacBtnEdgeDel = createUi(rbacSys.getId(), rbacMenuHier.getId(), "BUTTON", "ROLE_EDGE_DEL", "移除角色继承边", null, true);
        UiResourceEntity rbacBtnGrantSave = createUi(rbacSys.getId(), rbacMenuHier.getId(), "BUTTON", "ROLE_GRANT_SAVE", "保存角色系统赋权", null, true);
        UiResourceEntity rbacMenuCon = createUi(rbacSys.getId(), rbacDirGov.getId(), "MENU", "CONSTRAINT_VIEW", "访问约束", "/constraints", true);
        UiResourceEntity rbacBtnConEdit = createUi(rbacSys.getId(), rbacMenuCon.getId(), "BUTTON", "CONSTRAINT_EDIT", "创建编辑与启停约束规则", null, true);
        UiResourceEntity rbacBtnConDel = createUi(rbacSys.getId(), rbacMenuCon.getId(), "BUTTON", "CONSTRAINT_DEL", "删除已停用约束", null, true);

        UiResourceEntity rbacDirApp = createUi(rbacSys.getId(), rbacLogin.getId(), "DIRECTORY", "DIR_APP", "应用与资源", null, false);
        UiResourceEntity rbacMenuSys = createUi(rbacSys.getId(), rbacDirApp.getId(), "MENU", "SYSTEM_VIEW", "系统登记", "/systems", false);
        UiResourceEntity rbacBtnSysEdit = createUi(rbacSys.getId(), rbacMenuSys.getId(), "BUTTON", "SYSTEM_EDIT", "新建编辑与启停业务系统", null, false);
        UiResourceEntity rbacMenuRes = createUi(rbacSys.getId(), rbacDirApp.getId(), "MENU", "RESOURCE_VIEW", "权限目录与接口关联", "/resources", false);
        UiResourceEntity rbacBtnResEdit = createUi(rbacSys.getId(), rbacMenuRes.getId(), "BUTTON", "RESOURCE_EDIT", "维护权限目录与接口绑定", null, false);
        UiResourceEntity rbacBtnManifestSync = createUi(rbacSys.getId(), rbacMenuRes.getId(), "BUTTON", "MANIFEST_SYNC", "导入同步系统资源清单", null, false);

        UiResourceEntity rbacDirObs = createUi(rbacSys.getId(), rbacLogin.getId(), "DIRECTORY", "DIR_OBS", "审计与排查", null, false);
        UiResourceEntity rbacMenuAudit = createUi(rbacSys.getId(), rbacDirObs.getId(), "MENU", "AUDIT_VIEW", "操作审计", "/audit", false);
        UiResourceEntity rbacMenuSim = createUi(rbacSys.getId(), rbacDirObs.getId(), "MENU", "AUTHZ_SIM_VIEW", "鉴权排查", "/authorization", true);
        UiResourceEntity rbacMenuLog = createUi(rbacSys.getId(), rbacDirObs.getId(), "MENU", "MONGO_LOG_VIEW", "运行与安全日志", "/system-logs", true);

        createApi(rbacSys.getId(), "getSessionProfile", "GET", "/api/v1/session/profile", "AUTHENTICATED", true);
        ApiOperationEntity opGetHier = createApi(rbacSys.getId(), "getGlobalRoleHierarchy", "GET", "/api/v1/role-hierarchy", "PROTECTED", true);
        ApiOperationEntity opAddEdge = createApi(rbacSys.getId(), "addRoleInheritanceEdge", "POST", "/api/v1/role-hierarchy/edges", "PROTECTED", true);
        ApiOperationEntity opDelEdge = createApi(rbacSys.getId(), "removeRoleInheritanceEdge", "DELETE", "/api/v1/role-hierarchy/edges/{seniorRoleId}/{juniorRoleId}", "PROTECTED", true);
        ApiOperationEntity opCreateRole = createApi(rbacSys.getId(), "createGlobalRole", "POST", "/api/v1/roles", "PROTECTED", false);
        ApiOperationEntity opUpdateRole = createApi(rbacSys.getId(), "updateGlobalRole", "PUT", "/api/v1/roles/{roleId}", "PROTECTED", false);
        ApiOperationEntity opStatusRole = createApi(rbacSys.getId(), "changeGlobalRoleStatus", "PUT", "/api/v1/roles/{roleId}/status", "PROTECTED", false);
        ApiOperationEntity opDelRole = createApi(rbacSys.getId(), "deleteGlobalRole", "DELETE", "/api/v1/roles/{roleId}", "PROTECTED", false);
        ApiOperationEntity opGetGrant = createApi(rbacSys.getId(), "getRoleSystemGrants", "GET", "/api/v1/roles/{roleId}/grants/{systemCode}", "PROTECTED", true);
        ApiOperationEntity opPutGrant = createApi(rbacSys.getId(), "replaceRoleSystemGrants", "PUT", "/api/v1/roles/{roleId}/grants/{systemCode}", "PROTECTED", true);
        ApiOperationEntity opGetRoleProv = createApi(rbacSys.getId(), "getRoleProvenanceDetails", "GET", "/api/v1/roles/{roleId}/provenance/{systemCode}", "PROTECTED", true);

        ApiOperationEntity opListCon = createApi(rbacSys.getId(), "listSystemConstraints", "GET", "/api/v1/systems/{systemCode}/constraints", "PROTECTED", true);
        ApiOperationEntity opCreateCon = createApi(rbacSys.getId(), "createConstraintRule", "POST", "/api/v1/systems/{systemCode}/constraints", "PROTECTED", true);
        ApiOperationEntity opUpdateCon = createApi(rbacSys.getId(), "updateConstraintRule", "PUT", "/api/v1/constraints/{constraintId}", "PROTECTED", false);
        ApiOperationEntity opStatusCon = createApi(rbacSys.getId(), "changeConstraintRuleStatus", "PUT", "/api/v1/constraints/{constraintId}/status", "PROTECTED", true);
        ApiOperationEntity opDelCon = createApi(rbacSys.getId(), "deleteDisabledConstraintRule", "DELETE", "/api/v1/constraints/{constraintId}", "PROTECTED", true);
        ApiOperationEntity opSwitch = createApi(rbacSys.getId(), "toggleSystemConstraintSwitch", "PUT", "/api/v1/systems/{systemId}/constraint-switches/{category}", "PROTECTED", true);

        ApiOperationEntity opListSys = createApi(rbacSys.getId(), "listSystems", "GET", "/api/v1/systems", "PROTECTED", true);
        ApiOperationEntity opCreateSys = createApi(rbacSys.getId(), "createSystem", "POST", "/api/v1/systems", "PROTECTED", false);
        ApiOperationEntity opUpdateSys = createApi(rbacSys.getId(), "updateSystem", "PUT", "/api/v1/systems/{systemId}", "PROTECTED", false);
        ApiOperationEntity opStatusSys = createApi(rbacSys.getId(), "changeSystemStatus", "PUT", "/api/v1/systems/{systemId}/status", "PROTECTED", false);

        ApiOperationEntity opGetCatalog = createApi(rbacSys.getId(), "getSystemResourceCatalog", "GET", "/api/v1/systems/{systemCode}/resource-catalog", "PROTECTED", true);
        ApiOperationEntity opCreateUi = createApi(rbacSys.getId(), "createUiResource", "POST", "/api/v1/systems/{systemCode}/ui-resources", "PROTECTED", false);
        ApiOperationEntity opUpdateUi = createApi(rbacSys.getId(), "updateUiResource", "PUT", "/api/v1/ui-resources/{resourceId}", "PROTECTED", false);
        ApiOperationEntity opStatusUi = createApi(rbacSys.getId(), "changeUiResourceStatus", "PUT", "/api/v1/ui-resources/{resourceId}/status", "PROTECTED", false);
        ApiOperationEntity opDelUi = createApi(rbacSys.getId(), "deleteUiResource", "DELETE", "/api/v1/ui-resources/{resourceId}", "PROTECTED", false);
        ApiOperationEntity opPutUiApis = createApi(rbacSys.getId(), "replaceUiResourceApiMappings", "PUT", "/api/v1/ui-resources/{resourceId}/api-mappings", "PROTECTED", false);
        ApiOperationEntity opCreateApi = createApi(rbacSys.getId(), "createApiOperation", "POST", "/api/v1/systems/{systemCode}/api-operations", "PROTECTED", false);
        ApiOperationEntity opUpdateApi = createApi(rbacSys.getId(), "updateApiOperation", "PUT", "/api/v1/api-operations/{apiId}", "PROTECTED", false);
        ApiOperationEntity opStatusApi = createApi(rbacSys.getId(), "changeApiOperationStatus", "PUT", "/api/v1/api-operations/{apiId}/status", "PROTECTED", false);
        ApiOperationEntity opDelApi = createApi(rbacSys.getId(), "deleteApiOperation", "DELETE", "/api/v1/api-operations/{apiId}", "PROTECTED", false);
        ApiOperationEntity opPreviewManifest = createApi(rbacSys.getId(), "previewSystemManifest", "POST", "/api/v1/systems/{systemCode}/manifest/preview", "PROTECTED", false);
        ApiOperationEntity opSyncManifest = createApi(rbacSys.getId(), "syncSystemManifest", "POST", "/api/v1/systems/{systemCode}/manifest/sync", "PROTECTED", false);

        ApiOperationEntity opGetDeptTree = createApi(rbacSys.getId(), "getDepartmentTree", "GET", "/api/v1/departments/tree", "PROTECTED", false);
        ApiOperationEntity opCreateDept = createApi(rbacSys.getId(), "createDepartment", "POST", "/api/v1/departments", "PROTECTED", false);
        ApiOperationEntity opUpdateDept = createApi(rbacSys.getId(), "updateDepartment", "PUT", "/api/v1/departments/{departmentId}", "PROTECTED", false);
        ApiOperationEntity opStatusDept = createApi(rbacSys.getId(), "changeDepartmentStatus", "PUT", "/api/v1/departments/{departmentId}/status", "PROTECTED", false);
        ApiOperationEntity opDelDept = createApi(rbacSys.getId(), "deleteDepartment", "DELETE", "/api/v1/departments/{departmentId}", "PROTECTED", false);
        ApiOperationEntity opPreviewDeptRoles = createApi(rbacSys.getId(), "previewDepartmentAllowedRoles", "POST", "/api/v1/departments/{departmentId}/allowed-roles/preview", "PROTECTED", false);
        ApiOperationEntity opPutDeptRoles = createApi(rbacSys.getId(), "replaceDepartmentAllowedRoles", "PUT", "/api/v1/departments/{departmentId}/allowed-roles", "PROTECTED", false);

        ApiOperationEntity opSearchUsers = createApi(rbacSys.getId(), "searchUsers", "GET", "/api/v1/users", "PROTECTED", false);
        ApiOperationEntity opGetUserDetail = createApi(rbacSys.getId(), "getUserDetail", "GET", "/api/v1/users/{userId}", "PROTECTED", false);
        ApiOperationEntity opCreateUser = createApi(rbacSys.getId(), "createUser", "POST", "/api/v1/users", "PROTECTED", false);
        ApiOperationEntity opUpdateUser = createApi(rbacSys.getId(), "updateUser", "PUT", "/api/v1/users/{userId}", "PROTECTED", false);
        ApiOperationEntity opResetUserPassword = createApi(rbacSys.getId(), "resetUserPassword", "PUT", "/api/v1/users/{userId}/password", "PROTECTED", false);
        ApiOperationEntity opStatusUser = createApi(rbacSys.getId(), "changeUserStatus", "PUT", "/api/v1/users/{userId}/status", "PROTECTED", false);
        ApiOperationEntity opDelUser = createApi(rbacSys.getId(), "deleteUser", "DELETE", "/api/v1/users/{userId}", "PROTECTED", false);
        ApiOperationEntity opMoveUserDept = createApi(rbacSys.getId(), "moveUserDepartment", "PUT", "/api/v1/users/{userId}/department", "PROTECTED", false);
        ApiOperationEntity opAssignUserRole = createApi(rbacSys.getId(), "assignUserDirectRole", "POST", "/api/v1/users/{userId}/roles", "PROTECTED", false);
        ApiOperationEntity opRevokeUserRole = createApi(rbacSys.getId(), "revokeUserDirectRole", "DELETE", "/api/v1/users/{userId}/roles/{roleId}", "PROTECTED", false);
        ApiOperationEntity opReplaceUserRoles = createApi(rbacSys.getId(), "replaceUserDirectRoles", "PUT", "/api/v1/users/{userId}/roles", "PROTECTED", false);
        ApiOperationEntity opUserEffPerms = createApi(rbacSys.getId(), "getUserEffectivePermissions", "GET", "/api/v1/users/{userId}/effective-permissions/{systemCode}", "PROTECTED", false);

        ApiOperationEntity opMongoLog = createApi(rbacSys.getId(), "queryMongoSystemLogs", "GET", "/api/v1/system-logs", "PROTECTED", true);
        ApiOperationEntity opAdminAuditLog = createApi(rbacSys.getId(), "queryAdminAuditLogs", "GET", "/api/v1/audit-logs", "PROTECTED", true);
        ApiOperationEntity opEvalAuthz = createApi(rbacSys.getId(), "evaluateAuthorization", "POST", "/api/v1/authorization/evaluations", "PROTECTED", true);
        ApiOperationEntity opExplainAuthz = createApi(rbacSys.getId(), "explainAuthorization", "POST", "/api/v1/authorization/explanations", "PROTECTED", true);

        for (UiResourceEntity sysReader : List.of(rbacMenuSys, rbacMenuRes, rbacMenuHier, rbacMenuCon, rbacMenuSim, rbacMenuAudit, rbacMenuLog, rbacMenuUser)) {
            mapUiApi(rbacSys.getId(), sysReader.getId(), opListSys.getId());
        }
        for (UiResourceEntity roleReader : List.of(rbacMenuHier, rbacMenuCon, rbacMenuUser, rbacMenuDept, rbacMenuSim)) {
            mapUiApi(rbacSys.getId(), roleReader.getId(), opGetHier.getId());
        }
        for (UiResourceEntity catReader : List.of(rbacMenuRes, rbacMenuHier, rbacMenuCon, rbacMenuSim)) {
            mapUiApi(rbacSys.getId(), catReader.getId(), opGetCatalog.getId());
        }
        mapUiApi(rbacSys.getId(), rbacMenuHier.getId(), opGetGrant.getId());
        mapUiApi(rbacSys.getId(), rbacMenuHier.getId(), opGetRoleProv.getId());
        mapUiApi(rbacSys.getId(), rbacBtnRoleManage.getId(), opCreateRole.getId());
        mapUiApi(rbacSys.getId(), rbacBtnRoleManage.getId(), opUpdateRole.getId());
        mapUiApi(rbacSys.getId(), rbacBtnRoleManage.getId(), opStatusRole.getId());
        mapUiApi(rbacSys.getId(), rbacBtnRoleManage.getId(), opDelRole.getId());
        mapUiApi(rbacSys.getId(), rbacBtnEdgeAdd.getId(), opAddEdge.getId());
        mapUiApi(rbacSys.getId(), rbacBtnEdgeDel.getId(), opDelEdge.getId());
        mapUiApi(rbacSys.getId(), rbacBtnGrantSave.getId(), opPutGrant.getId());

        mapUiApi(rbacSys.getId(), rbacMenuCon.getId(), opListCon.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConEdit.getId(), opCreateCon.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConEdit.getId(), opUpdateCon.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConEdit.getId(), opStatusCon.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConEdit.getId(), opSwitch.getId());
        mapUiApi(rbacSys.getId(), rbacBtnSysEdit.getId(), opSwitch.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConDel.getId(), opDelCon.getId());

        mapUiApi(rbacSys.getId(), rbacBtnSysEdit.getId(), opCreateSys.getId());
        mapUiApi(rbacSys.getId(), rbacBtnSysEdit.getId(), opUpdateSys.getId());
        mapUiApi(rbacSys.getId(), rbacBtnSysEdit.getId(), opStatusSys.getId());

        mapUiApi(rbacSys.getId(), rbacMenuRes.getId(), opPreviewManifest.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opCreateUi.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opUpdateUi.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opStatusUi.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opDelUi.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opPutUiApis.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opCreateApi.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opUpdateApi.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opStatusApi.getId());
        mapUiApi(rbacSys.getId(), rbacBtnResEdit.getId(), opDelApi.getId());
        mapUiApi(rbacSys.getId(), rbacBtnManifestSync.getId(), opPreviewManifest.getId());
        mapUiApi(rbacSys.getId(), rbacBtnManifestSync.getId(), opSyncManifest.getId());

        mapUiApi(rbacSys.getId(), rbacMenuDept.getId(), opGetDeptTree.getId());
        mapUiApi(rbacSys.getId(), rbacMenuUser.getId(), opGetDeptTree.getId());
        mapUiApi(rbacSys.getId(), rbacMenuSim.getId(), opGetDeptTree.getId());
        mapUiApi(rbacSys.getId(), rbacMenuDept.getId(), opPreviewDeptRoles.getId());
        mapUiApi(rbacSys.getId(), rbacBtnDeptEdit.getId(), opCreateDept.getId());
        mapUiApi(rbacSys.getId(), rbacBtnDeptEdit.getId(), opUpdateDept.getId());
        mapUiApi(rbacSys.getId(), rbacBtnDeptEdit.getId(), opStatusDept.getId());
        mapUiApi(rbacSys.getId(), rbacBtnDeptEdit.getId(), opDelDept.getId());
        mapUiApi(rbacSys.getId(), rbacBtnDeptEdit.getId(), opPreviewDeptRoles.getId());
        mapUiApi(rbacSys.getId(), rbacBtnDeptEdit.getId(), opPutDeptRoles.getId());

        mapUiApi(rbacSys.getId(), rbacMenuUser.getId(), opSearchUsers.getId());
        mapUiApi(rbacSys.getId(), rbacMenuSim.getId(), opSearchUsers.getId());
        mapUiApi(rbacSys.getId(), rbacMenuAudit.getId(), opSearchUsers.getId());
        mapUiApi(rbacSys.getId(), rbacMenuUser.getId(), opGetUserDetail.getId());
        mapUiApi(rbacSys.getId(), rbacMenuUser.getId(), opUserEffPerms.getId());
        mapUiApi(rbacSys.getId(), rbacMenuSim.getId(), opUserEffPerms.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserEdit.getId(), opCreateUser.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserEdit.getId(), opUpdateUser.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserEdit.getId(), opResetUserPassword.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserEdit.getId(), opStatusUser.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserEdit.getId(), opDelUser.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserEdit.getId(), opMoveUserDept.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserRole.getId(), opAssignUserRole.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserRole.getId(), opRevokeUserRole.getId());
        mapUiApi(rbacSys.getId(), rbacBtnUserRole.getId(), opReplaceUserRoles.getId());

        mapUiApi(rbacSys.getId(), rbacMenuLog.getId(), opMongoLog.getId());
        mapUiApi(rbacSys.getId(), rbacMenuLog.getId(), opAdminAuditLog.getId());
        mapUiApi(rbacSys.getId(), rbacMenuAudit.getId(), opAdminAuditLog.getId());
        mapUiApi(rbacSys.getId(), rbacMenuSim.getId(), opEvalAuthz.getId());
        mapUiApi(rbacSys.getId(), rbacMenuSim.getId(), opExplainAuthz.getId());

        long cid = cpmSys.getId();
        UiResourceEntity cpmLOGIN = createUi(cid, null, "MENU", "LOGIN", "登录课程项目管理系统", "/entry", false);
        UiResourceEntity adminDirectory = createUi(cid, cpmLOGIN.getId(), "DIRECTORY", "DIR_CPM_ADMIN", "课程管理后台", null, false);
        UiResourceEntity cpmMCO = createUi(cid, adminDirectory.getId(), "MENU", "MCO", "课程管理", "/admin/courses", false);
        UiResourceEntity cpmMCOR = createUi(cid, cpmMCO.getId(), "BUTTON", "MCOR", "审核课程", null, false);
        UiResourceEntity cpmMCOE = createUi(cid, cpmMCO.getId(), "BUTTON", "MCOE", "申报和编辑课程", null, false);
        UiResourceEntity cpmMCOC = createUi(cid, cpmMCO.getId(), "BUTTON", "MCOC", "复制课程", null, false);
        UiResourceEntity cpmMCOD = createUi(cid, cpmMCO.getId(), "BUTTON", "MCOD", "删除课程", null, false);
        UiResourceEntity cpmMCOT = createUi(cid, cpmMCO.getId(), "BUTTON", "MCOT", "课程团队", null, false);
        UiResourceEntity cpmMCOS = createUi(cid, cpmMCO.getId(), "BUTTON", "MCOS", "重置课程", null, false);
        UiResourceEntity cpmMTR = createUi(cid, adminDirectory.getId(), "MENU", "MTR", "学期管理", "/admin/terms", false);
        UiResourceEntity cpmMTRC = createUi(cid, cpmMTR.getId(), "BUTTON", "MTRC", "新建学期", null, false);
        UiResourceEntity cpmMTRE = createUi(cid, cpmMTR.getId(), "BUTTON", "MTRE", "编辑学期", null, false);
        UiResourceEntity cpmMTRD = createUi(cid, cpmMTR.getId(), "BUTTON", "MTRD", "删除学期", null, false);
        UiResourceEntity cpmMTRM = createUi(cid, cpmMTR.getId(), "BUTTON", "MTRM", "管理当前学期", null, false);
        UiResourceEntity cpmMTE = createUi(cid, adminDirectory.getId(), "MENU", "MTE", "教师管理", "/admin/teachers", false);
        UiResourceEntity cpmMTEC = createUi(cid, cpmMTE.getId(), "BUTTON", "MTEC", "新建教师", null, false);
        UiResourceEntity cpmMTEE = createUi(cid, cpmMTE.getId(), "BUTTON", "MTEE", "编辑教师", null, false);
        UiResourceEntity cpmMTED = createUi(cid, cpmMTE.getId(), "BUTTON", "MTED", "删除教师", null, false);
        UiResourceEntity cpmMTEL = createUi(cid, cpmMTE.getId(), "BUTTON", "MTEL", "查询组织目录", null, false);
        UiResourceEntity cpmMLG = createUi(cid, adminDirectory.getId(), "MENU", "MLG", "审计日志", "/admin/logs", false);
        UiResourceEntity cpmTEACH = createUi(cid, cpmLOGIN.getId(), "MENU", "TEACH", "我的教学", "/teacher/courses", false);
        UiResourceEntity cpmSTUDY = createUi(cid, cpmLOGIN.getId(), "MENU", "project.submit", "学生项目", "/student/courses", false);
        UiResourceEntity cpmLEARN = createUi(cid, cpmLOGIN.getId(), "MENU", "LEARN", "课程成员操作", "/courses", false);

        // 上游 DDD 按短码检查管理能力，网关按 OpenAPI operationId 拦截业务路由。
        // 二者从同一个界面资源推导，短码与代理路径使用独立的登记空间。
        mapUiApi(cid, cpmMTRC.getId(), createApi(cid, "TC", "GET", "/auth/api-permissions/TC", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTRE.getId(), createApi(cid, "TE", "GET", "/auth/api-permissions/TE", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTRD.getId(), createApi(cid, "TD", "GET", "/auth/api-permissions/TD", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTRM.getId(), createApi(cid, "TCM", "GET", "/auth/api-permissions/TCM", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTE.getId(), createApi(cid, "TV", "GET", "/auth/api-permissions/TV", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTEC.getId(), createApi(cid, "TEC", "GET", "/auth/api-permissions/TEC", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTEE.getId(), createApi(cid, "TEE", "GET", "/auth/api-permissions/TEE", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTED.getId(), createApi(cid, "TED", "GET", "/auth/api-permissions/TED", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTEL.getId(), createApi(cid, "UL", "GET", "/auth/api-permissions/UL", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCO.getId(), createApi(cid, "CV", "GET", "/auth/api-permissions/CV", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOR.getId(), createApi(cid, "CR", "GET", "/auth/api-permissions/CR", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOE.getId(), createApi(cid, "CE", "GET", "/auth/api-permissions/CE", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOD.getId(), createApi(cid, "CD", "GET", "/auth/api-permissions/CD", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOT.getId(), createApi(cid, "CTM", "GET", "/auth/api-permissions/CTM", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOC.getId(), createApi(cid, "CC", "GET", "/auth/api-permissions/CC", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOS.getId(), createApi(cid, "CRS", "GET", "/auth/api-permissions/CRS", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMLG.getId(), createApi(cid, "AV", "GET", "/auth/api-permissions/AV", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLOGIN.getId(), createApi(cid, "getCurrentUser", "GET", "/api/me", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLOGIN.getId(), createApi(cid, "listTerms", "GET", "/api/terms", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTRC.getId(), createApi(cid, "createTerm", "POST", "/api/terms", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTRE.getId(), createApi(cid, "updateTerm", "PATCH", "/api/terms/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTRD.getId(), createApi(cid, "deleteTerm", "DELETE", "/api/terms/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOE.getId(), createApi(cid, "createCourse", "POST", "/api/terms/*/courses", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOE.getId(), createApi(cid, "submitCourseReview", "POST", "/api/courses/*/submit-review", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOS.getId(), createApi(cid, "resetCourseToApplication", "POST", "/api/courses/*/reset-to-application", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOR.getId(), createApi(cid, "reviewCourse", "POST", "/api/courses/*/review", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "getCourse", "GET", "/api/courses/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOE.getId(), createApi(cid, "updateCourse", "PATCH", "/api/courses/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOD.getId(), createApi(cid, "deleteCourse", "DELETE", "/api/courses/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOE.getId(), createApi(cid, "updateCourseDescription", "PATCH", "/api/courses/*/description", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCOT.getId(), createApi(cid, "setCourseLeaders", "PUT", "/api/courses/*/leaders", "PROTECTED", false).getId());
        ApiOperationEntity copyCourse = createApi(cid, "copyCourse", "POST", "/api/courses/copy", "PROTECTED", false);
        mapUiApi(cid, cpmMCOC.getId(), copyCourse.getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "listStudentCourses", "GET", "/api/me/courses", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMCO.getId(), createApi(cid, "listAdminCourses", "GET", "/api/admin/courses", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "listClasses", "GET", "/api/courses/*/classes", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "createClasses", "POST", "/api/courses/*/classes", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "updateClass", "PATCH", "/api/classes/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "deleteClass", "DELETE", "/api/classes/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "setClassTeachers", "PUT", "/api/classes/*/teachers", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "listClassStudents", "GET", "/api/classes/*/students", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "addStudent", "POST", "/api/classes/*/students", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "searchStudentCandidates", "GET", "/api/classes/*/student-candidates", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "removeStudent", "DELETE", "/api/classes/*/students/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "importRoster", "POST", "/api/classes/*/roster/import", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "getCourseGroupRule", "GET", "/api/courses/*/group-rule", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "updateCourseGroupRule", "PATCH", "/api/courses/*/group-rule", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "getClassGroupRule", "GET", "/api/classes/*/group-rule", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "setClassGroupRule", "POST", "/api/classes/*/group-rule", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "deleteClassGroupRule", "DELETE", "/api/classes/*/group-rule", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "listCourseGroups", "GET", "/api/courses/*/groups", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "createGroupAsStudent", "POST", "/api/courses/*/groups", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "listClassGroups", "GET", "/api/classes/*/groups", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "createGroupAsTeacher", "POST", "/api/classes/*/groups", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "getGroup", "GET", "/api/groups/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "updateGroup", "PATCH", "/api/groups/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "dissolveGroup", "DELETE", "/api/groups/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "listGroupJoinRequests", "GET", "/api/groups/*/join-requests", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "createGroupJoinRequest", "POST", "/api/groups/*/join-requests", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "decideGroupJoinRequest", "PATCH", "/api/join-requests/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "cancelGroupJoinRequest", "DELETE", "/api/join-requests/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "removeGroupMemberAsLeader", "DELETE", "/api/groups/*/members/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "transferGroupLeader", "PUT", "/api/groups/*/leader", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "leaveGroup", "POST", "/api/groups/*/leave", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "listMilestones", "GET", "/api/courses/*/milestones", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "createMilestone", "POST", "/api/courses/*/milestones", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "updateMilestone", "PATCH", "/api/milestones/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "deleteMilestone", "DELETE", "/api/milestones/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "listSubmissions", "GET", "/api/classes/*/milestones/*/submissions", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "getGroupSubmission", "GET", "/api/groups/*/milestones/*/submission", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "submitMaterials", "POST", "/api/groups/*/milestones/*/submissions", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "getMyMilestoneSubmission", "GET", "/api/me/courses/*/milestones/*/submission", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "submitMyMaterials", "POST", "/api/me/courses/*/milestones/*/submissions", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "getSubmissionById", "GET", "/api/submissions/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "reviewSubmission", "POST", "/api/submissions/*/review", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "listOralSlots", "GET", "/api/classes/*/milestones/*/oral-slots", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "createOralSlot", "POST", "/api/classes/*/milestones/*/oral-slots", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "deleteOralSlot", "DELETE", "/api/oral-slots/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "bookOralSlot", "POST", "/api/oral-slots/*/bookings", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "cancelBooking", "DELETE", "/api/bookings/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "listOralStatus", "GET", "/api/classes/*/milestones/*/oral-status", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "createGroupOralRecord", "POST", "/api/milestones/*/groups/*/oral-records", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "createStudentOralRecord", "POST", "/api/milestones/*/students/*/oral-records", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "updateOralRecord", "PATCH", "/api/oral-records/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "summarizeOralMemo", "POST", "/api/oral-records/*/memo-summary", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "getClassGrades", "GET", "/api/classes/*/grades", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "exportClassGrades", "POST", "/api/classes/*/grades/export", "PROTECTED", false).getId());
        mapUiApi(cid, cpmSTUDY.getId(), createApi(cid, "getMyGrades", "GET", "/api/me/courses/*/grades", "PROTECTED", false).getId());
        mapUiApi(cid, cpmLEARN.getId(), createApi(cid, "downloadFile", "GET", "/api/files/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMLG.getId(), createApi(cid, "listAuditLogs", "GET", "/api/audit-logs", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTE.getId(), createApi(cid, "listTeachers", "GET", "/api/teachers", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTEC.getId(), createApi(cid, "createTeacher", "POST", "/api/teachers", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTEE.getId(), createApi(cid, "updateTeacher", "PATCH", "/api/teachers/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTED.getId(), createApi(cid, "deleteTeacher", "DELETE", "/api/teachers/*", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTRM.getId(), createApi(cid, "replaceCurrentTerm", "PUT", "/api/current-term", "PROTECTED", false).getId());
        mapUiApi(cid, cpmMTRM.getId(), createApi(cid, "clearCurrentTerm", "DELETE", "/api/current-term", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), createApi(cid, "listTeacherCourses", "GET", "/api/teacher/courses", "PROTECTED", false).getId());
        mapUiApi(cid, cpmTEACH.getId(), copyCourse.getId());

        for (UiResourceEntity ui : List.of(
                rbacLogin,
                rbacMenuUser, rbacBtnUserEdit, rbacBtnUserRole,
                rbacMenuDept, rbacBtnDeptEdit,
                rbacMenuHier, rbacBtnRoleManage, rbacBtnEdgeAdd, rbacBtnEdgeDel, rbacBtnGrantSave,
                rbacMenuCon, rbacBtnConEdit, rbacBtnConDel,
                rbacMenuSys, rbacBtnSysEdit,
                rbacMenuRes, rbacBtnResEdit, rbacBtnManifestSync,
                rbacMenuAudit, rbacMenuSim, rbacMenuLog)) {
            grantRoleUiWithHmac(rbacSys.getId(), superAdmin.getId(), ui.getId(), now);
        }
        for (UiResourceEntity ui : List.of(
                rbacLogin,
                rbacMenuUser, rbacMenuDept,
                rbacMenuHier, rbacMenuCon,
                rbacMenuSys, rbacMenuRes,
                rbacMenuAudit, rbacMenuSim, rbacMenuLog)) {
            grantRoleUiWithHmac(rbacSys.getId(), collegeDean.getId(), ui.getId(), now);
        }
        for (UiResourceEntity ui : List.of(cpmLOGIN, cpmTEACH, cpmLEARN, cpmMCO, cpmMLG)) {
            grantRoleUiWithHmac(cid, teacherBase.getId(), ui.getId(), now);
        }
        for (UiResourceEntity ui : List.of(cpmMCOE, cpmMCOC, cpmMTE, cpmMTEC, cpmMTEL, cpmMTR, cpmMTRC)) {
            grantRoleUiWithHmac(cid, courseLeader.getId(), ui.getId(), now);
        }
        for (UiResourceEntity ui : List.of(cpmMCOR)) {
            grantRoleUiWithHmac(cid, courseAuditor.getId(), ui.getId(), now);
        }
        for (UiResourceEntity ui : List.of(cpmLOGIN, cpmMCO, cpmMCOE, cpmTEACH, cpmLEARN)) {
            grantRoleUiWithHmac(cid, courseSubmitter.getId(), ui.getId(), now);
        }
        for (UiResourceEntity ui : List.of(cpmLOGIN, cpmSTUDY, cpmLEARN)) {
            grantRoleUiWithHmac(cid, studentRole.getId(), ui.getId(), now);
        }
        for (UiResourceEntity ui : List.of(cpmLOGIN, cpmMCO, cpmMCOR, cpmMCOE, cpmMCOC, cpmMCOD, cpmMCOT, cpmMCOS, cpmMTR, cpmMTRC, cpmMTRE, cpmMTRD, cpmMTRM, cpmMTE, cpmMTEC, cpmMTEE, cpmMTED, cpmMTEL, cpmMLG, cpmTEACH, cpmLEARN)) {
            grantRoleUiWithHmac(cid, courseAdmin.getId(), ui.getId(), now);
        }

        ConstraintRuleEntity dsd = new ConstraintRuleEntity();
        dsd.setSystemId(cpmSys.getId());
        dsd.setCode("CPM_DSD_SUBMIT_AUDIT");
        dsd.setName("课程申报与立项终审动态职责分离");
        dsd.setDescription("同一用户可静态兼任申报制单与课程审核，但同一登录会话不得同时激活二者");
        dsd.setDimension("USER_ROLE");
        dsd.setKind("MUTUAL_EXCLUSION");
        dsd.setScope("DSD");
        dsd.setMaxCount(1);
        dsd.setStatus("ENABLED");
        dsd = constraintRepo.save(dsd);
        constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(dsd.getId(), courseAuditor.getId(), "MEMBER"));
        constraintRoleMemberRepo.save(new ConstraintRoleMemberEntity(dsd.getId(), courseSubmitter.getId(), "MEMBER"));

        UserEntity uAdmin = createUser("sso-super-admin", "admin", adminPassword, "系统超级管理员", "A0001", "13800138000", rootDept.getId(), false, now);
        UserEntity uDean = createUser("sso-mock-teacher", "T1001", teacherPassword, "张院长", "T1001", "13912345678", rootDept.getId(), false, now);
        UserEntity uDual = createUser("sso-dual-teacher", "T1002", dualPassword, "李双岗老师", "T1002", "13788889999", infoDept.getId(), false, now);
        UserEntity uStudent = createUser("sso-mock-student", "20260001", studentPassword, "王同学", "20260001", "13666667777", seDept.getId(), false, now);

        assignUserRoleWithHmac(uAdmin.getId(), superAdmin.getId(), null, now);
        assignUserRoleWithHmac(uAdmin.getId(), courseAdmin.getId(), null, now);
        assignUserRoleWithHmac(uDean.getId(), collegeDean.getId(), uAdmin.getId(), now);
        assignUserRoleWithHmac(uDual.getId(), courseAuditor.getId(), uAdmin.getId(), now);
        assignUserRoleWithHmac(uDual.getId(), courseSubmitter.getId(), uAdmin.getId(), now);
        assignUserRoleWithHmac(uStudent.getId(), studentRole.getId(), uAdmin.getId(), now);
    }

    /**
     * 创建并保存业务系统记录，同时为其初始化全部 6 类默认开启的 RBAC2 约束开关。
     *
     * <p>职责：保证每个接入系统的六类约束开关表记录完整齐备。
     *
     * @param code 系统唯一编码
     * @param name 系统中文名称
     * @return 已持久化的业务系统实体
     */
    private SystemEntity createSystem(String code, String name) {
        SystemEntity s = new SystemEntity();
        s.setCode(code);
        s.setName(name);
        s.setStatus("ENABLED");
        s.setSystemGrantVersion(1L);
        s = systemRepo.save(s);
        switchRepo.insertOwner(s.getId(), s.getId());
        for (String cat : SIX_SWITCH_CATEGORIES) {
            SystemConstraintSwitchEntity sw = new SystemConstraintSwitchEntity();
            sw.setId(new SystemConstraintSwitchEntity.IdKey(s.getId(), cat));
            sw.setEnabled(true);
            switchRepo.save(sw);
        }
        return s;
    }

    /**
     * 创建并保存一条组织部门种子记录。
     *
     * <p>职责：封装部门实体构造与持久化。
     *
     * @param parentId 父部门 ID（根部门为 {@code null}）
     * @param code     部门编码
     * @param name     部门中文名称
     * @param status   启用状态
     * @param tempPath 初始物化路径
     * @return 已持久化的部门实体
     */
    private DepartmentEntity createDept(Long parentId, String code, String name, String status, String tempPath) {
        DepartmentEntity d = new DepartmentEntity();
        d.setParentId(parentId);
        d.setCode(code);
        d.setName(name);
        d.setStatus(status);
        d.setPath(tempPath);
        return departmentRepo.save(d);
    }

    /**
     * 创建并保存一条全局角色种子记录。
     *
     * <p>职责：初始化角色基础属性与初始 {@code closure_version = 1}。
     *
     * @param code    角色编码
     * @param name    角色中文名称
     * @param desc    角色职责描述
     * @param status  角色启用状态
     * @param builtin 是否为内置不可删角色
     * @return 已持久化的角色实体
     */
    private RoleEntity createRole(String code, String name, String desc, String status, boolean builtin) {
        RoleEntity r = new RoleEntity();
        r.setCode(code);
        r.setName(name);
        r.setDescription(desc);
        r.setStatus(status);
        r.setBuiltin(builtin);
        r.setClosureVersion(1L);
        return roleRepo.save(r);
    }

    /**
     * 保存一条上级角色到下级角色的有向继承边种子记录。
     *
     * <p>职责：初始化菱形继承图有向边。
     *
     * @param seniorId 上级角色 ID
     * @param juniorId 下级角色 ID
     */
    private void addEdge(long seniorId, long juniorId) {
        hierarchyRepo.save(new RoleHierarchyEntity(seniorId, juniorId));
    }

    /**
     * 登记指定部门允许指派的准入角色关系种子。
     *
     * <p>职责：写入 {@code sys_department_allowed_role} 基线准入清单。
     *
     * @param deptId 部门主键 ID
     * @param roleId 允许指派的角色主键 ID
     */
    private void allowDeptRole(long deptId, long roleId) {
        DepartmentAllowedRoleEntity e = new DepartmentAllowedRoleEntity();
        e.setDepartmentId(deptId);
        e.setRoleId(roleId);
        departmentAllowedRoleRepo.save(e);
    }

    /**
     * 创建并保存业务系统内的一个 UI 资源节点（目录、菜单或按钮）。
     *
     * <p>职责：初始化系统的层级权限树节点。
     *
     * @param sysId    所属系统 ID
     * @param parentId 父节点 ID（顶层 {@code LOGIN} 根为 {@code null}）
     * @param type     节点类型（{@code DIRECTORY} / {@code MENU} / {@code BUTTON}）
     * @param code     权限短码
     * @param labelZh  中文界面标签
     * @param path     前端路由路径（按钮与目录可为 {@code null}）
     * @param core     是否为核心受保护自举资源
     * @return 已持久化的 UI 资源实体
     */
    private UiResourceEntity createUi(
            long sysId, Long parentId, String type, String code, String labelZh, String path, boolean core) {
        UiResourceEntity u = new UiResourceEntity();
        u.setSystemId(sysId);
        u.setParentId(parentId);
        u.setType(type);
        u.setCode(code);
        u.setFrontendName(code);
        u.setLabelZh(labelZh);
        u.setFrontendPath(path);
        u.setDescriptionZh(labelZh);
        u.setStatus("ENABLED");
        u.setProtectedCore(core);
        return uiResourceRepo.save(u);
    }

    /**
     * 创建并保存一条受控后端 API 操作登记种子记录。
     *
     * <p>职责：写入 {@code sys_api_operation} 默认拒绝路由白名单与访问策略。
     *
     * @param sysId        所属系统 ID
     * @param opId         操作唯一标识（{@code operationId}）
     * @param method       HTTP 动词
     * @param pathTemplate Ant 路径模板
     * @param policy       访问策略（{@code PROTECTED} / {@code AUTHENTICATED} / {@code PUBLIC}）
     * @param core         是否为核心受保护接口
     * @return 已持久化的 API 操作实体
     */
    private ApiOperationEntity createApi(
            long sysId, String opId, String method, String pathTemplate, String policy, boolean core) {
        ApiOperationEntity a = new ApiOperationEntity();
        a.setSystemId(sysId);
        a.setOperationId(opId);
        a.setMethod(method);
        a.setPathTemplate(pathTemplate);
        a.setAccessPolicy(policy);
        a.setEnabled(true);
        a.setProtectedCore(core);
        return apiOperationRepo.save(a);
    }

    /**
     * 保存一条 UI 资源与后端 API 操作的多对多映射种子关系。
     *
     * <p>职责：建立“只给角色授 UI、自动推导受保护 API 权限”的映射桥梁。
     *
     * @param sysId 所属系统 ID
     * @param uiId  UI 资源主键 ID
     * @param apiId API 操作主键 ID
     */
    private void mapUiApi(long sysId, long uiId, long apiId) {
        uiApiMappingRepo.save(new UiApiMappingEntity(sysId, uiId, apiId));
    }

    /**
     * 签名并保存一条角色直接 UI 资源授权关系种子。
     *
     * <p>职责：委托 {@link HmacIntegrityPersistenceSupport} 生成带关系级 HMAC-SHA256 签名的授权记录并落库。
     *
     * @param sysId     系统 ID
     * @param roleId    角色 ID
     * @param uiId      UI 资源 ID
     * @param grantedAt 授权时间戳
     */
    private void grantRoleUiWithHmac(long sysId, long roleId, long uiId, Instant grantedAt) {
        roleUiRepo.save(hmacSupport.buildSignedRoleUiGrant(sysId, roleId, uiId, grantedAt));
    }

    /**
     * 创建一名经过 BCrypt 口令哈希、AES-256-GCM 敏感字段加密（含盲索引）与行级 HMAC-SHA256 签名的基线用户。
     *
     * <p>职责：确保种子用户完全通过运行期所有密码学与完整性验签防线。
     *
     * @param subject       不可变主体标识
     * @param username      登录用户名
     * @param rawPassword   初始明文密码
     * @param name          真实姓名
     * @param no            学工号
     * @param phone         手机号码
     * @param deptId        归属部门 ID
     * @param mustChangePwd 首次登录是否强制改密
     * @param createdAt     创建时间戳
     * @return 已加密签名并落库的用户实体
     */
    private UserEntity createUser(
            String subject,
            String username,
            String rawPassword,
            String name,
            String no,
            String phone,
            long deptId,
            boolean mustChangePwd,
            Instant createdAt) {
        UserEntity u = new UserEntity();
        u.setSubject(subject);
        u.setUsername(username);
        u.setPasswordHash(passwordCryptoPort.hashNewPassword(rawPassword));
        EncryptedField encName = fieldEncryptionPort.encryptUserPii(subject, "name", name);
        u.setNameCiphertext(encName.ciphertextBase64());
        u.setNameNonce(encName.nonceBase64());
        u.setNameLookupHmac(encName.blindIndexHmac());
        EncryptedField encNo = fieldEncryptionPort.encryptUserPii(subject, "no", no);
        if (encNo != null) {
            u.setNoCiphertext(encNo.ciphertextBase64());
            u.setNoNonce(encNo.nonceBase64());
            u.setNoLookupHmac(encNo.blindIndexHmac());
        }
        EncryptedField encPhone = fieldEncryptionPort.encryptUserPii(subject, "phone", phone);
        if (encPhone != null) {
            u.setPhoneCiphertext(encPhone.ciphertextBase64());
            u.setPhoneNonce(encPhone.nonceBase64());
            u.setPhoneLookupHmac(encPhone.blindIndexHmac());
        }
        u.setPiiKeyVersion(fieldEncryptionPort.currentKeyVersion());
        u.setDepartmentId(deptId);
        u.setStatus("ACTIVE");
        u.setTokenVersion(0L);
        u.setUserRoleVersion(0L);
        u.setMustChangePassword(mustChangePwd);
        u.setFailedLoginCount(0);
        u.setCreatedAt(createdAt);
        hmacSupport.resignUserRow(u);
        return userRepo.save(u);
    }

    /**
     * 签名并保存一条用户直接角色指派关系种子。
     *
     * <p>职责：委托 {@link HmacIntegrityPersistenceSupport} 生成带关系级 HMAC-SHA256 签名的用户角色记录并落库。
     *
     * @param userId     用户 ID
     * @param roleId     角色 ID
     * @param assignedBy 指派人用户 ID
     * @param assignedAt 指派时间戳
     */
    private void assignUserRoleWithHmac(long userId, long roleId, Long assignedBy, Instant assignedAt) {
        userRoleRepo.save(hmacSupport.buildSignedUserRole(userId, roleId, assignedBy, assignedAt));
    }
}
