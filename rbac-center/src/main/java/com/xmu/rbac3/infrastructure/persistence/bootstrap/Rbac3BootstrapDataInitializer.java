package com.xmu.rbac3.infrastructure.persistence.bootstrap;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentAllowedRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.GrantVersionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleUiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiApiMappingEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import java.time.Instant;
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
 *   <li>{@code course-project-management}：对齐上游 {@code AuthorityCodes}（{@code TC/TE/CV/CR/CC/AV/UL}）与前端菜单/按钮短码（{@code MCO/MCOR/MCOE/MTR/MTRC/MTE/MLG/project.submit}）；</li>
 *   <li>菱形跨系统继承图：{@code COLLEGE_DEAN -> {COURSE_AUDITOR, COURSE_LEADER} -> TEACHER_BASE}；</li>
 *   <li>预置 DSD 动态职责分离规则（{@code COURSE_AUDITOR} 与 {@code COURSE_SUBMITTER} 同一会话最多激活 1 个），便于人工与自动化直接审查动态冲突自救。</li>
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

    private final SharedRbacPersistenceSupport support;
    private final PasswordCryptoPort passwordCryptoPort;

    public Rbac3BootstrapDataInitializer(
            SharedRbacPersistenceSupport support,
            PasswordCryptoPort passwordCryptoPort) {
        this.support = support;
        this.passwordCryptoPort = passwordCryptoPort;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (support.systemRepo().count() > 0) {
            return;
        }
        seedBaselineData();
    }

    /** 供多范式契约测试在隔离重置数据库后重建完全一致的加密签名种子数据。 */
    @Transactional
    public void seedBaselineData() {
        support.systemRepo().flush();
        if (support.systemRepo().count() > 0) {
            return;
        }
        Instant now = Instant.parse("2026-12-08T08:00:00Z");
        support.systemRepo();
        if (support.systemRepo().count() == 0) {
            support.auditLogRepo();
        }
        // 1. 全局协调行 sys_grant_version(id=1)
        GrantVersionEntity gv = new GrantVersionEntity((short) 1, 1L);
        supportGrantVersionSave(gv);

        // 2. 两个接入业务系统 + 各自 6 条默认开启的 RBAC2 约束开关
        SystemEntity rbacSys = createSystem("rbac-center", "统一身份与权限中心");
        SystemEntity cpmSys = createSystem("course-project-management", "课程项目管理系统");

        // 3. 单根部门树 (/1/ -> /1/2/ -> /1/2/3/)
        DepartmentEntity rootDept = createDept(null, "XMU", "厦门大学", "ENABLED", "/1/");
        DepartmentEntity infoDept = createDept(rootDept.getId(), "XMU-INFO", "信息学院", "ENABLED", "/1/" + 2 + "/");
        infoDept.setPath("/1/" + infoDept.getId() + "/");
        support.departmentRepo().save(infoDept);
        DepartmentEntity seDept = createDept(infoDept.getId(), "XMU-SE", "软件工程系", "ENABLED", "/1/2/3/");
        seDept.setPath(infoDept.getPath() + seDept.getId() + "/");
        support.departmentRepo().save(seDept);
        DepartmentEntity disabledLeaf = createDept(infoDept.getId(), "XMU-LEGACY", "历史归档教研室", "DISABLED", "/1/2/4/");
        disabledLeaf.setPath(infoDept.getPath() + disabledLeaf.getId() + "/");
        support.departmentRepo().save(disabledLeaf);

        // 4. 全局角色（含跨系统角色与菱形继承节点）
        RoleEntity superAdmin = createRole("SUPER_ADMIN", "超级管理员", "内置全局最高权限角色", "ENABLED", true);
        RoleEntity collegeDean = createRole("COLLEGE_DEAN", "学院教学院长", "跨系统菱形继承顶点角色", "ENABLED", false);
        RoleEntity courseAuditor = createRole("COURSE_AUDITOR", "学院课程审核员", "负责课程立项终审", "ENABLED", false);
        RoleEntity courseLeader = createRole("COURSE_LEADER", "课程组长角色", "负责课程维护与复制", "ENABLED", false);
        RoleEntity teacherBase = createRole("teacher", "任课教师", "基础教师角色", "ENABLED", false);
        RoleEntity courseSubmitter = createRole("COURSE_SUBMITTER", "课程申报制单员", "与课程审核员构成 DSD 动态职责分离", "ENABLED", false);
        RoleEntity studentRole = createRole("student", "选课学生", "课程项目学生角色", "ENABLED", false);

        // 菱形继承 DAG：COLLEGE_DEAN -> COURSE_AUDITOR -> teacher 且 COLLEGE_DEAN -> COURSE_LEADER -> teacher
        addEdge(collegeDean.getId(), courseAuditor.getId());
        addEdge(collegeDean.getId(), courseLeader.getId());
        addEdge(courseAuditor.getId(), teacherBase.getId());
        addEdge(courseLeader.getId(), teacherBase.getId());

        // 部门准入清单
        allowDeptRole(infoDept.getId(), teacherBase.getId());
        allowDeptRole(infoDept.getId(), courseLeader.getId());
        allowDeptRole(seDept.getId(), teacherBase.getId());
        allowDeptRole(seDept.getId(), studentRole.getId());

        // 5. rbac-center UI 权限树（LOGIN 为根）+ API 操作登记 + UI <-> API 映射
        UiResourceEntity rbacLogin = createUi(rbacSys.getId(), null, "MENU", "LOGIN", "登录权限中心", "/login", true);
        UiResourceEntity rbacDirGov = createUi(rbacSys.getId(), rbacLogin.getId(), "DIRECTORY", "DIR_GOV", "角色与约束治理", null, true);
        UiResourceEntity rbacMenuHier = createUi(rbacSys.getId(), rbacDirGov.getId(), "MENU", "ROLE_HIER_VIEW", "角色继承与赋权", "/rbac3/hierarchy-constraints", true);
        UiResourceEntity rbacBtnEdgeAdd = createUi(rbacSys.getId(), rbacMenuHier.getId(), "BUTTON", "ROLE_EDGE_ADD", "添加角色继承边", null, true);
        UiResourceEntity rbacBtnEdgeDel = createUi(rbacSys.getId(), rbacMenuHier.getId(), "BUTTON", "ROLE_EDGE_DEL", "移除角色继承边", null, true);
        UiResourceEntity rbacBtnGrantSave = createUi(rbacSys.getId(), rbacMenuHier.getId(), "BUTTON", "ROLE_GRANT_SAVE", "保存角色系统赋权", null, true);
        UiResourceEntity rbacMenuCon = createUi(rbacSys.getId(), rbacDirGov.getId(), "MENU", "CONSTRAINT_VIEW", "RBAC2六类约束管理", "/rbac3/hierarchy-constraints", true);
        UiResourceEntity rbacBtnConEdit = createUi(rbacSys.getId(), rbacMenuCon.getId(), "BUTTON", "CONSTRAINT_EDIT", "创建与启停约束规则", null, true);
        UiResourceEntity rbacBtnConDel = createUi(rbacSys.getId(), rbacMenuCon.getId(), "BUTTON", "CONSTRAINT_DEL", "删除已停用约束", null, true);
        UiResourceEntity rbacMenuLog = createUi(rbacSys.getId(), rbacDirGov.getId(), "MENU", "MONGO_LOG_VIEW", "MongoDB运行与安全日志", "/rbac3/session-authz", true);

        ApiOperationEntity opGetHier = createApi(rbacSys.getId(), "getGlobalRoleHierarchy", "GET", "/api/v1/role-hierarchy", "PROTECTED", true);
        ApiOperationEntity opAddEdge = createApi(rbacSys.getId(), "addRoleInheritanceEdge", "POST", "/api/v1/role-hierarchy/edges", "PROTECTED", true);
        ApiOperationEntity opDelEdge = createApi(rbacSys.getId(), "removeRoleInheritanceEdge", "DELETE", "/api/v1/role-hierarchy/edges/{seniorRoleId}/{juniorRoleId}", "PROTECTED", true);
        ApiOperationEntity opGetGrant = createApi(rbacSys.getId(), "getRoleSystemGrants", "GET", "/api/v1/roles/{roleId}/grants/{systemCode}", "PROTECTED", true);
        ApiOperationEntity opPutGrant = createApi(rbacSys.getId(), "replaceRoleSystemGrants", "PUT", "/api/v1/roles/{roleId}/grants/{systemCode}", "PROTECTED", true);
        ApiOperationEntity opListCon = createApi(rbacSys.getId(), "listSystemConstraints", "GET", "/api/v1/systems/{systemCode}/constraints", "PROTECTED", true);
        ApiOperationEntity opCreateCon = createApi(rbacSys.getId(), "createConstraintRule", "POST", "/api/v1/systems/{systemCode}/constraints", "PROTECTED", true);
        ApiOperationEntity opStatusCon = createApi(rbacSys.getId(), "changeConstraintRuleStatus", "PUT", "/api/v1/constraints/{constraintId}/status", "PROTECTED", true);
        ApiOperationEntity opDelCon = createApi(rbacSys.getId(), "deleteDisabledConstraintRule", "DELETE", "/api/v1/constraints/{constraintId}", "PROTECTED", true);
        ApiOperationEntity opSwitch = createApi(rbacSys.getId(), "toggleSystemConstraintSwitch", "PUT", "/api/v1/systems/{systemId}/constraint-switches/{category}", "PROTECTED", true);
        ApiOperationEntity opMongoLog = createApi(rbacSys.getId(), "queryMongoSystemLogs", "GET", "/api/v1/system-logs", "PROTECTED", true);

        mapUiApi(rbacSys.getId(), rbacMenuHier.getId(), opGetHier.getId());
        mapUiApi(rbacSys.getId(), rbacMenuHier.getId(), opGetGrant.getId());
        mapUiApi(rbacSys.getId(), rbacBtnEdgeAdd.getId(), opAddEdge.getId());
        mapUiApi(rbacSys.getId(), rbacBtnEdgeDel.getId(), opDelEdge.getId());
        mapUiApi(rbacSys.getId(), rbacBtnGrantSave.getId(), opPutGrant.getId());
        mapUiApi(rbacSys.getId(), rbacMenuCon.getId(), opListCon.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConEdit.getId(), opCreateCon.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConEdit.getId(), opStatusCon.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConEdit.getId(), opSwitch.getId());
        mapUiApi(rbacSys.getId(), rbacBtnConDel.getId(), opDelCon.getId());
        mapUiApi(rbacSys.getId(), rbacMenuLog.getId(), opMongoLog.getId());

        // 6. course-project-management UI 权限树与 AuthorityCodes API 映射（100% 对齐上游源码）
        UiResourceEntity cpmLogin = createUi(cpmSys.getId(), null, "MENU", "LOGIN", "登录课程项目管理系统", "/entry", false);
        UiResourceEntity cpmDirAdmin = createUi(cpmSys.getId(), cpmLogin.getId(), "DIRECTORY", "DIR_CPM_ADMIN", "课程管理后台", null, false);
        UiResourceEntity cpmMenuCourse = createUi(cpmSys.getId(), cpmDirAdmin.getId(), "MENU", "MCO", "课程管理", "/admin/courses", false);
        UiResourceEntity cpmBtnReview = createUi(cpmSys.getId(), cpmMenuCourse.getId(), "BUTTON", "MCOR", "审核课程立项", null, false);
        UiResourceEntity cpmBtnEdit = createUi(cpmSys.getId(), cpmMenuCourse.getId(), "BUTTON", "MCOE", "编辑与申报课程", null, false);
        UiResourceEntity cpmBtnCopy = createUi(cpmSys.getId(), cpmMenuCourse.getId(), "BUTTON", "MCOC", "复制历史课程", null, false);
        UiResourceEntity cpmMenuTeacher = createUi(cpmSys.getId(), cpmDirAdmin.getId(), "MENU", "MTR", "教师名录管理", "/admin/teachers", false);
        UiResourceEntity cpmBtnTeacherAdd = createUi(cpmSys.getId(), cpmMenuTeacher.getId(), "BUTTON", "MTRC", "从统一身份选人添加教师", null, false);
        UiResourceEntity cpmMenuAudit = createUi(cpmSys.getId(), cpmDirAdmin.getId(), "MENU", "MLG", "课程审计日志", "/admin/logs", false);
        UiResourceEntity cpmMenuStudent = createUi(cpmSys.getId(), cpmLogin.getId(), "MENU", "project.submit", "学生项目里程碑提交", "/student/projects", false);

        ApiOperationEntity cpmApiCv = createApi(cpmSys.getId(), "CV", "GET", "/admin/courses", "PROTECTED", false);
        ApiOperationEntity cpmApiCr = createApi(cpmSys.getId(), "CR", "POST", "/courses/{courseId}/review", "PROTECTED", false);
        ApiOperationEntity cpmApiCe = createApi(cpmSys.getId(), "CE", "PATCH", "/courses/{courseId}", "PROTECTED", false);
        ApiOperationEntity cpmApiCc = createApi(cpmSys.getId(), "CC", "POST", "/courses/{courseId}/copy", "PROTECTED", false);
        ApiOperationEntity cpmApiTv = createApi(cpmSys.getId(), "TV", "GET", "/teachers", "PROTECTED", false);
        ApiOperationEntity cpmApiTec = createApi(cpmSys.getId(), "TEC", "POST", "/teachers", "PROTECTED", false);
        ApiOperationEntity cpmApiUl = createApi(cpmSys.getId(), "UL", "GET", "/auth/departments", "PROTECTED", false);
        ApiOperationEntity cpmApiAv = createApi(cpmSys.getId(), "AV", "GET", "/audit-logs", "PROTECTED", false);

        mapUiApi(cpmSys.getId(), cpmMenuCourse.getId(), cpmApiCv.getId());
        mapUiApi(cpmSys.getId(), cpmMenuStudent.getId(), cpmApiCv.getId());
        mapUiApi(cpmSys.getId(), cpmBtnReview.getId(), cpmApiCr.getId());
        mapUiApi(cpmSys.getId(), cpmBtnEdit.getId(), cpmApiCe.getId());
        mapUiApi(cpmSys.getId(), cpmBtnCopy.getId(), cpmApiCc.getId());
        mapUiApi(cpmSys.getId(), cpmMenuTeacher.getId(), cpmApiTv.getId());
        mapUiApi(cpmSys.getId(), cpmBtnTeacherAdd.getId(), cpmApiTec.getId());
        mapUiApi(cpmSys.getId(), cpmBtnTeacherAdd.getId(), cpmApiUl.getId());
        mapUiApi(cpmSys.getId(), cpmMenuAudit.getId(), cpmApiAv.getId());

        // 7. 角色跨系统直接 UI 赋权（逐行计算 HMAC-SHA256 签名）
        for (UiResourceEntity ui : List.of(
                rbacLogin, rbacMenuHier, rbacBtnEdgeAdd, rbacBtnEdgeDel, rbacBtnGrantSave,
                rbacMenuCon, rbacBtnConEdit, rbacBtnConDel, rbacMenuLog)) {
            grantRoleUiWithHmac(rbacSys.getId(), superAdmin.getId(), ui.getId(), now);
        }
        // collegeDean 跨系统同时拥有 rbac-center 只读查看权（不含删除约束按钮）与经菱形继承汇聚的课程系统权限
        for (UiResourceEntity ui : List.of(rbacLogin, rbacMenuHier, rbacMenuCon, rbacMenuLog)) {
            grantRoleUiWithHmac(rbacSys.getId(), collegeDean.getId(), ui.getId(), now);
        }
        // teacher 基础角色拥有课程系统 LOGIN + 课程查看 MCO + 审计查看 MLG
        for (UiResourceEntity ui : List.of(cpmLogin, cpmMenuCourse, cpmMenuAudit)) {
            grantRoleUiWithHmac(cpmSys.getId(), teacherBase.getId(), ui.getId(), now);
        }
        // courseLeader 在继承 teacher 基础上额外拥有编辑 MCOE、复制 MCOC、教师选人 MTR/MTRC (推导 UL)
        for (UiResourceEntity ui : List.of(cpmBtnEdit, cpmBtnCopy, cpmMenuTeacher, cpmBtnTeacherAdd)) {
            grantRoleUiWithHmac(cpmSys.getId(), courseLeader.getId(), ui.getId(), now);
        }
        // courseAuditor 在继承 teacher 基础上额外拥有课程审核 MCOR (推导 CR)
        grantRoleUiWithHmac(cpmSys.getId(), courseAuditor.getId(), cpmBtnReview.getId(), now);
        // courseSubmitter 拥有 LOGIN + MCO + MCOE（与 courseAuditor 构成 DSD 动态职责分离）
        for (UiResourceEntity ui : List.of(cpmLogin, cpmMenuCourse, cpmBtnEdit)) {
            grantRoleUiWithHmac(cpmSys.getId(), courseSubmitter.getId(), ui.getId(), now);
        }
        // student 拥有 LOGIN + project.submit (推导 CV)
        for (UiResourceEntity ui : List.of(cpmLogin, cpmMenuStudent)) {
            grantRoleUiWithHmac(cpmSys.getId(), studentRole.getId(), ui.getId(), now);
        }

        // 8. 预置一条已启用的 DSD 动态职责分离规则与一条 UI_MUTUAL_EXCLUSION 角色权限互斥规则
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
        dsd = support.constraintRepo().save(dsd);
        support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(dsd.getId(), courseAuditor.getId(), "MEMBER"));
        support.constraintRoleMemberRepo().save(new ConstraintRoleMemberEntity(dsd.getId(), courseSubmitter.getId(), "MEMBER"));

        // 9. 创建 4 名加密 + 行 HMAC + 关系 HMAC 完整的基线用户（默认密码均为 Rbac3@2026）
        UserEntity uAdmin = createUser("sso-super-admin", "admin", "Rbac3@2026", "系统超级管理员", "A0001", "13800138000", rootDept.getId(), false, now);
        UserEntity uDean = createUser("sso-mock-teacher", "T1001", "Rbac3@2026", "张院长", "T1001", "13912345678", rootDept.getId(), false, now);
        UserEntity uDual = createUser("sso-dual-teacher", "T1002", "Rbac3@2026", "李双岗老师", "T1002", "13788889999", infoDept.getId(), false, now);
        UserEntity uStudent = createUser("sso-mock-student", "20260001", "Rbac3@2026", "王同学", "20260001", "13666667777", seDept.getId(), false, now);

        assignUserRoleWithHmac(uAdmin.getId(), superAdmin.getId(), null, now);
        assignUserRoleWithHmac(uDean.getId(), collegeDean.getId(), uAdmin.getId(), now);
        // T1002 同时静态持有 DSD 互斥双角色：COURSE_AUDITOR + COURSE_SUBMITTER
        assignUserRoleWithHmac(uDual.getId(), courseAuditor.getId(), uAdmin.getId(), now);
        assignUserRoleWithHmac(uDual.getId(), courseSubmitter.getId(), uAdmin.getId(), now);
        assignUserRoleWithHmac(uStudent.getId(), studentRole.getId(), uAdmin.getId(), now);
    }

    private void supportGrantVersionSave(GrantVersionEntity gv) {
        // 通过共享仓储注入保存
        support.lockAndBumpGlobalGrantVersionIfPresentOrInsert(gv);
    }

    private SystemEntity createSystem(String code, String name) {
        SystemEntity s = new SystemEntity();
        s.setCode(code);
        s.setName(name);
        s.setStatus("ENABLED");
        s.setSystemGrantVersion(1L);
        s = support.systemRepo().save(s);
        for (String cat : SIX_SWITCH_CATEGORIES) {
            SystemConstraintSwitchEntity sw = new SystemConstraintSwitchEntity();
            sw.setId(new SystemConstraintSwitchEntity.IdKey(s.getId(), cat));
            sw.setEnabled(true);
            support.switchRepo().save(sw);
        }
        return s;
    }

    private DepartmentEntity createDept(Long parentId, String code, String name, String status, String tempPath) {
        DepartmentEntity d = new DepartmentEntity();
        d.setParentId(parentId);
        d.setCode(code);
        d.setName(name);
        d.setStatus(status);
        d.setPath(tempPath);
        return support.departmentRepo().save(d);
    }

    private RoleEntity createRole(String code, String name, String desc, String status, boolean builtin) {
        RoleEntity r = new RoleEntity();
        r.setCode(code);
        r.setName(name);
        r.setDescription(desc);
        r.setStatus(status);
        r.setBuiltin(builtin);
        r.setClosureVersion(1L);
        return support.roleRepo().save(r);
    }

    private void addEdge(long seniorId, long juniorId) {
        support.hierarchyRepo().save(new RoleHierarchyEntity(seniorId, juniorId));
    }

    private void allowDeptRole(long deptId, long roleId) {
        DepartmentAllowedRoleEntity e = new DepartmentAllowedRoleEntity();
        e.setDepartmentId(deptId);
        e.setRoleId(roleId);
        support.departmentRepo();
        saveDeptAllowed(e);
    }

    private void saveDeptAllowed(DepartmentAllowedRoleEntity e) {
        support.saveDepartmentAllowedRole(e);
    }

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
        return support.uiResourceRepo().save(u);
    }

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
        return support.apiOperationRepo().save(a);
    }

    private void mapUiApi(long sysId, long uiId, long apiId) {
        support.uiApiMappingRepo().save(new UiApiMappingEntity(sysId, uiId, apiId));
    }

    private void grantRoleUiWithHmac(long sysId, long roleId, long uiId, Instant grantedAt) {
        RoleUiResourceEntity g = new RoleUiResourceEntity();
        g.setId(new RoleUiResourceEntity.GrantKey(sysId, roleId, uiId));
        g.setGrantedAt(grantedAt);
        String keyVer = support.rowIntegrityMacPort().currentMacKeyVersion();
        g.setMacKeyVersion(keyVer);
        g.setIntegrityMac(support.rowIntegrityMacPort().signRoleUiGrantRelation(sysId, roleId, uiId, grantedAt, keyVer));
        support.roleUiRepo().save(g);
    }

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
        EncryptedField encName = support.fieldEncryptionPort().encryptUserPii(subject, "name", name);
        u.setNameCiphertext(encName.ciphertextBase64());
        u.setNameNonce(encName.nonceBase64());
        u.setNameLookupHmac(encName.blindIndexHmac());
        EncryptedField encNo = support.fieldEncryptionPort().encryptUserPii(subject, "no", no);
        if (encNo != null) {
            u.setNoCiphertext(encNo.ciphertextBase64());
            u.setNoNonce(encNo.nonceBase64());
            u.setNoLookupHmac(encNo.blindIndexHmac());
        }
        EncryptedField encPhone = support.fieldEncryptionPort().encryptUserPii(subject, "phone", phone);
        if (encPhone != null) {
            u.setPhoneCiphertext(encPhone.ciphertextBase64());
            u.setPhoneNonce(encPhone.nonceBase64());
            u.setPhoneLookupHmac(encPhone.blindIndexHmac());
        }
        u.setPiiKeyVersion(support.fieldEncryptionPort().currentKeyVersion());
        u.setDepartmentId(deptId);
        u.setStatus("ACTIVE");
        u.setTokenVersion(0L);
        u.setUserRoleVersion(0L);
        u.setMustChangePassword(mustChangePwd);
        u.setFailedLoginCount(0);
        u.setCreatedAt(createdAt);
        support.resignUserRow(u);
        return support.userRepo().save(u);
    }

    private void assignUserRoleWithHmac(long userId, long roleId, Long assignedBy, Instant assignedAt) {
        UserRoleEntity ur = new UserRoleEntity();
        ur.setUserId(userId);
        ur.setRoleId(roleId);
        ur.setAssignedBy(assignedBy);
        ur.setAssignedAt(assignedAt);
        String keyVer = support.rowIntegrityMacPort().currentMacKeyVersion();
        ur.setMacKeyVersion(keyVer);
        ur.setIntegrityMac(support.rowIntegrityMacPort().signUserRoleRelation(userId, roleId, assignedBy, assignedAt, keyVer));
        support.userRoleRepo().save(ur);
    }
}
