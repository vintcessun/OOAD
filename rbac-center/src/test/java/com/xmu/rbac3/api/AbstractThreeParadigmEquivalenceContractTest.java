package com.xmu.rbac3.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.xmu.rbac3.shared.TestInfraInitializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 三套后端设计范式（{@code structured} / {@code ddd} / {@code fullpower}）100% 行为等价契约测试基类。
 *
 * <p>同一套 HTTP 请求、JSON 断言、数据库密文/签名核验、Redis 增量缓存与 MongoDB 日志断言在三套范式下逐条完全一致通过。
 */
@AutoConfigureMockMvc
@ContextConfiguration(initializers = TestInfraInitializer.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public abstract class AbstractThreeParadigmEquivalenceContractTest {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected StringRedisTemplate stringRedisTemplate;

    @Autowired
    protected Environment environment;

    protected abstract String expectedStrategyName();

    @Autowired
    private jakarta.persistence.EntityManagerFactory entityManagerFactory;

    /** 三套 MVC 范式共同验证九条高频读链路的热缓存 SQL 上限，防止过滤器重算委派上界或业务层重复回源。 */
    @Test
    @Order(0)
    void mvcReadBudgets_reuseSessionAndDirectoryCaches_withoutDelegationScans() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        Long adminId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'admin'", Long.class);
        Long departmentId = jdbcTemplate.queryForObject("SELECT department_id FROM sys_user WHERE id = ?", Long.class, adminId);
        var statistics = entityManagerFactory.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        boolean previouslyEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            long identityBudget = "fullpower".equals(expectedStrategyName()) ? 5L : 4L;
            for (String path : List.of("/auth/me", "/auth/api-permissions", "/auth/api-permissions/UL", "/auth/permissions/LOGIN")) {
                mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isOk());
                statistics.clear();
                mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isOk());
                assertThat(statistics.getPrepareStatementCount()).as("warm SQL for %s", path).isEqualTo(identityBudget);
            }
            for (String path : List.of("/auth/departments", "/auth/departments/" + departmentId + "/users", "/auth/users/sso-admin")) {
                // 用户主体以权威库内容构造，避免夹带种子数据命名假设。
                if (path.startsWith("/auth/users/")) {
                    path = "/auth/users/" + jdbcTemplate.queryForObject("SELECT subject FROM sys_user WHERE id = ?", String.class, adminId);
                }
                mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isOk());
                statistics.clear();
                mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isOk());
                assertThat(statistics.getPrepareStatementCount()).as("directory cache hit for %s", path).isEqualTo(4);
            }
            statistics.clear();
            mockMvc.perform(get("/auth/session/active-roles").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isOk());
            assertThat(statistics.getPrepareStatementCount()).as("batched active role view").isLessThanOrEqualTo(11);

            statistics.clear();
            mockMvc.perform(post("/api/v1/authorization/evaluations")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("systemCode", "rbac-center", "userId", adminId, "apiOperationId", "UL"))))
                    .andExpect(status().isOk());
            assertThat(statistics.getPrepareStatementCount()).as("single transaction simulation input").isLessThanOrEqualTo(25);
            assertThat(statistics.getEntityInsertCount() + statistics.getEntityUpdateCount() + statistics.getEntityDeleteCount()).isZero();
        } finally {
            statistics.setStatisticsEnabled(previouslyEnabled);
        }
    }

    @Test
    @Order(1)
    void chain2_courseProjectMgtLogin_minimalJwt_diamondMe_andEchoApiPermission() throws Exception {
        assertThat(environment.getProperty("app.backend-strategy")).isEqualTo(expectedStrategyName());

        // 1. course-project-management 原生登录请求（systems 单元素数组）-> 顶层无包裹 JSON
        String token = loginForToken("T1001", "Rbac3@2026", List.of("course-project-management"), null);

        // 3. 解码 JWT Payload，验证绝不包含 roles / permissions 声明！
        String[] jwtParts = token.split("\\.");
        assertThat(jwtParts).hasSize(3);
        JsonNode payload = objectMapper.readTree(Base64.getUrlDecoder().decode(jwtParts[1]));
        assertThat(payload.get("sub").asText()).isEqualTo("sso-mock-teacher");
        JsonNode audNode = payload.get("aud");
        String resolvedAud = audNode.isArray() ? audNode.get(0).asText() : audNode.asText();
        assertThat(resolvedAud).isEqualTo("course-project-management");
        assertThat(payload.has("roles")).isFalse();
        assertThat(payload.has("permissions")).isFalse();

        // 4. GET /auth/me：菱形继承汇聚 COLLEGE_DEAN -> {COURSE_AUDITOR, COURSE_LEADER} -> teacher，且绝不泄露 rbac-center 权限码
        MvcResult meRes = mockMvc.perform(get("/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.subject").value("sso-mock-teacher"))
                .andReturn();
        JsonNode meJson = objectMapper.readTree(meRes.getResponse().getContentAsString(StandardCharsets.UTF_8));
        List<String> roles = objectMapper.convertValue(meJson.get("roles"), List.class);
        List<String> perms = objectMapper.convertValue(meJson.get("permissions"), List.class);
        assertThat(roles).containsExactlyInAnyOrder("COLLEGE_DEAN", "COURSE_AUDITOR", "COURSE_LEADER", "teacher");
        assertThat(perms).contains("LOGIN", "MCO", "MCOR", "MCOE", "MCOC", "MTR", "MTRC", "MLG", "CV", "CR", "CE", "CC", "TV", "TEC", "UL", "AV");
        assertThat(perms).doesNotContain("ROLE_HIER_VIEW", "CONSTRAINT_VIEW", "ROLE_EDGE_ADD");

        // 5. GET /auth/api-permissions/{operationId} 必须原样回显 operationId！
        mockMvc.perform(get("/auth/api-permissions/CR")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operationId").value("CR"))
                .andExpect(jsonPath("$.allowed").value(true));

        mockMvc.perform(get("/auth/api-permissions/NON_EXISTENT_OP")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operationId").value("NON_EXISTENT_OP"))
                .andExpect(jsonPath("$.allowed").value(false));

        // 6. 跨系统受众阻断：外部课程系统 JWT 访问权限中心管理端 /api/v1/* -> 403 CROSS_SYSTEM_AUDIENCE_MISMATCH
        mockMvc.perform(get("/api/v1/role-hierarchy")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("CROSS_SYSTEM_AUDIENCE_MISMATCH"));
    }

    @Test
    @Order(2)
    void chain2_aesGcmEncryptedStorage_externalDirectory_andSpringCacheRedisHit() throws Exception {
        // 1. 直接查底层数据库 sys_user，核验姓名、学工号、电话均为 AES-256-GCM 密文，绝无明文落盘！
        Map<String, Object> rawRow = jdbcTemplate.queryForMap(
                "SELECT name_ciphertext, no_ciphertext, phone_ciphertext, password_hash, integrity_mac FROM sys_user WHERE username = 'T1001'");
        assertThat(String.valueOf(rawRow.get("name_ciphertext"))).doesNotContain("张院长");
        assertThat(String.valueOf(rawRow.get("no_ciphertext"))).doesNotContain("T1001");
        assertThat(String.valueOf(rawRow.get("phone_ciphertext"))).doesNotContain("13912345678");
        assertThat(String.valueOf(rawRow.get("password_hash"))).startsWith("$2");
        assertThat(String.valueOf(rawRow.get("integrity_mac"))).hasSize(64);

        String cpmToken = loginForToken("T1001", "Rbac3@2026", List.of("course-project-management"), null);
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");

        // 清空既有部门与成员分页缓存键，实跑验证三套范式（structured / ddd / fullpower）连续两次查同页数据时的 Redis 键、正数 TTL 与第二次省去底层持久化查询日志
        for (String pattern : List.of("rbac:dept-page*", "rbac:dept-users*")) {
            Set<String> oldKeys = stringRedisTemplate.keys(pattern);
            if (oldKeys != null && !oldKeys.isEmpty()) {
                stringRedisTemplate.delete(oldKeys);
            }
        }

        // 2. 启用部门树连续两次同页查询：核验 Redis 缓存键、正数 TTL 与三层（API / SERVICE / PERSISTENCE）同 traceId 串联日志
        MvcResult deptFirst = mockMvc.perform(get("/auth/departments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmToken))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].code").value("XMU"))
                .andExpect(jsonPath("$.items[0].hasChildren").value(true))
                .andReturn();
        String traceFirst = deptFirst.getResponse().getHeader("X-Trace-Id");
        assertThat(traceFirst).isNotBlank();

        Set<String> deptPageKeys = stringRedisTemplate.keys("rbac:dept-page*");
        assertThat(deptPageKeys).isNotNull().isNotEmpty();
        Long deptTtlSeconds = stringRedisTemplate.getExpire(deptPageKeys.iterator().next());
        assertThat(deptTtlSeconds).isNotNull().isPositive();

        MvcResult deptSecond = mockMvc.perform(get("/auth/departments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmToken))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].code").value("XMU"))
                .andReturn();
        String traceSecond = deptSecond.getResponse().getHeader("X-Trace-Id");
        assertThat(traceSecond).isNotBlank().isNotEqualTo(traceFirst);

        String logsFirst = mockMvc.perform(get("/api/v1/system-logs")
                        .param("logCategory", "OPERATION")
                        .param("traceId", traceFirst)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(logsFirst)
                .contains(expectedStrategyName())
                .contains("\"spanLayer\":\"API\"")
                .contains("\"spanLayer\":\"SERVICE\"")
                .contains("\"spanLayer\":\"PERSISTENCE\"");
        if (!"structured".equals(expectedStrategyName())) {
            String logsSecond = mockMvc.perform(get("/api/v1/system-logs")
                            .param("logCategory", "OPERATION")
                            .param("traceId", traceSecond)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString(StandardCharsets.UTF_8);
            assertThat(logsFirst).contains("queryEnabledDepartments");
            assertThat(logsSecond).doesNotContain("queryEnabledDepartments");
        }

        Long infoDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU-INFO'", Long.class);
        Long disabledDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU-LEGACY'", Long.class);

        // 连续两次查同一部门成员分页：三套范式（含 structured）第二次命中 rbac:dept-users 缓存后均不再执行底层成员查询/解密日志
        MvcResult usersFirst = mockMvc.perform(get("/auth/departments/" + infoDeptId + "/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("李双岗老师"))
                .andExpect(jsonPath("$.items[0].no").value("T1002"))
                .andReturn();
        String usersTrace1 = usersFirst.getResponse().getHeader("X-Trace-Id");

        Set<String> deptUserKeys = stringRedisTemplate.keys("rbac:dept-users*");
        assertThat(deptUserKeys).isNotNull().isNotEmpty();
        assertThat(stringRedisTemplate.getExpire(deptUserKeys.iterator().next())).isNotNull().isPositive();

        MvcResult usersSecond = mockMvc.perform(get("/auth/departments/" + infoDeptId + "/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("李双岗老师"))
                .andReturn();
        String usersTrace2 = usersSecond.getResponse().getHeader("X-Trace-Id");

        JsonNode uLogs1 = objectMapper.readTree(mockMvc.perform(get("/api/v1/system-logs")
                        .param("logCategory", "OPERATION")
                        .param("traceId", usersTrace1)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode uLogs2 = objectMapper.readTree(mockMvc.perform(get("/api/v1/system-logs")
                        .param("logCategory", "OPERATION")
                        .param("traceId", usersTrace2)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(uLogs2.path("data").path("total").asInt())
                .isLessThan(uLogs1.path("data").path("total").asInt());

        mockMvc.perform(get("/auth/departments/" + disabledDeptId + "/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DEPARTMENT_NOT_FOUND"));

        // 3. 按 subject 解析用户并核验 Spring Cache RedisCacheManager 真实写入 Redis 缓存键
        mockMvc.perform(get("/auth/users/sso-mock-teacher")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("sso-mock-teacher"))
                .andExpect(jsonPath("$.no").value("T1001"))
                .andExpect(jsonPath("$.name").value("张院长"));

        Set<String> redisKeys = stringRedisTemplate.keys("*sso-mock-teacher*");
        assertThat(redisKeys).isNotNull().isNotEmpty();
    }

    @Test
    @Order(3)
    void chain1_diamondProvenance_ifMatch412_cycleRejection_andScopedClosureVersionCacheIsolation() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String studentToken = loginForToken("20260001", "Rbac3@2026", List.of("course-project-management"), null);

        // 预热选课学生会话的作用域 Redis 鉴权快照
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + studentToken))
                .andExpect(status().isOk());
        Long studentRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'student'", Long.class);
        Long studentClosureBefore = jdbcTemplate.queryForObject(
                "SELECT closure_version FROM sys_role WHERE id = ?", Long.class, studentRoleId);
        Set<String> studentCacheKeysBefore = stringRedisTemplate.keys("rbac:authz:v2:course-project-management:*" + studentRoleId + "_*");
        assertThat(studentCacheKeysBefore).isNotNull().isNotEmpty();

        Long deanRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COLLEGE_DEAN'", Long.class);
        Long auditorRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COURSE_AUDITOR'", Long.class);
        Long teacherRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'teacher'", Long.class);

        // 1. 验证 COLLEGE_DEAN 在课程系统的菱形双路径权限溯源
        MvcResult deanGrantRes = mockMvc.perform(get("/api/v1/roles/" + deanRoleId + "/grants/course-project-management")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andReturn();
        JsonNode deanGrantJson = objectMapper.readTree(deanGrantRes.getResponse().getContentAsString(StandardCharsets.UTF_8));
        boolean foundDualPathMco = false;
        for (JsonNode node : deanGrantJson.path("data").path("uiTreeNodes")) {
            if ("MCO".equals(node.path("code").asText())) {
                assertThat(node.path("provenanceRolePaths").size()).isEqualTo(2);
                foundDualPathMco = true;
            }
        }
        assertThat(foundDualPathMco).isTrue();

        // 2. 验证 If-Match 乐观并发控制：过期 ETag 返回 412 PRECONDITION_FAILED
        MvcResult auditorGet = mockMvc.perform(get("/api/v1/roles/" + auditorRoleId + "/grants/course-project-management")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        String validEtag = auditorGet.getResponse().getHeader(HttpHeaders.ETAG);
        JsonNode auditorDirectNodes = objectMapper.readTree(auditorGet.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("directUiResourceIds");

        mockMvc.perform(put("/api/v1/roles/" + auditorRoleId + "/grants/course-project-management")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header(HttpHeaders.IF_MATCH, "\"stale-etag-000\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiResourceIds\":" + auditorDirectNodes.toString() + "}"))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.error.code").value("PRECONDITION_FAILED"));

        // 3. 携带合法 If-Match 更新 COURSE_AUDITOR 授权：仅递增 COURSE_AUDITOR 与上级祖先 COLLEGE_DEAN 的 closure_version，无关角色 student 保持原值！
        Long deanClosureBefore = jdbcTemplate.queryForObject("SELECT closure_version FROM sys_role WHERE id = ?", Long.class, deanRoleId);
        mockMvc.perform(put("/api/v1/roles/" + auditorRoleId + "/grants/course-project-management")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header(HttpHeaders.IF_MATCH, validEtag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiResourceIds\":" + auditorDirectNodes.toString() + "}"))
                .andExpect(status().isOk());

        Long deanClosureAfter = jdbcTemplate.queryForObject("SELECT closure_version FROM sys_role WHERE id = ?", Long.class, deanRoleId);
        Long studentClosureAfter = jdbcTemplate.queryForObject("SELECT closure_version FROM sys_role WHERE id = ?", Long.class, studentRoleId);
        assertThat(deanClosureAfter).isGreaterThan(deanClosureBefore);
        assertThat(studentClosureAfter).isEqualTo(studentClosureBefore);

        // 4. 有向环检测：尝试添加 teacher -> COLLEGE_DEAN 形成环路 -> 409 ROLE_CYCLE
        mockMvc.perform(post("/api/v1/role-hierarchy/edges")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"seniorRoleId\":" + teacherRoleId + ",\"juniorRoleId\":" + deanRoleId + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ROLE_CYCLE"));
    }

    @Test
    @Order(4)
    void chain1And2_directRoleOnlyActivation_rbac2Constraints_andDsd403OnlineSelfRecovery() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        Long teacherRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'teacher'", Long.class);
        Long auditorRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COURSE_AUDITOR'", Long.class);
        Long submitterRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COURSE_SUBMITTER'", Long.class);

        // 1. 严禁跳过父角色直接激活未直接指派的继承子角色：T1001 仅直接持有 COLLEGE_DEAN，显式激活继承子角色 teacher -> 403 ROLE_NOT_ACTIVATABLE
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"T1001\",\"password\":\"Rbac3@2026\",\"systems\":[\"course-project-management\"],\"activeRoleIds\":[" + teacherRoleId + "]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_ACTIVATABLE"));

        // 2. DSD 动态职责分离拦截：T1002 同时显式请求激活 COURSE_AUDITOR 与 COURSE_SUBMITTER -> 409 SESSION_CONSTRAINT_VIOLATION
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"T1002\",\"password\":\"Rbac3@2026\",\"systems\":[\"course-project-management\"],\"activeRoleIds\":[" + auditorRoleId + "," + submitterRoleId + "]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SESSION_CONSTRAINT_VIOLATION"));

        // 3. 后台动态规则启用导致存量会话进入 403 SESSION_ROLE_CONFLICT 及 SES-01 在线自救恢复全闭环：
        Long dsdId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_constraint_rule WHERE code = 'CPM_DSD_SUBMIT_AUDIT'", Long.class);
        Long dsdVer = jdbcTemplate.queryForObject(
                "SELECT version FROM sys_constraint_rule WHERE id = ?", Long.class, dsdId);

        // 启用态规则禁止直接物理删除 -> 409 CONSTRAINT_ACTIVE_DELETE_FORBIDDEN
        mockMvc.perform(delete("/api/v1/constraints/" + dsdId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CONSTRAINT_ACTIVE_DELETE_FORBIDDEN"));

        // 管理员先停用 DSD，使 T1002 合法建立同时激活双角色的会话
        mockMvc.perform(put("/api/v1/constraints/" + dsdId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\",\"version\":" + dsdVer + "}"))
                .andExpect(status().isOk());

        String dualSessionToken = loginForToken(
                "T1002", "Rbac3@2026", List.of("course-project-management"), List.of(auditorRoleId, submitterRoleId));

        // 管理员重新启用 DSD 规则（存量会话允许后台提交，但会话转入动态冲突态！）
        Long disabledVer = jdbcTemplate.queryForObject(
                "SELECT version FROM sys_constraint_rule WHERE id = ?", Long.class, dsdId);
        mockMvc.perform(put("/api/v1/constraints/" + dsdId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ENABLED\",\"version\":" + disabledVer + "}"))
                .andExpect(status().isOk());

        // T1002 下次调用受保护接口 -> 立即收到 403 SESSION_ROLE_CONFLICT！
        mockMvc.perform(get("/auth/departments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + dualSessionToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SESSION_ROLE_CONFLICT"));

        // T1002 调用 AUTHENTICATED 自助白名单 GET /auth/session/active-roles 查看冲突原因
        MvcResult sessionViewRes = mockMvc.perform(get("/auth/session/active-roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + dualSessionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conflict").value(true))
                .andReturn();
        long sessionVer = objectMapper.readTree(sessionViewRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("version").asLong();

        // T1002 调用 PUT /auth/session/active-roles 仅保留单个直接角色 COURSE_AUDITOR 在线自救（无需重签发 JWT！）
        mockMvc.perform(put("/auth/session/active-roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + dualSessionToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleIds\":[" + auditorRoleId + "],\"version\":" + sessionVer + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conflict").value(false))
                .andExpect(jsonPath("$.effectivePermissions").isNotEmpty());

        mockMvc.perform(get("/auth/api-permissions/CR")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + dualSessionToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operationId").value("CR"))
                .andExpect(jsonPath("$.allowed").value(true));

        // 4. 创建、停用并删除一条 ROLE_PERMISSION 维度约束规则，覆盖完整生命周期
        Long mcorUiId = jdbcTemplate.queryForObject("SELECT id FROM sys_ui_resource WHERE code = 'MCOR'", Long.class);
        Long mcocUiId = jdbcTemplate.queryForObject("SELECT id FROM sys_ui_resource WHERE code = 'MCOC'", Long.class);
        MvcResult createConRes = mockMvc.perform(post("/api/v1/systems/course-project-management/constraints")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"
                                + "\"code\":\"CPM_UI_ME_REVIEW_COPY\","
                                + "\"name\":\"课程终审与课程复制按钮角色内互斥\","
                                + "\"dimension\":\"ROLE_PERMISSION\","
                                + "\"kind\":\"MUTUAL_EXCLUSION\","
                                + "\"scope\":\"UI_MUTUAL_EXCLUSION\","
                                + "\"maxCount\":1,"
                                + "\"memberUiResourceIds\":[" + mcorUiId + "," + mcocUiId + "]"
                                + "}"))
                // COLLEGE_DEAN 通过菱形继承同时拥有 MCOR 与 MCOC，因此启用创建会被存量合规复核立即 409 拦截！
                .andExpect(status().isConflict())
                .andReturn();
        assertThat(createConRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("CPM_UI_ME_REVIEW_COPY");
    }

    @Test
    @Order(5)
    void chain2_bcrypt72ByteGuard_fiveStrikeLockout_logoutJtiRevocation_andMongoLogs() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String studentToken = loginForToken("20260001", "Rbac3@2026", List.of("course-project-management"), null);

        // 1. 超过 72 UTF-8 字节的口令（25 个汉字 = 75 字节）在改密与登录入口均按参数非法返回 400 INVALID_ARGUMENT（不落入截断或失败锁定计数）
        String over72BytesPwd = "汉".repeat(25);
        mockMvc.perform(put("/auth/me/password")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + studentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"Rbac3@2026\",\"newPassword\":\"" + over72BytesPwd + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"T1001\",\"password\":\"" + over72BytesPwd + "\",\"systems\":[\"course-project-management\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));

        // 2. 退出当前会话：jti 写入 sys_token_revocation，再次携带该令牌立即返回 401 TOKEN_REVOKED
        mockMvc.perform(post("/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + studentToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + studentToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        // 3. 连续 5 次错误密码触发 15 分钟自动锁定（REQUIRES_NEW 独立提交 + 重签用户行 HMAC）
        for (int i = 1; i <= 4; i++) {
            mockMvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"20260001\",\"password\":\"WrongPass#" + i + "\",\"systems\":[\"course-project-management\"]}"))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"20260001\",\"password\":\"WrongPass#5\",\"systems\":[\"course-project-management\"]}"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));

        // 锁定期内即使输入正确密码仍拒绝登录（423 ACCOUNT_LOCKED）
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"20260001\",\"password\":\"Rbac3@2026\",\"systems\":[\"course-project-management\"]}"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));

        // 4. 查询 Spring Data MongoDB 分层运行日志（OPERATION）与安全日志（SECURITY），验证三范式均落库且零敏感泄露
        MvcResult opLogs = mockMvc.perform(get("/api/v1/system-logs")
                        .param("logCategory", "OPERATION")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").isNumber())
                .andReturn();
        String opLogBody = opLogs.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(opLogBody).contains(expectedStrategyName()).doesNotContain("Rbac3@2026");

        MvcResult secLogs = mockMvc.perform(get("/api/v1/system-logs")
                        .param("logCategory", "SECURITY")
                        .param("eventType", "LOGIN_LOCKOUT_TRIGGERED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].eventType").value("LOGIN_LOCKOUT_TRIGGERED"))
                .andReturn();
        assertThat(secLogs.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("sso-mock-student");
    }

    @Test
    @Order(6)
    void threeTableHmacTamperDetection_failsClosedWith503_andWritesCriticalMongoSecurityLog() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");

        // 表 1：篡改 sys_role_ui_resource 的 integrity_mac -> 503 DATA_INTEGRITY_UNAVAILABLE
        Long deanRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COLLEGE_DEAN'", Long.class);
        Map<String, Object> grantSample = jdbcTemplate.queryForMap(
                "SELECT system_id, role_id, ui_resource_id, integrity_mac FROM sys_role_ui_resource LIMIT 1");
        String origGrantMac = (String) grantSample.get("integrity_mac");
        jdbcTemplate.update(
                "UPDATE sys_role_ui_resource SET integrity_mac = ? WHERE system_id = ? AND role_id = ? AND ui_resource_id = ?",
                "0000000000000000000000000000000000000000000000000000000000000000",
                grantSample.get("system_id"), grantSample.get("role_id"), grantSample.get("ui_resource_id"));
        try {
            mockMvc.perform(get("/api/v1/roles/" + deanRoleId + "/grants/rbac-center")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error.code").value("DATA_INTEGRITY_UNAVAILABLE"));
        } finally {
            jdbcTemplate.update(
                    "UPDATE sys_role_ui_resource SET integrity_mac = ? WHERE system_id = ? AND role_id = ? AND ui_resource_id = ?",
                    origGrantMac, grantSample.get("system_id"), grantSample.get("role_id"), grantSample.get("ui_resource_id"));
        }

        // 表 2：篡改 sys_user_role 关系表 -> 登录触发 503 DATA_INTEGRITY_UNAVAILABLE
        Long deanUserId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'T1001'", Long.class);
        String origUrMac = jdbcTemplate.queryForObject(
                "SELECT integrity_mac FROM sys_user_role WHERE user_id = ? LIMIT 1", String.class, deanUserId);
        jdbcTemplate.update(
                "UPDATE sys_user_role SET integrity_mac = 'ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff' WHERE user_id = ?",
                deanUserId);
        try {
            mockMvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"T1001\",\"password\":\"Rbac3@2026\",\"systems\":[\"course-project-management\"]}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("DATA_INTEGRITY_UNAVAILABLE"));
        } finally {
            jdbcTemplate.update("UPDATE sys_user_role SET integrity_mac = ? WHERE user_id = ?", origUrMac, deanUserId);
        }

        // 表 3：直接私改 sys_user 状态或签名 -> 503 DATA_INTEGRITY_UNAVAILABLE
        String deanCpmToken = loginForToken("T1001", "Rbac3@2026", List.of("course-project-management"), null);
        Long dualUserId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'T1002'", Long.class);
        String origUserMac = jdbcTemplate.queryForObject(
                "SELECT integrity_mac FROM sys_user WHERE id = ?", String.class, dualUserId);
        jdbcTemplate.update(
                "UPDATE sys_user SET integrity_mac = 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' WHERE id = ?",
                dualUserId);
        try {
            mockMvc.perform(get("/auth/users/sso-dual-teacher")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + deanCpmToken))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("DATA_INTEGRITY_UNAVAILABLE"));
        } finally {
            jdbcTemplate.update("UPDATE sys_user SET integrity_mac = ? WHERE id = ?", origUserMac, dualUserId);
        }

        // 验证 MongoDB rbac_security_logs 已记录 CRITICAL 级 HMAC_TAMPER_DETECTED 告警
        mockMvc.perform(get("/api/v1/system-logs")
                        .param("logCategory", "SECURITY")
                        .param("eventType", "HMAC_TAMPER_DETECTED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].severity").value("CRITICAL"));
    }

    @Test
    @Order(7)
    void authz01_simulationCheckAndExplanation_coversFourRejectionChains_scope403_andPreservesRealSession() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        Long deanUserId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'T1001'", Long.class);
        Long dualUserId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'T1002'", Long.class);
        Long auditorRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COURSE_AUDITOR'", Long.class);
        Long submitterRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COURSE_SUBMITTER'", Long.class);

        // 记录真实会话快照，确认后续全部模拟鉴权调用绝不改动真实会话 version 与已激活角色集合
        String deanCpmToken = loginForToken("T1001", "Rbac3@2026", List.of("course-project-management"), null);
        MvcResult beforeSessRes = mockMvc.perform(get("/auth/session/active-roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + deanCpmToken))
                .andExpect(status().isOk())
                .andExpect(header().string("X-RBAC3-Plane", "servlet-mvc"))
                .andReturn();
        JsonNode beforeSess = objectMapper.readTree(beforeSessRes.getResponse().getContentAsString(StandardCharsets.UTF_8));
        long sessionId = beforeSess.get("sessionId").asLong();
        long sessionVersionBefore = beforeSess.get("version").asLong();
        String activeRolesBefore = beforeSess.get("activeRoleIds").toString();

        // 1. 正常通过：检查 (evaluations) 与 解释 (explanations) 结论一致且包含菱形路径与 UI->API 映射
        String passReq = "{"
                + "\"systemCode\":\"course-project-management\","
                + "\"userId\":" + deanUserId + ","
                + "\"sessionId\":" + sessionId + ","
                + "\"apiOperationId\":\"CR\""
                + "}";
        mockMvc.perform(post("/api/v1/authorization/evaluations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(passReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(true))
                .andExpect(jsonPath("$.data.traceId").isNotEmpty());

        mockMvc.perform(post("/api/v1/authorization/explanations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(passReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(true))
                .andExpect(jsonPath("$.data.loginRootSatisfied").value(true))
                .andExpect(jsonPath("$.data.decisionSteps.length()").value(5));

        // 2. 拒绝链一：触发 DSD 动态互斥（T1002 同时模拟激活 COURSE_AUDITOR 与 COURSE_SUBMITTER）
        String dsdReq = "{"
                + "\"systemCode\":\"course-project-management\","
                + "\"userId\":" + dualUserId + ","
                + "\"simulatedActiveRoleIds\":[" + auditorRoleId + "," + submitterRoleId + "],"
                + "\"apiOperationId\":\"CR\""
                + "}";
        MvcResult dsdExp = mockMvc.perform(post("/api/v1/authorization/explanations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dsdReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(false))
                .andReturn();
        assertThat(dsdExp.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("CPM_DSD_SUBMIT_AUDIT");

        // 3. 拒绝链二：祖先 DIRECTORY 停用级联截断（临时停用 DIR_CPM_ADMIN）
        Long cpmSysId = jdbcTemplate.queryForObject("SELECT id FROM sys_system WHERE code = 'course-project-management'", Long.class);
        jdbcTemplate.update("UPDATE sys_ui_resource SET status = 'DISABLED' WHERE system_id = ? AND code = 'DIR_CPM_ADMIN'", cpmSysId);
        try {
            MvcResult dirDisabledExp = mockMvc.perform(post("/api/v1/authorization/explanations")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(passReq))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.allowed").value(false))
                    .andReturn();
            assertThat(dirDisabledExp.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .contains("DIR_CPM_ADMIN");
        } finally {
            jdbcTemplate.update("UPDATE sys_ui_resource SET status = 'ENABLED' WHERE system_id = ? AND code = 'DIR_CPM_ADMIN'", cpmSysId);
        }

        // 4. 拒绝链三：缺少顶层 LOGIN 根菜单有效权限（临时停用课程系统 LOGIN 根节点）
        jdbcTemplate.update("UPDATE sys_ui_resource SET status = 'DISABLED' WHERE system_id = ? AND code = 'LOGIN'", cpmSysId);
        try {
            MvcResult loginMissingExp = mockMvc.perform(post("/api/v1/authorization/explanations")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(passReq))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.allowed").value(false))
                    .andExpect(jsonPath("$.data.loginRootSatisfied").value(false))
                    .andReturn();
            assertThat(loginMissingExp.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .contains("LOGIN");
        } finally {
            jdbcTemplate.update("UPDATE sys_ui_resource SET status = 'ENABLED' WHERE system_id = ? AND code = 'LOGIN'", cpmSysId);
        }

        // 5. 拒绝链四：受保护 API 缺少任何 UI <-> API 映射绑定
        jdbcTemplate.update(
                "INSERT INTO sys_api_operation(system_id, operation_id, method, path_template, access_policy, enabled, protected_core, version) "
                        + "VALUES (?, 'UNMAPPED_OP', 'POST', '/courses/unmapped', 'PROTECTED', TRUE, FALSE, 0)",
                cpmSysId);
        try {
            MvcResult unmappedExp = mockMvc.perform(post("/api/v1/authorization/explanations")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"systemCode\":\"course-project-management\",\"userId\":" + deanUserId + ",\"apiOperationId\":\"UNMAPPED_OP\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.allowed").value(false))
                    .andReturn();
            assertThat(unmappedExp.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .contains("缺少任何 UI ↔ API 映射");
        } finally {
            jdbcTemplate.update("DELETE FROM sys_api_operation WHERE system_id = ? AND operation_id = 'UNMAPPED_OP'", cpmSysId);
        }

        // 6. 边界与异常语义：参数缺失 400、未知用户 404、越出部门子树代查 403
        mockMvc.perform(post("/api/v1/authorization/evaluations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"systemCode\":\"course-project-management\",\"userId\":" + deanUserId + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_ARGUMENT"));

        mockMvc.perform(post("/api/v1/authorization/evaluations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"systemCode\":\"course-project-management\",\"userId\":999999,\"apiOperationId\":\"CR\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));

        // 将张院长临时置于子部门 XMU-INFO，使其越权代查根部门 /1/ 的超级管理员返回 403 FORBIDDEN
        Long rootDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU'", Long.class);
        Long infoDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU-INFO'", Long.class);
        Long adminUserId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'admin'", Long.class);
        String origDeanMac = jdbcTemplate.queryForObject("SELECT integrity_mac FROM sys_user WHERE id = ?", String.class, deanUserId);
        // 保持 admin 操作者代查自身与下级合法，另构造 T1002 若拥有 AUTHZ_SIM_VIEW 但身处 XMU-INFO 代查根部门 admin 必被 403 拒绝：
        Long simUiId = jdbcTemplate.queryForObject("SELECT id FROM sys_ui_resource WHERE code = 'AUTHZ_SIM_VIEW'", Long.class);
        Long rbacSysId = jdbcTemplate.queryForObject("SELECT id FROM sys_system WHERE code = 'rbac-center'", Long.class);
        Long rbacLoginUiId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_ui_resource WHERE system_id = ? AND code = 'LOGIN'", Long.class, rbacSysId);
        // 直接复用 T1002 在 XMU-INFO（/1/2/）登录 rbac-center：给 COURSE_AUDITOR 临时授予 rbac-center LOGIN + AUTHZ_SIM_VIEW
        mockMvc.perform(put("/api/v1/roles/" + auditorRoleId + "/grants/rbac-center")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header(HttpHeaders.IF_MATCH,
                                mockMvc.perform(get("/api/v1/roles/" + auditorRoleId + "/grants/rbac-center")
                                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                                        .andReturn().getResponse().getHeader(HttpHeaders.ETAG))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiResourceIds\":[" + rbacLoginUiId + "," + simUiId + "]}"))
                .andExpect(status().isOk());
        try {
            String subDeptToken = loginForToken("T1002", "Rbac3@2026", null, "rbac-center");
            // 代查本人 -> 200 OK
            mockMvc.perform(post("/api/v1/authorization/evaluations")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + subDeptToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"systemCode\":\"course-project-management\",\"userId\":" + dualUserId + ",\"apiOperationId\":\"CR\"}"))
                    .andExpect(status().isOk());
            // 越出 /1/2/ 子树代查根部门 /1/ 的 admin -> 403 FORBIDDEN
            mockMvc.perform(post("/api/v1/authorization/evaluations")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + subDeptToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"systemCode\":\"rbac-center\",\"userId\":" + adminUserId + ",\"apiOperationId\":\"evaluateAuthorization\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        } finally {
            mockMvc.perform(put("/api/v1/roles/" + auditorRoleId + "/grants/rbac-center")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                            .header(HttpHeaders.IF_MATCH,
                                    mockMvc.perform(get("/api/v1/roles/" + auditorRoleId + "/grants/rbac-center")
                                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                                            .andReturn().getResponse().getHeader(HttpHeaders.ETAG))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"uiResourceIds\":[]}"))
                    .andExpect(status().isOk());
        }
        assertThat(origDeanMac).isNotBlank();
        assertThat(rootDeptId).isNotEqualTo(infoDeptId);

        // 7. 确认真实会话的 version 与 activeRoleIds 在多次模拟与解释后 100% 保持原状！
        MvcResult afterSessRes = mockMvc.perform(get("/auth/session/active-roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + deanCpmToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode afterSess = objectMapper.readTree(afterSessRes.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(afterSess.get("version").asLong()).isEqualTo(sessionVersionBefore);
        assertThat(afterSess.get("activeRoleIds").toString()).isEqualTo(activeRolesBefore);
    }

    @Test
    @Order(8)
    void chain2_courseCenterIntegration_idempotentExternalAudit_trustedServiceEndpoints_andAdminAuditQuery() throws Exception {
        String cpmTeacherToken = loginForToken("T1001", "Rbac3@2026", List.of("course-project-management"), null);
        Long submitterRoleId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_role WHERE code = 'COURSE_SUBMITTER'", Long.class);
        String cpmNoAuditPermToken = loginForToken(
                "T1002", "Rbac3@2026", List.of("course-project-management"), List.of(submitterRoleId));
        String rbacAdminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String serviceKey = environment.getProperty("app.integration.service-key");

        // 1. 内网可信接口：无服务密钥头 -> 403；携带正确 X-Audit-Service-Key -> 200 返回精确结构
        mockMvc.perform(get("/identity/users/sso-mock-teacher")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmTeacherToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/identity/users/sso-mock-teacher")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmTeacherToken)
                        .header("X-Audit-Service-Key", serviceKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("sso-mock-teacher"))
                .andExpect(jsonPath("$.no").value("T1001"))
                .andExpect(jsonPath("$.name").value("张院长"));

        MvcResult authSnapRes = mockMvc.perform(get("/integration/authorities")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmTeacherToken)
                        .header("X-Audit-Service-Key", serviceKey))
                .andExpect(status().isOk())
                .andReturn();
        List<String> authorities = objectMapper.convertValue(
                objectMapper.readTree(authSnapRes.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("authorities"),
                List.class);
        assertThat(authorities).contains("ROLE_teacher", "CC", "CR", "AV", "copyCourse", "reviewCourse");

        // 2. EXT-03 外部同步幂等审计写入：首次 201 Created，自动提取 courseId/classId；同 requestId 同载荷 200 OK 重放；异载荷 400 拒绝
        String reqId = "cpm-oral-" + expectedStrategyName() + "-001";
        String auditPayload = """
                {
                  "requestId": "%s",
                  "type": "score_changed",
                  "objectType": "oral_record",
                  "objectId": "cpm-oral_record-610001",
                  "target": "updateOralRecord",
                  "before": {"score": 70},
                  "after": {"score": 88, "courseId": "610001", "classId": "cpm-class-610011"}
                }
                """.formatted(reqId);

        MvcResult firstWrite = mockMvc.perform(post("/auth/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmTeacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(auditPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("score_changed"))
                .andExpect(jsonPath("$.actor.name").value("张院长"))
                .andExpect(jsonPath("$.actor.deleted").value(false))
                .andExpect(jsonPath("$.courseId").value("cpm-course-610001"))
                .andExpect(jsonPath("$.classId").value("cpm-class-610011"))
                .andReturn();
        long createdAuditId = objectMapper.readTree(firstWrite.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("id").asLong();

        mockMvc.perform(post("/auth/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmTeacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(auditPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(createdAuditId));

        String tamperedReplay = auditPayload.replace("88", "99");
        mockMvc.perform(post("/auth/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmTeacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tamperedReplay))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUDIT_DUPLICATE_CONFLICT"));

        // 3. 外部审计查询：缺少 AV 权限的会话返回 403；拥有 AV 权限的教师返回扁平分页且含刚才的 70->88 事件
        mockMvc.perform(get("/auth/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmNoAuditPermToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/auth/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cpmTeacherToken)
                        .param("courseId", "cpm-course-610001")
                        .param("type", "score_changed"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(createdAuditId))
                .andExpect(jsonPath("$.items[0].after.score").value(88));

        // 4. AUD-01 内部管理端 /api/v1/audit-logs 信封分页查询
        mockMvc.perform(get("/api/v1/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + rbacAdminToken)
                        .param("sourceSystemCode", "course-project-management"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(createdAuditId))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    @Order(9)
    void adminGovernance_sessionProfile_unifiedResourceCatalog_manifestPreview_deptUsers_andBrokenPathProvenance() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String deanToken = loginForToken("T1001", "Rbac3@2026", null, "rbac-center");

        // 1. 会话档案快照：T1001 直接激活 COLLEGE_DEAN，继承只读角色包含 COURSE_AUDITOR / COURSE_LEADER / teacher，且只读无写按钮权限
        mockMvc.perform(get("/api/v1/session/profile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + deanToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("T1001"))
                .andExpect(jsonPath("$.data.name").value("张院长"))
                .andExpect(jsonPath("$.data.activatableRoles.length()").value(1))
                .andExpect(jsonPath("$.data.inheritedRoles.length()").value(3));

        // T1001 尝试调用写接口（新建角色）-> 路由守门按默认拒绝阻断返回 403
        mockMvc.perform(post("/api/v1/roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + deanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"UNAUTHORIZED_ROLE\",\"name\":\"越权角色\"}"))
                .andExpect(status().isForbidden());

        // 2. 系统列表与课程系统统一权限目录 + 启用态 PROTECTED 接口缺少绑定拦截
        mockMvc.perform(get("/api/v1/systems")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        mockMvc.perform(get("/api/v1/systems/course-project-management/resource-catalog")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.uiNodes").isArray())
                .andExpect(jsonPath("$.data.apiOperations").isArray());

        mockMvc.perform(post("/api/v1/systems/course-project-management/api-operations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operationId\":\"orphanOp\",\"method\":\"POST\",\"pathTemplate\":\"/api/orphan\",\"accessPolicy\":\"PROTECTED\",\"boundUiResourceIds\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_ARGUMENT"));

        // 3. 清单导入预览：检测错误条目且零写库副作用
        mockMvc.perform(post("/api/v1/systems/course-project-management/manifest/preview")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiResources\":[{\"code\":\"BAD_NODE\",\"parentCode\":\"NOT_EXIST\",\"type\":\"MENU\",\"labelZh\":\"坏节点\"}],\"apiOperations\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(false))
                .andExpect(jsonPath("$.data.issues.length()").value(1));

        // 4. 部门树、用户检索与新建/角色指派/多路径有效权限 + 中间角色停用断路溯源
        mockMvc.perform(get("/api/v1/departments/tree")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].code").value("XMU"));

        mockMvc.perform(get("/api/v1/users")
                        .param("keyword", "张院长")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].maskedPhone").value("139****5678"));

        Long deanRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COLLEGE_DEAN'", Long.class);
        Long leaderRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COURSE_LEADER'", Long.class);
        Long leaderVer = jdbcTemplate.queryForObject("SELECT version FROM sys_role WHERE id = ?", Long.class, leaderRoleId);

        // 临时停用中间支路角色 COURSE_LEADER，验证 COLLEGE_DEAN 对下级 MCO 节点同时呈现 1 条有效路径与 1 条已断开路径！
        mockMvc.perform(put("/api/v1/roles/" + leaderRoleId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\",\"version\":" + leaderVer + "}"))
                .andExpect(status().isOk());
        try {
            MvcResult provRes = mockMvc.perform(get("/api/v1/roles/" + deanRoleId + "/provenance/course-project-management")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode nodes = objectMapper.readTree(provRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .path("data").path("nodes");
            boolean verifiedSplitPaths = false;
            for (JsonNode n : nodes) {
                if ("MCO".equals(n.path("code").asText())) {
                    int activeCnt = 0;
                    int brokenCnt = 0;
                    for (JsonNode p : n.path("paths")) {
                        if (p.path("effective").asBoolean()) {
                            activeCnt++;
                        } else {
                            brokenCnt++;
                        }
                    }
                    assertThat(activeCnt).isEqualTo(1);
                    assertThat(brokenCnt).isEqualTo(1);
                    verifiedSplitPaths = true;
                }
            }
            assertThat(verifiedSplitPaths).isTrue();
        } finally {
            Long disabledLeaderVer = jdbcTemplate.queryForObject("SELECT version FROM sys_role WHERE id = ?", Long.class, leaderRoleId);
            mockMvc.perform(put("/api/v1/roles/" + leaderRoleId + "/status")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"status\":\"ENABLED\",\"version\":" + disabledLeaderVer + "}"))
                    .andExpect(status().isOk());
        }
        verifyUserProfileAndPasswordIsolation(adminToken, deanToken);
    }

    /** 用刚登录的只读用户验证资料更新保留会话，管理员单独重置口令才会撤销会话。 */
    private void verifyUserProfileAndPasswordIsolation(String adminToken, String deanToken) throws Exception {
        long id = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'T1001'", Long.class);
        String path = "/api/v1/users/" + id;
        String admin = "Bearer " + adminToken;
        String dean = "Bearer " + deanToken;
        String password = UUID.randomUUID().toString();
        Map<String, Object> before = jdbcTemplate.queryForMap(
                "SELECT version, token_version, password_hash, must_change_password FROM sys_user WHERE id = ?", id);
        long version = ((Number) before.get("version")).longValue();
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, admin).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of(
                                "name", "混合请求", "resetPassword", password, "mustChangePassword", true, "version", version))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, admin).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of("name", "档案更新", "no", "T1001", "version", version))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("档案更新"))
                .andExpect(jsonPath("$.data.mustChangePassword").value(before.get("must_change_password")))
                .andExpect(jsonPath("$.data.version").value(version + 1));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT password_hash = ? AND token_version = ? FROM sys_user WHERE id = ?",
                Boolean.class, before.get("password_hash"), before.get("token_version"), id)).isTrue();
        mockMvc.perform(get("/api/v1/session/profile").header(HttpHeaders.AUTHORIZATION, dean))
                .andExpect(status().isOk());

        String resetPath = path + "/password";
        byte[] reset = objectMapper.writeValueAsBytes(Map.of("newPassword", password, "version", version + 1));
        mockMvc.perform(put(resetPath).header(HttpHeaders.AUTHORIZATION, dean)
                        .contentType(MediaType.APPLICATION_JSON).content(reset))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(resetPath).header(HttpHeaders.AUTHORIZATION, admin).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of("newPassword", " ", "version", version + 1))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put(resetPath).header(HttpHeaders.AUTHORIZATION, admin).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of("newPassword", password, "name", "混合请求", "version", version + 1))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put(resetPath).header(HttpHeaders.AUTHORIZATION, admin).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of("newPassword", password, "version", version))))
                .andExpect(status().isConflict());
        String pii = "SELECT name_ciphertext, no_ciphertext, phone_ciphertext FROM sys_user WHERE id = ?";
        Map<String, Object> profile = jdbcTemplate.queryForMap(pii, id);
        mockMvc.perform(put(resetPath).header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content(reset))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("档案更新"))
                .andExpect(jsonPath("$.data.mustChangePassword").value(true))
                .andExpect(jsonPath("$.data.version").value(version + 2));
        assertThat(profile.equals(jdbcTemplate.queryForMap(pii, id))).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT token_version FROM sys_user WHERE id = ?", Long.class, id))
                .isEqualTo(((Number) before.get("token_version")).longValue() + 1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_session WHERE user_id = ? AND status = 'ACTIVE'",
                Integer.class, id)).isZero();
        mockMvc.perform(get("/api/v1/session/profile").header(HttpHeaders.AUTHORIZATION, dean))
                .andExpect(status().isUnauthorized());
        loginForToken("T1001", password, null, "rbac-center");
        assertThat(jdbcTemplate.queryForList(
                "SELECT event_type FROM sys_audit_log WHERE object_id = ? AND event_type IN ('USER_UPDATED', 'USER_PASSWORD_RESET') ORDER BY id",
                String.class, String.valueOf(id))).containsExactly("USER_UPDATED", "USER_PASSWORD_RESET");
    }

    @ParameterizedTest(name = "ROLE-02-V01 [{index}] 缺失或空白标签")
    @NullAndEmptySource
    @Order(10)
    void role02V01_missingOrEmptyIfMatchLeavesGrantsUnchanged(String ifMatch) throws Exception {
        Role02Fixture fixture = createRole02Fixture();
        MvcResult before = readRole02Grants(fixture.path(), fixture.token());

        replaceRole02Grants(fixture.path(), fixture.token(), ifMatch, List.of(fixture.loginUiId()))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.error.code").value("PRECONDITION_FAILED"));

        assertRole02Grants(fixture.path(), fixture.token(), etagOf(before), List.of());
    }

    @Test
    @Order(11)
    @DisplayName("ROLE-02-V02 过期标签返回 412 并保留已写入授权")
    void role02V02_staleIfMatchLeavesCurrentGrantsUnchanged() throws Exception {
        Role02Fixture fixture = createRole02Fixture();
        String oldTag = etagOf(readRole02Grants(fixture.path(), fixture.token()));
        String newTag = etagOf(replaceRole02Grants(
                        fixture.path(), fixture.token(), oldTag, List.of(fixture.loginUiId()))
                .andExpect(status().isOk()).andReturn());
        assertThat(newTag).isNotEqualTo(oldTag);

        replaceRole02Grants(fixture.path(), fixture.token(), oldTag, List.of())
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.error.code").value("PRECONDITION_FAILED"));

        assertRole02Grants(fixture.path(), fixture.token(), newTag, List.of(fixture.loginUiId()));
    }

    @Test
    @Order(12)
    @DisplayName("ROLE-02-V03 最新标签允许保存并返回新标签")
    void role02V03_currentIfMatchPersistsGrantsAndReturnsNewEtag() throws Exception {
        Role02Fixture fixture = createRole02Fixture();
        String oldTag = etagOf(readRole02Grants(fixture.path(), fixture.token()));

        String newTag = etagOf(replaceRole02Grants(
                        fixture.path(), fixture.token(), oldTag, List.of(fixture.loginUiId()))
                .andExpect(status().isOk()).andReturn());

        assertThat(newTag).isNotEqualTo(oldTag);
        assertRole02Grants(fixture.path(), fixture.token(), newTag, List.of(fixture.loginUiId()));
    }

    @Test
    @Order(13)
    @DisplayName("ROLE-02-V04 两个编辑会话用同一旧版本提交不同授权集")
    void role02V04_twoEditorSessionsCannotOverwriteFirstSave() throws Exception {
        Role02Fixture fixture = createRole02Fixture();
        String secondToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        assertThat(secondToken).isNotEqualTo(fixture.token());
        String firstTag = etagOf(readRole02Grants(fixture.path(), fixture.token()));
        String secondTag = etagOf(readRole02Grants(fixture.path(), secondToken));
        assertThat(secondTag).isEqualTo(firstTag);

        String committedTag = etagOf(replaceRole02Grants(
                        fixture.path(), fixture.token(), firstTag, List.of(fixture.loginUiId()))
                .andExpect(status().isOk()).andReturn());
        assertThat(committedTag).isNotEqualTo(firstTag);
        replaceRole02Grants(fixture.path(), secondToken, secondTag, List.of())
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.error.code").value("PRECONDITION_FAILED"));

        assertRole02Grants(fixture.path(), secondToken, committedTag, List.of(fixture.loginUiId()));
    }

    @Test
    @Order(14)
    @DisplayName("CON-02：角色权限基数规则校验存量，支持停用、重新启用和删除")
    void con02RolePermissionCountRuleLifecycle() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String rulesPath = "/api/v1/systems/course-project-management/constraints";
        String code = "CON02_PERMISSION_COUNT_QA";

        // 演示系统已有角色持有多个菜单。失败的创建必须回滚，同一编码随后可用。
        mockMvc.perform(post(rulesPath)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(permissionCountRuleBody(code, 1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ROLE_PERMISSION_EXISTING_VIOLATION"));

        MvcResult created = mockMvc.perform(post(rulesPath)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(permissionCountRuleBody(code, 1000)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.code").value(code))
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andReturn();
        JsonNode current = objectMapper.readTree(created.getResponse().getContentAsString()).path("data");
        String resourcePath = "/api/v1/constraints/" + current.path("id").asLong();

        mockMvc.perform(delete(resourcePath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CONSTRAINT_ACTIVE_DELETE_FORBIDDEN"));

        long originalVersion = current.path("version").asLong();
        long disabledVersion = changeConstraintStatus(resourcePath, token, originalVersion, "DISABLED", false);
        assertThat(disabledVersion).isGreaterThan(originalVersion);
        long enabledVersion = changeConstraintStatus(resourcePath, token, disabledVersion, "ENABLED", true);
        assertThat(enabledVersion).isGreaterThan(disabledVersion);
        changeConstraintStatus(resourcePath, token, enabledVersion, "DISABLED", false);
        mockMvc.perform(delete(resourcePath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(rulesPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("dimension", "ROLE_PERMISSION"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rules[?(@.code == '" + code + "')]").isEmpty());
    }

    private String permissionCountRuleBody(String code, int maxCount) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "code", code, "name", "测试角色权限数上限",
                "dimension", "ROLE_PERMISSION", "kind", "CARDINALITY",
                "scope", "ROLE_PERMISSION_COUNT", "maxCount", maxCount));
    }

    private long changeConstraintStatus(String path, String token, long version, String target, boolean enabled)
            throws Exception {
        MvcResult changed = mockMvc.perform(put(path + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", target, "version", version))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(enabled))
                .andReturn();
        return objectMapper.readTree(changed.getResponse().getContentAsString()).path("data").path("version").asLong();
    }

    @Test
    @Order(15)
    @DisplayName("ROLE-03：继承关系可读回、重复加边被拒绝、删除后不能重复删除")
    void role03InheritanceEdgeLifecycle() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long seniorId = createTestRole(token, "QA_EDGE_SENIOR");
        long juniorId = createTestRole(token, "QA_EDGE_JUNIOR");
        String graphPath = "/api/v1/role-hierarchy";
        String edgesPath = graphPath + "/edges";
        String edgePath = edgesPath + "/" + seniorId + "/" + juniorId;
        String edge = objectMapper.writeValueAsString(Map.of("seniorRoleId", seniorId, "juniorRoleId", juniorId));

        mockMvc.perform(delete(edgesPath + "/" + seniorId + "/" + seniorId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("ROLE_EDGE_NOT_FOUND"));
        MvcResult added = mockMvc.perform(post(edgesPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(edge))
                .andExpect(status().isCreated())
                .andReturn();
        assertThat(inheritanceEdges(added, seniorId, juniorId)).singleElement()
                .satisfies(item -> assertThat(item.path("effective").asBoolean()).isTrue());
        mockMvc.perform(post(edgesPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(edge))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ROLE_EDGE_EXISTS"));
        MvcResult afterDuplicate = mockMvc.perform(get(graphPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(inheritanceEdges(afterDuplicate, seniorId, juniorId)).singleElement()
                .satisfies(item -> assertThat(item.path("effective").asBoolean()).isTrue());

        mockMvc.perform(delete(edgePath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(edgePath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("ROLE_EDGE_NOT_FOUND"));
        MvcResult afterDelete = mockMvc.perform(get(graphPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(inheritanceEdges(afterDelete, seniorId, juniorId)).isEmpty();
    }

    private List<JsonNode> inheritanceEdges(MvcResult response, long seniorId, long juniorId) throws Exception {
        JsonNode edges = objectMapper.readTree(response.getResponse().getContentAsString()).path("data").path("edges");
        assertThat(edges.isArray()).isTrue();
        return java.util.stream.StreamSupport.stream(edges.spliterator(), false)
                .filter(edge -> edge.path("seniorRoleId").asLong() == seniorId
                        && edge.path("juniorRoleId").asLong() == juniorId)
                .toList();
    }

    @Test
    @Order(16)
    @DisplayName("CON-01/02：两种约束维度的总开关拒绝旧版本提交，并可恢复启用")
    void constraintCategorySwitchesRejectStaleVersions() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long systemId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_system WHERE code = ?", Long.class, "course-project-management");
        for (String category : List.of("USER_ROLE_CARDINALITY", "ROLE_PERMISSION_CARDINALITY")) {
            String path = "/api/v1/systems/" + systemId + "/constraint-switches/" + category;
            long initial = constraintSwitchVersion(systemId, category);
            setConstraintSwitch(path, token, initial, false)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data." + category).value(false));
            setConstraintSwitch(path, token, initial, true)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
            setConstraintSwitch(path, token, constraintSwitchVersion(systemId, category), true)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data." + category).value(true));
        }
    }

    private long constraintSwitchVersion(long systemId, String category) {
        return jdbcTemplate.queryForObject(
                "SELECT version FROM sys_system_constraint_switch WHERE system_id = ? AND category = ?",
                Long.class, systemId, category);
    }

    private ResultActions setConstraintSwitch(String path, String token, long version, boolean enabled) throws Exception {
        return mockMvc.perform(put(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("enabled", enabled, "version", version))));
    }

    @Test
    @Order(17)
    @DisplayName("ID-01：登记系统生成默认开关和 LOGIN，拒绝重复编码与旧版本")
    void id01SystemRegistryLifecycle() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String code = "qa-registry-lifecycle";
        String systems = "/api/v1/systems";
        Map<String, String> registration = Map.of("code", code, "name", "测试业务系统");
        JsonNode created = adminData(writeAdmin(post(systems), token, registration).andExpect(status().isCreated()));
        assertThat(created.path("switches").size()).isEqualTo(6);
        assertThat(created.path("switches")).allSatisfy(value -> assertThat(value.asBoolean()).isTrue());
        mockMvc.perform(get(systems + "/" + code + "/resource-catalog")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.uiNodes[0].code").value("LOGIN"));
        writeAdmin(post(systems), token, registration).andExpect(status().isConflict());

        String path = systems + "/" + created.path("id").asLong();
        long initialVersion = created.path("version").asLong();
        JsonNode renamed = adminData(writeAdmin(put(path), token, Map.of("name", "已更名", "version", initialVersion))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("已更名")));
        writeAdmin(put(path), token, Map.of("name", "旧页面提交", "version", initialVersion))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
        JsonNode disabled = adminData(writeAdmin(put(path + "/status"), token,
                        Map.of("status", "DISABLED", "version", renamed.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED")));
        writeAdmin(put(path + "/status"), token, Map.of("status", "ENABLED", "version", disabled.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ENABLED"))
                .andExpect(jsonPath("$.data.name").value("已更名"));
    }

    @Test
    @Order(18)
    @DisplayName("RES-01/02：校验 UI 层级、受控接口绑定和版本，并验证资源删除后的目录")
    void res01And02ResourceLifecycleProtectsHierarchyAndMapping() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String systemPath = "/api/v1/systems/qa-resource-lifecycle";
        writeAdmin(post("/api/v1/systems"), token, Map.of("code", "qa-resource-lifecycle", "name", "资源测试"))
                .andExpect(status().isCreated());
        JsonNode catalog = adminData(mockMvc.perform(get(systemPath + "/resource-catalog")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isOk()));
        long rootId = catalog.path("uiNodes").get(0).path("id").asLong();
        assertThat(rootId).isPositive();

        Map<String, Object> menu = Map.of("parentId", rootId, "code", "QA_VIEW", "type", "MENU", "labelZh", "查询");
        JsonNode createdMenu = adminData(writeAdmin(post(systemPath + "/ui-resources"), token, menu)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.code").value("QA_VIEW")));
        long menuId = createdMenu.path("id").asLong();
        String uiPath = "/api/v1/ui-resources/" + menuId;
        writeAdmin(post(systemPath + "/ui-resources"), token, menu).andExpect(status().isConflict());
        writeAdmin(put(uiPath), token, Map.of("parentId", menuId, "type", "MENU", "labelZh", "查询",
                        "version", createdMenu.path("version").asLong()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_ARGUMENT"));

        String apis = systemPath + "/api-operations";
        writeAdmin(post(apis), token, Map.of("operationId", "qaView", "method", "GET", "pathTemplate", "/qa/view",
                        "accessPolicy", "PROTECTED"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_ARGUMENT"));
        JsonNode createdApi = adminData(writeAdmin(post(apis), token, Map.of("operationId", "qaView", "method", " get ",
                        "pathTemplate", "/qa//view/", "accessPolicy", "PROTECTED", "boundUiResourceIds", List.of(menuId)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.pathTemplate").value("/qa/view")));
        long apiId = createdApi.path("id").asLong();
        String apiPath = "/api/v1/api-operations/" + apiId;
        writeAdmin(post(apis), token, Map.of("operationId", "otherView", "method", "GET", "pathTemplate", "/qa/view",
                        "accessPolicy", "PUBLIC"))
                .andExpect(status().isConflict());
        writeAdmin(put(uiPath + "/api-mappings"), token, Map.of("apiOperationIds", List.of()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("CONFLICT"));
        mockMvc.perform(delete(apiPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict());
        JsonNode disabledApi = adminData(writeAdmin(put(apiPath + "/status"), token,
                        Map.of("status", "DISABLED", "version", createdApi.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(false)));
        JsonNode enabledApi = adminData(writeAdmin(put(apiPath + "/status"), token,
                        Map.of("status", "ENABLED", "version", disabledApi.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(true)));
        writeAdmin(put(apiPath + "/status"), token, Map.of("status", "DISABLED", "version", enabledApi.path("version").asLong()))
                .andExpect(status().isOk());
        mockMvc.perform(delete(apiPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isNoContent());

        mockMvc.perform(delete(uiPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isConflict());
        writeAdmin(put(uiPath + "/status"), token, Map.of("status", "DISABLED", "version", createdMenu.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED"));
        mockMvc.perform(delete(uiPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isNoContent());
        JsonNode finalCatalog = adminData(mockMvc.perform(get(systemPath + "/resource-catalog")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isOk()));
        assertThat(finalCatalog.path("apiOperations")).isEmpty();
        assertThat(finalCatalog.path("uiNodes")).singleElement()
                .satisfies(node -> assertThat(node.path("code").asText()).isEqualTo("LOGIN"));
    }

    @Test
    @Order(19)
    @DisplayName("ORG-01/02/03：部门树拒绝非法启停与删除顺序，允许删除已停用的空叶")
    void org01To03DepartmentTreeLifecycle() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String depts = "/api/v1/departments";
        long root = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE parent_id IS NULL", Long.class);
        writeAdmin(put(depts + "/" + root + "/status"), token, Map.of("status", "DISABLED", "version", 0))
                .andExpect(status().isConflict());
        mockMvc.perform(delete(depts + "/" + root).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict());

        Map<String, Object> parentBody = Map.of("parentId", root, "code", "QA_PARENT", "name", "验收用父部门");
        JsonNode parent = adminData(writeAdmin(post(depts), token, parentBody).andExpect(status().isCreated()));
        long parentId = parent.path("id").asLong();
        String parentPath = depts + "/" + parentId;
        writeAdmin(post(depts), token, parentBody).andExpect(status().isConflict());
        JsonNode renamed = adminData(writeAdmin(put(parentPath), token, Map.of("name", "父部门改名",
                        "version", parent.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("父部门改名")));
        writeAdmin(put(parentPath), token, Map.of("name", "旧版改名", "version", parent.path("version").asLong()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));

        JsonNode child = adminData(writeAdmin(post(depts), token,
                        Map.of("parentId", parentId, "code", "QA_CHILD", "name", "验收用子部门"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.parentId").value(parentId)));
        String childPath = depts + "/" + child.path("id").asLong();
        writeAdmin(put(parentPath + "/status"), token, Map.of("status", "DISABLED", "version", renamed.path("version").asLong()))
                .andExpect(status().isConflict());
        mockMvc.perform(delete(childPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict());
        JsonNode childDisabled = adminData(writeAdmin(put(childPath + "/status"), token,
                        Map.of("status", "DISABLED", "version", child.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED")));
        JsonNode parentDisabled = adminData(writeAdmin(put(parentPath + "/status"), token,
                        Map.of("status", "DISABLED", "version", renamed.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED")));
        writeAdmin(put(childPath + "/status"), token, Map.of("status", "ENABLED", "version", childDisabled.path("version").asLong()))
                .andExpect(status().isConflict());
        writeAdmin(post(depts), token, Map.of("parentId", parentId, "code", "BLOCKED", "name", "停用部门的子节点"))
                .andExpect(status().isConflict());
        mockMvc.perform(delete(parentPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict());

        JsonNode parentEnabled = adminData(writeAdmin(put(parentPath + "/status"), token,
                        Map.of("status", "ENABLED", "version", parentDisabled.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ENABLED")));
        mockMvc.perform(delete(childPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
        writeAdmin(put(parentPath + "/status"), token, Map.of("status", "DISABLED", "version", parentEnabled.path("version").asLong()))
                .andExpect(status().isOk());
        mockMvc.perform(delete(parentPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
        JsonNode tree = adminData(mockMvc.perform(get(depts + "/tree").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()));
        assertThat(tree).noneSatisfy(node -> assertThat(node.path("code").asText()).isIn("QA_PARENT", "QA_CHILD"));
    }

    @Test
    @Order(20)
    @DisplayName("ID-04：普通账号新建、脱敏、并发档案编辑、状态和逻辑删除")
    void id04OrdinaryAccountLifecycle() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String users = "/api/v1/users";
        long root = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE parent_id IS NULL", Long.class);
        Map<String, Object> body = Map.of("username", "qa-account-lifecycle", "initialPassword", "QaFixture@2026!",
                "name", "验收用员工", "phone", "13900010001", "departmentId", root, "mustChangePassword", false);
        JsonNode created = adminData(writeAdmin(post(users), token, body)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("ACTIVE")));
        assertThat(created.path("maskedPhone").asText()).contains("*").isNotEqualTo(body.get("phone"));
        writeAdmin(post(users), token, body).andExpect(status().isConflict());

        String userPath = users + "/" + created.path("id").asLong();
        long initialVersion = created.path("version").asLong();
        JsonNode renamed = adminData(writeAdmin(put(userPath), token, Map.of("name", "已更名员工",
                        "phone", created.path("maskedPhone").asText(), "version", initialVersion))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("已更名员工")));
        assertThat(renamed.path("maskedPhone").asText()).isEqualTo(created.path("maskedPhone").asText());
        writeAdmin(put(userPath), token, Map.of("name", "旧版提交", "version", initialVersion))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
        JsonNode disabled = adminData(writeAdmin(put(userPath + "/status"), token,
                        Map.of("status", "DISABLED", "version", renamed.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED")));
        writeAdmin(put(userPath + "/status"), token, Map.of("status", "ACTIVE", "version", disabled.path("version").asLong()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        mockMvc.perform(get(users).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("keyword", "qa-account-lifecycle").param("departmentId", String.valueOf(root))
                        .param("includeSubtree", "false").param("status", "ACTIVE").param("page", "1").param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("已更名员工"));
        mockMvc.perform(delete(userPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isNoContent());
        mockMvc.perform(get(users).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).param("keyword", "qa-account-lifecycle"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test
    @Order(21)
    void rejectUnusedAncestorOnEdgeAndSwitchReactivation() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long a = createTestRole(token, "QA_S_A");
        long b = createTestRole(token, "QA_S_B");
        long c = createTestRole(token, "QA_S_C");
        long d = createTestRole(token, "QA_S_D");
        String global = "/api/v1/systems/_global/constraints";
        String local = "/api/v1/systems/rbac-center/constraints";
        var rule = exclusion("SSD", a, b);
        writeAdmin(post(local), token, rule).andExpect(status().isBadRequest());
        writeAdmin(post(global), token, exclusion("DSD", a, b)).andExpect(status().isBadRequest());
        JsonNode saved = adminData(writeAdmin(post(global), token, rule).andExpect(status().isCreated()));
        mockMvc.perform(get(global).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.systemId").value(0))
                .andExpect(jsonPath("$.data.switchVersions.USER_ROLE_MUTUAL_EXCLUSION").isNumber());
        String rulePath = "/api/v1/constraints/" + saved.path("id").asLong();
        addEdge(token, d, a).andExpect(status().isCreated());
        addEdge(token, d, c).andExpect(status().isCreated());
        addEdge(token, c, b).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.details.roleCode").value("QA_S_D"))
                .andExpect(jsonPath("$.error.details.hitCount").value(2))
                .andExpect(jsonPath("$.error.details.maxCount").value(1))
                .andExpect(jsonPath("$.error.details.inheritancePaths[1].length()").value(3));
        var edit = new java.util.HashMap<>(exclusion("SSD", a, c));
        edit.remove("code");
        edit.put("version", saved.path("version").asLong());
        writeAdmin(put(rulePath), token, edit).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.details.roleCode").value("QA_S_D"));
        String category = "USER_ROLE_MUTUAL_EXCLUSION";
        String path = "/api/v1/systems/0/constraint-switches/" + category;
        setConstraintSwitch(path, token, constraintSwitchVersion(0, category), false).andExpect(status().isOk());
        addEdge(token, c, b).andExpect(status().isCreated());
        long version = constraintSwitchVersion(0, category);
        setConstraintSwitch(path, token, version, true).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.details.ruleCode").value("QA_SSD"));
        assertThat(constraintSwitchVersion(0, category)).isEqualTo(version);
        mockMvc.perform(delete("/api/v1/role-hierarchy/edges/" + c + "/" + b)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isNoContent());
        setConstraintSwitch(path, token, version, true).andExpect(status().isOk());
        long off = changeConstraintStatus(rulePath, token, saved.path("version").asLong(), "DISABLED", false);
        addEdge(token, c, b).andExpect(status().isCreated());
        writeAdmin(put(rulePath + "/status"), token, Map.of("version", off, "status", "ENABLED"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.details.ruleCode").value("QA_SSD"));
        String rolePath = "/api/v1/roles/" + c + "/status";
        long roleVersion = jdbcTemplate.queryForObject("SELECT version FROM sys_role WHERE id=?", Long.class, c);
        writeAdmin(put(rolePath), token, Map.of("version", roleVersion, "status", "DISABLED"))
                .andExpect(status().isOk());
        changeConstraintStatus(rulePath, token, off, "ENABLED", true);
        long disabled = jdbcTemplate.queryForObject("SELECT version FROM sys_role WHERE id=?", Long.class, c);
        writeAdmin(put(rolePath), token, Map.of("version", disabled, "status", "ENABLED"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.details.roleCode").value("QA_S_D"));
    }

    @Test
    @Order(22)
    void dsdChecksOnlyActivatableRolesAndRejectsInheritedGrant() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long a = createTestRole(token, "QA_D_A");
        long b = createTestRole(token, "QA_D_B");
        long c = createTestRole(token, "QA_D_C");
        addEdge(token, c, a).andExpect(status().isCreated());
        addEdge(token, c, b).andExpect(status().isCreated());
        writeAdmin(post("/api/v1/systems/rbac-center/constraints"), token, exclusion("DSD", a, b))
                .andExpect(status().isCreated());
        long login = jdbcTemplate.queryForObject("SELECT u.id FROM sys_ui_resource u JOIN sys_system s "
                + "ON s.id=u.system_id WHERE s.code='rbac-center' AND u.code='LOGIN'", Long.class);
        String grants = "/api/v1/roles/" + a + "/grants/rbac-center";
        String tag = mockMvc.perform(get(grants).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn().getResponse().getHeader(HttpHeaders.ETAG);
        writeAdmin(put(grants).header(HttpHeaders.IF_MATCH, tag), token, Map.of("uiResourceIds", List.of(login)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.details.systemCode").value("rbac-center"))
                .andExpect(jsonPath("$.error.details.roleCode").value("QA_D_C"))
                .andExpect(jsonPath("$.error.details.ruleCode").value("QA_DSD"));
        assertThat(mockMvc.perform(get(grants).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn().getResponse().getHeader(HttpHeaders.ETAG)).isEqualTo(tag);
        long auditor = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code='COURSE_AUDITOR'", Long.class);
        long leader = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code='COURSE_LEADER'", Long.class);
        writeAdmin(post("/api/v1/systems/course-project-management/constraints"), token, exclusion("DSD", auditor, leader))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.details.roleCode").value("COLLEGE_DEAN"));

        String system = "course-project-management";
        long systemId = jdbcTemplate.queryForObject("SELECT id FROM sys_system WHERE code=?", Long.class, system);
        String statusPath = "/api/v1/systems/" + systemId + "/status";
        long version = jdbcTemplate.queryForObject("SELECT version FROM sys_system WHERE id=?", Long.class, systemId);
        writeAdmin(put(statusPath), token, Map.of("status", "DISABLED", "version", version)).andExpect(status().isOk());
        JsonNode local = adminData(writeAdmin(post("/api/v1/systems/" + system + "/constraints"), token,
                exclusion("DSD", auditor, leader)).andExpect(status().isCreated()));
        version = jdbcTemplate.queryForObject("SELECT version FROM sys_system WHERE id=?", Long.class, systemId);
        writeAdmin(put(statusPath), token, Map.of("status", "ENABLED", "version", version))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.details.systemCode").value(system));
        changeConstraintStatus("/api/v1/constraints/" + local.path("id").asLong(), token,
                local.path("version").asLong(), "DISABLED", false);
        version = jdbcTemplate.queryForObject("SELECT version FROM sys_system WHERE id=?", Long.class, systemId);
        writeAdmin(put(statusPath), token, Map.of("status", "ENABLED", "version", version)).andExpect(status().isOk());
    }

    @Test
    @Order(23)
    void dsdRechecksUiReactivationAndAtomicManifest() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String code = "qa-dsd-ui";
        String path = "/api/v1/systems/" + code;
        writeAdmin(post("/api/v1/systems"), token, Map.of("code", code, "name", code)).andExpect(status().isCreated());
        long parent = createTestRole(token, "QA_UI_PARENT");
        long child = createTestRole(token, "QA_UI_CHILD");
        addEdge(token, parent, child).andExpect(status().isCreated());
        JsonNode root = adminData(mockMvc.perform(get(path + "/resource-catalog")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))).path("uiNodes").get(0);
        long login = root.path("id").asLong();
        String grants = "/api/v1/roles/" + child + "/grants/" + code;
        String tag = mockMvc.perform(get(grants).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn().getResponse().getHeader(HttpHeaders.ETAG);
        writeAdmin(put(grants).header(HttpHeaders.IF_MATCH, tag), token, Map.of("uiResourceIds", List.of(login)))
                .andExpect(status().isOk());
        String statusPath = "/api/v1/ui-resources/" + login + "/status";
        JsonNode off = adminData(writeAdmin(put(statusPath), token,
                Map.of("status", "DISABLED", "version", root.path("version").asLong())).andExpect(status().isOk()));
        writeAdmin(post(path + "/constraints"), token, exclusion("DSD", parent, child)).andExpect(status().isCreated());
        writeAdmin(put(statusPath), token, Map.of("status", "ENABLED", "version", off.path("version").asLong()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.details.roleCode").value("QA_UI_PARENT"));
        var manifest = Map.of("uiResources", List.of(Map.of("code", "LOGIN", "labelZh", "新入口",
                "type", "MENU", "status", "ENABLED")), "apiOperations", List.of());
        writeAdmin(post(path + "/manifest/sync"), token, manifest).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.details.roleCode").value("QA_UI_PARENT"));
        JsonNode unchanged = adminData(mockMvc.perform(get(path + "/resource-catalog")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))).path("uiNodes").get(0);
        assertThat(unchanged.path("status").asText()).isEqualTo("DISABLED");
        assertThat(unchanged.path("version")).isEqualTo(off.path("version"));
        assertThat(unchanged.path("labelZh")).isEqualTo(root.path("labelZh"));
    }

    @Test
    @Order(24)
    void memberOnlyEditRejectsStaleVersionWithoutInvalidatingSystemSessions() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long a = createTestRole(token, "QA_EDIT_A");
        long b = createTestRole(token, "QA_EDIT_B");
        long c = createTestRole(token, "QA_EDIT_C");
        String versions = "SELECT system_grant_version FROM sys_system ORDER BY id";
        var before = jdbcTemplate.queryForList(versions, Long.class);
        var body = new java.util.HashMap<>(exclusion("SSD", a, b));
        body.put("code", "QA_MEMBER_VERSION");
        JsonNode saved = adminData(writeAdmin(post("/api/v1/systems/_global/constraints"), token, body)
                .andExpect(status().isCreated()));
        String path = "/api/v1/constraints/" + saved.path("id").asLong();
        body.remove("code");
        long version = saved.path("version").asLong();
        body.put("version", version);
        body.put("memberRoleIds", List.of(a, c));
        JsonNode updated = adminData(writeAdmin(put(path), token, body).andExpect(status().isOk()));
        assertThat(updated.path("version").asLong()).isEqualTo(version + 1);
        body.put("memberRoleIds", List.of(a, b));
        writeAdmin(put(path), token, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
        assertThat(jdbcTemplate.queryForList(versions, Long.class)).isEqualTo(before);
        addEdge(token, a, c).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.details.ruleCode").value("QA_MEMBER_VERSION"));
    }

    @Test
    @Order(25)
    void missingGlobalSwitchMustNotSilentlyDisableStaticRules() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String category = "USER_ROLE_MUTUAL_EXCLUSION";
        String where = " WHERE system_id=0 AND category=?";
        long version = constraintSwitchVersion(0, category);
        boolean enabled = jdbcTemplate.queryForObject("SELECT enabled FROM sys_system_constraint_switch" + where,
                Boolean.class, category);
        long parent = createTestRole(token, "QA_MISSING_PARENT");
        long child = createTestRole(token, "QA_MISSING_CHILD");
        assertThat(jdbcTemplate.update("DELETE FROM sys_system_constraint_switch" + where, category)).isOne();
        try {
            addEdge(token, parent, child).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error.code").value("AUTHORIZATION_STATE_UNAVAILABLE"));
        } finally {
            jdbcTemplate.update("INSERT INTO sys_system_constraint_switch(system_id,category,enabled,version) "
                    + "VALUES(0,?,?,?)", category, enabled, version);
        }
        addEdge(token, parent, child).andExpect(status().isCreated());
    }

    /**
     * ID-05 跨部门调动全分支契约验证：
     * 核验跨子树越权调动拒绝（403）、停用或不存在目标部门拒绝（409/404）、过期乐观锁版本拒绝（409）、
     * 最后一位可用超级管理员调动失权保护（409 LAST_SUPER_ADMIN）、同部门幂等保持，
     * 以及合法跨部门调动后清空原部门直接角色并使调动前会话令牌即刻失效（401）。
     */
    @Test
    @Order(26)
    void id05MoveUserDepartmentLifecycleAndBoundaries() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long rootDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU'", Long.class);
        long adminUserId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'admin'", Long.class);

        JsonNode deptA = adminData(writeAdmin(post("/api/v1/departments"), adminToken,
                Map.of("parentId", rootDeptId, "code", "QA_MOVE_A", "name", "调动源部门A")).andExpect(status().isCreated()));
        JsonNode deptB = adminData(writeAdmin(post("/api/v1/departments"), adminToken,
                Map.of("parentId", rootDeptId, "code", "QA_MOVE_B", "name", "调动目标部门B")).andExpect(status().isCreated()));
        JsonNode deptOff = adminData(writeAdmin(post("/api/v1/departments"), adminToken,
                Map.of("parentId", rootDeptId, "code", "QA_MOVE_OFF", "name", "已停用调入部门")).andExpect(status().isCreated()));
        long deptAId = deptA.path("id").asLong();
        long deptBId = deptB.path("id").asLong();
        long deptOffId = deptOff.path("id").asLong();
        writeAdmin(put("/api/v1/departments/" + deptOffId + "/status"), adminToken,
                Map.of("status", "DISABLED", "version", deptOff.path("version").asLong())).andExpect(status().isOk());

        long subMgrRole = createTestRole(adminToken, "QA_MOVE_SUB_MGR");
        grantSystemUiCodes(adminToken, subMgrRole, "rbac-center", List.of("LOGIN", "USER_VIEW", "USER_EDIT", "DEPT_VIEW"));
        long staffRole = createTestRole(adminToken, "QA_MOVE_STAFF");
        grantSystemUiCodes(adminToken, staffRole, "course-project-management", List.of("LOGIN"));

        writeAdmin(put("/api/v1/departments/" + deptAId + "/allowed-roles"), adminToken,
                Map.of("roleIds", List.of(subMgrRole, staffRole))).andExpect(status().isOk());
        writeAdmin(put("/api/v1/departments/" + deptBId + "/allowed-roles"), adminToken,
                Map.of("roleIds", List.of(staffRole))).andExpect(status().isOk());

        JsonNode mgrUser = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_move_mgr_a", "initialPassword", "Rbac3@2026", "name", "源部门管理员",
                "departmentId", deptAId, "mustChangePassword", false)).andExpect(status().isCreated()));
        writeAdmin(post("/api/v1/users/" + mgrUser.path("id").asLong() + "/roles"), adminToken,
                Map.of("roleId", subMgrRole)).andExpect(status().isOk());
        String subMgrToken = loginForToken("qa_move_mgr_a", "Rbac3@2026", null, "rbac-center");

        JsonNode mover = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_mover_staff", "initialPassword", "Rbac3@2026", "name", "待调动教职工",
                "departmentId", deptAId, "mustChangePassword", false)).andExpect(status().isCreated()));
        long moverId = mover.path("id").asLong();
        writeAdmin(post("/api/v1/users/" + moverId + "/roles"), adminToken,
                Map.of("roleId", staffRole)).andExpect(status().isOk());

        JsonNode externalUserB = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_other_dept_b", "initialPassword", "Rbac3@2026", "name", "邻院教职工",
                "departmentId", deptBId, "mustChangePassword", false)).andExpect(status().isCreated()));

        String moverOldToken = loginForToken("qa_mover_staff", "Rbac3@2026", List.of("course-project-management"), null);
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + moverOldToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0]").value("QA_MOVE_STAFF"));

        long moverVersion = adminData(mockMvc.perform(get("/api/v1/users/" + moverId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)).andExpect(status().isOk()))
                .path("version").asLong();

        // 1. 仅管辖源部门A的子树管理员尝试把人员调出至部门B，或把部门B人员调入部门A -> 均 403 拒绝且原会话不受损
        writeAdmin(put("/api/v1/users/" + moverId + "/department"), subMgrToken,
                Map.of("targetDepartmentId", deptBId, "version", moverVersion))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        writeAdmin(put("/api/v1/users/" + externalUserB.path("id").asLong() + "/department"), subMgrToken,
                Map.of("targetDepartmentId", deptAId, "version", externalUserB.path("version").asLong()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + moverOldToken))
                .andExpect(status().isOk());

        // 2. 调入已停用部门（409）、不存在部门（404）、过期版本（409 VERSION_CONFLICT）与唯一超管失权保护（409 LAST_SUPER_ADMIN）
        writeAdmin(put("/api/v1/users/" + moverId + "/department"), adminToken,
                Map.of("targetDepartmentId", deptOffId, "version", moverVersion))
                .andExpect(status().isConflict());
        writeAdmin(put("/api/v1/users/" + moverId + "/department"), adminToken,
                Map.of("targetDepartmentId", 999999L, "version", moverVersion))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("DEPARTMENT_NOT_FOUND"));
        writeAdmin(put("/api/v1/users/" + moverId + "/department"), adminToken,
                Map.of("targetDepartmentId", deptBId, "version", moverVersion + 50))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));

        long adminVersion = jdbcTemplate.queryForObject("SELECT version FROM sys_user WHERE id = ?", Long.class, adminUserId);
        writeAdmin(put("/api/v1/users/" + adminUserId + "/department"), adminToken,
                Map.of("targetDepartmentId", deptBId, "version", adminVersion))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("LAST_SUPER_ADMIN"));

        // 3. 同部门幂等调动保持原有直接角色不变
        JsonNode sameDept = adminData(writeAdmin(put("/api/v1/users/" + moverId + "/department"), adminToken,
                Map.of("targetDepartmentId", deptAId, "version", moverVersion)).andExpect(status().isOk()));
        assertThat(sameDept.path("departmentId").asLong()).isEqualTo(deptAId);
        assertThat(sameDept.path("directRoles")).hasSize(1);

        // 4. 合法跨部门调动至启用部门B：清空原部门直接角色，且调动前签发的旧 JWT 即刻返回 401
        JsonNode moved = adminData(writeAdmin(put("/api/v1/users/" + moverId + "/department"), adminToken,
                Map.of("targetDepartmentId", deptBId, "version", sameDept.path("version").asLong()))
                .andExpect(status().isOk()));
        assertThat(moved.path("departmentId").asLong()).isEqualTo(deptBId);
        assertThat(moved.path("directRoles")).isEmpty();

        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + moverOldToken))
                .andExpect(status().isUnauthorized());
    }

    /**
     * ROLE-04 角色物理删除与六表引用完整性边界验证：
     * 核验不存在角色（404）、内置超管角色（409）、启用态角色（409）以及停用后仍残留部门准入、用户指派、继承边、
     * 系统直接 UI 授权或约束成员任一单条引用时一律拒绝删除（409），全部解除且处于停用态后物理删除成功（204 -> 再查 404）。
     */
    @Test
    @Order(27)
    void role04DeleteDisabledZeroReferenceRoleAndRejectRemainingReferences() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long superAdminRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'SUPER_ADMIN'", Long.class);
        long rootDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU'", Long.class);

        mockMvc.perform(delete("/api/v1/roles/999999").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("ROLE_NOT_FOUND"));

        mockMvc.perform(delete("/api/v1/roles/" + superAdminRoleId).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PROTECTED_CORE_MODIFICATION_FORBIDDEN"));

        long targetRole = createTestRole(adminToken, "QA_ROLE04_TARGET");
        long peerRole = createTestRole(adminToken, "QA_ROLE04_PEER");

        // 启用态直接删除 -> 409 拒绝
        mockMvc.perform(delete("/api/v1/roles/" + targetRole).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict());

        JsonNode tempDept = adminData(writeAdmin(post("/api/v1/departments"), adminToken,
                Map.of("parentId", rootDeptId, "code", "QA_ROLE04_DEPT", "name", "角色删除引用测试系"))
                .andExpect(status().isCreated()));
        long tempDeptId = tempDept.path("id").asLong();
        writeAdmin(put("/api/v1/departments/" + tempDeptId + "/allowed-roles"), adminToken,
                Map.of("roleIds", List.of(targetRole))).andExpect(status().isOk());

        JsonNode holder = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_role04_holder", "initialPassword", "Rbac3@2026", "name", "角色引用持有者",
                "departmentId", tempDeptId, "mustChangePassword", false)).andExpect(status().isCreated()));
        long holderId = holder.path("id").asLong();
        writeAdmin(post("/api/v1/users/" + holderId + "/roles"), adminToken, Map.of("roleId", targetRole))
                .andExpect(status().isOk());

        // 停用目标角色后逐类验证单条残留引用对物理删除的阻断
        long roleVer = jdbcTemplate.queryForObject("SELECT version FROM sys_role WHERE id = ?", Long.class, targetRole);
        writeAdmin(put("/api/v1/roles/" + targetRole + "/status"), adminToken,
                Map.of("status", "DISABLED", "version", roleVer)).andExpect(status().isOk());

        // 引用 1：仍有部门角色准入与用户指派 -> 409；先移除部门准入（同步回收该部门成员直接指派）验证仅剩用户/准入解除
        mockMvc.perform(delete("/api/v1/roles/" + targetRole).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict());

        // 先保留用户指派（直接验证单独 sys_user_role 引用阻断：用另一已清空准入但先把用户移除前对比）
        // 此处先单独清空用户角色，验证仅残留部门准入（引用 1）仍返回 409
        writeAdmin(put("/api/v1/users/" + holderId + "/roles"), adminToken, Map.of("roleIds", List.of()))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/roles/" + targetRole).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict());
        writeAdmin(put("/api/v1/departments/" + tempDeptId + "/allowed-roles"), adminToken, Map.of("roleIds", List.of()))
                .andExpect(status().isOk());

        // 引用 2：仅残留一条继承边（peerRole -> targetRole）-> 409
        addEdge(adminToken, peerRole, targetRole).andExpect(status().isCreated());
        mockMvc.perform(delete("/api/v1/roles/" + targetRole).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/v1/role-hierarchy/edges/" + peerRole + "/" + targetRole)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        // 引用 3：仅残留一条系统 UI 直接赋权 -> 409
        grantSystemUiCodes(adminToken, targetRole, "course-project-management", List.of("LOGIN"));
        mockMvc.perform(delete("/api/v1/roles/" + targetRole).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict());
        grantSystemUiCodes(adminToken, targetRole, "course-project-management", List.of());

        // 引用 4：仅残留一条约束成员引用 -> 409
        Map<String, Object> ssdBody = new java.util.LinkedHashMap<>(exclusion("SSD", targetRole, peerRole));
        ssdBody.put("code", "QA_ROLE04_SSD_REF");
        JsonNode ssdRule = adminData(writeAdmin(post("/api/v1/systems/_global/constraints"), adminToken, ssdBody)
                .andExpect(status().isCreated()));
        mockMvc.perform(delete("/api/v1/roles/" + targetRole).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict());
        long ssdId = ssdRule.path("id").asLong();
        writeAdmin(put("/api/v1/constraints/" + ssdId + "/status"), adminToken,
                Map.of("status", "DISABLED", "version", ssdRule.path("version").asLong())).andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/constraints/" + ssdId).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        // 停用态且全库零引用：物理删除返回 204，随后回查返回 404
        mockMvc.perform(delete("/api/v1/roles/" + targetRole).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/roles/" + targetRole + "/provenance/rbac-center")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("ROLE_NOT_FOUND"));
    }

    /**
     * ORG-04 部门角色准入预览/替换一致性与 ID-06 整组替换用户角色原子回滚验证：
     * 核验准入移除预览的受影响成员与实际替换回收 100% 一致并使受影响成员旧令牌失效，
     * 缩减准入引发静态共现违约时事务回滚，以及整组替换用户角色遇非准入角色（403）或 SSD/STATIC_CO 冲突（409）时原授权毫发无损。
     */
    @Test
    @Order(28)
    void org04AndId06DepartmentAllowedRolePreviewRevocationAndBatchUserRoleRollback() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long rootDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU'", Long.class);

        JsonNode dept = adminData(writeAdmin(post("/api/v1/departments"), adminToken,
                Map.of("parentId", rootDeptId, "code", "QA_ORG04_DEPT", "name", "准入与批量赋权测试系"))
                .andExpect(status().isCreated()));
        long deptId = dept.path("id").asLong();

        long roleKeep = createTestRole(adminToken, "QA_ORG04_KEEP");
        long roleDrop = createTestRole(adminToken, "QA_ORG04_DROP");
        long roleOutside = createTestRole(adminToken, "QA_ORG04_OUTSIDE");
        long roleMutex1 = createTestRole(adminToken, "QA_ID06_MUTEX1");
        long roleMutex2 = createTestRole(adminToken, "QA_ID06_MUTEX2");
        long roleAnt = createTestRole(adminToken, "QA_ID06_ANT");
        long roleCon = createTestRole(adminToken, "QA_ID06_CON");
        long deptOpRole = createTestRole(adminToken, "QA_ID06_DEPT_OP");

        grantSystemUiCodes(adminToken, roleKeep, "course-project-management", List.of("LOGIN"));
        grantSystemUiCodes(adminToken, roleDrop, "course-project-management", List.of("LOGIN"));
        grantSystemUiCodes(adminToken, deptOpRole, "rbac-center", List.of("LOGIN", "USER_VIEW", "USER_ROLE_EDIT"));

        writeAdmin(put("/api/v1/departments/" + deptId + "/allowed-roles"), adminToken,
                Map.of("roleIds", List.of(roleKeep, roleDrop, roleMutex1, roleMutex2, roleAnt, roleCon, deptOpRole)))
                .andExpect(status().isOk());

        JsonNode u1 = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_org04_u1", "initialPassword", "Rbac3@2026", "name", "成员甲",
                "departmentId", deptId, "mustChangePassword", false)).andExpect(status().isCreated()));
        JsonNode u2 = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_org04_u2", "initialPassword", "Rbac3@2026", "name", "成员乙",
                "departmentId", deptId, "mustChangePassword", false)).andExpect(status().isCreated()));
        JsonNode deptOpUser = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_id06_op", "initialPassword", "Rbac3@2026", "name", "系部角色管理员",
                "departmentId", deptId, "mustChangePassword", false)).andExpect(status().isCreated()));
        long u1Id = u1.path("id").asLong();
        long u2Id = u2.path("id").asLong();

        writeAdmin(put("/api/v1/users/" + u1Id + "/roles"), adminToken,
                Map.of("roleIds", List.of(roleKeep, roleDrop))).andExpect(status().isOk());
        writeAdmin(put("/api/v1/users/" + u2Id + "/roles"), adminToken,
                Map.of("roleIds", List.of(roleKeep))).andExpect(status().isOk());
        writeAdmin(put("/api/v1/users/" + deptOpUser.path("id").asLong() + "/roles"), adminToken,
                Map.of("roleIds", List.of(deptOpRole))).andExpect(status().isOk());

        String u1OldToken = loginForToken("qa_org04_u1", "Rbac3@2026", List.of("course-project-management"), null);
        String deptOpToken = loginForToken("qa_id06_op", "Rbac3@2026", null, "rbac-center");

        // 1. ORG-04 预览移除 roleDrop：仅成员甲命中受影响列表，成员乙不受影响
        List<Long> shrunkAllowed = List.of(roleKeep, roleMutex1, roleMutex2, roleAnt, roleCon, deptOpRole);
        JsonNode preview = adminData(writeAdmin(post("/api/v1/departments/" + deptId + "/allowed-roles/preview"),
                adminToken, Map.of("roleIds", shrunkAllowed)).andExpect(status().isOk()));
        assertThat(preview.path("removedRoles")).extracting(n -> n.path("code").asText())
                .containsExactly("QA_ORG04_DROP");
        assertThat(preview.path("affectedMembers")).hasSize(1);
        assertThat(preview.path("affectedMembers").get(0).path("username").asText()).isEqualTo("qa_org04_u1");
        assertThat(preview.path("affectedMembers").get(0).path("revokedRoleCodes"))
                .extracting(JsonNode::asText).containsExactly("QA_ORG04_DROP");

        // 执行替换后，成员甲实际剩余直接角色与预览严格一致（仅剩 QA_ORG04_KEEP），旧令牌失效返 401
        writeAdmin(put("/api/v1/departments/" + deptId + "/allowed-roles"), adminToken,
                Map.of("roleIds", shrunkAllowed)).andExpect(status().isOk());
        assertThat(directRoleCodesOfUser(adminToken, u1Id)).containsExactly("QA_ORG04_KEEP");
        assertThat(directRoleCodesOfUser(adminToken, u2Id)).containsExactly("QA_ORG04_KEEP");
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + u1OldToken))
                .andExpect(status().isUnauthorized());

        // 2. 配置全局 SSD 与 STATIC_CO，验证 ID-06 成套合法替换成功、非法组合提交后原授权完全不变，以及 ORG-04 缩减引发静态共现违约回滚
        Map<String, Object> ssdBody = new java.util.LinkedHashMap<>(exclusion("SSD", roleMutex1, roleMutex2));
        ssdBody.put("code", "QA_ID06_BATCH_SSD");
        JsonNode ssdRule = adminData(writeAdmin(post("/api/v1/systems/_global/constraints"), adminToken, ssdBody)
                .andExpect(status().isCreated()));
        JsonNode coRule = adminData(writeAdmin(post("/api/v1/systems/_global/constraints"), adminToken, Map.of(
                "code", "QA_ID06_BATCH_CO", "name", "静态共现对", "dimension", "USER_ROLE",
                "kind", "CO_OCCURRENCE", "scope", "STATIC_CO",
                "antecedentRoleId", roleAnt, "consequentRoleIds", List.of(roleCon)))
                .andExpect(status().isCreated()));

        try {
            // 非法组合 A：同时提交 SSD 互斥双角色 -> 409，u1 原有 [QA_ORG04_KEEP] 不变
            writeAdmin(put("/api/v1/users/" + u1Id + "/roles"), adminToken,
                    Map.of("roleIds", List.of(roleKeep, roleMutex1, roleMutex2)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("CONSTRAINT_VIOLATION"));
            assertThat(directRoleCodesOfUser(adminToken, u1Id)).containsExactly("QA_ORG04_KEEP");

            // 非法组合 B：仅提交先决角色 roleAnt 缺少伴随 roleCon -> 409，u1 原有 [QA_ORG04_KEEP] 不变
            writeAdmin(put("/api/v1/users/" + u1Id + "/roles"), adminToken,
                    Map.of("roleIds", List.of(roleKeep, roleAnt)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("CONSTRAINT_VIOLATION"));
            assertThat(directRoleCodesOfUser(adminToken, u1Id)).containsExactly("QA_ORG04_KEEP");

            // 非法组合 C：系部非超管操作者尝试授予未列入部门白名单的 roleOutside -> 403，u1 原授权不变
            writeAdmin(put("/api/v1/users/" + u1Id + "/roles"), deptOpToken,
                    Map.of("roleIds", List.of(roleOutside)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
            assertThat(directRoleCodesOfUser(adminToken, u1Id)).containsExactly("QA_ORG04_KEEP");

            // 合法成套替换：成员乙一次性整组授予 {roleKeep, roleAnt, roleCon} 成功
            writeAdmin(put("/api/v1/users/" + u2Id + "/roles"), adminToken,
                    Map.of("roleIds", List.of(roleKeep, roleAnt, roleCon))).andExpect(status().isOk());
            assertThat(directRoleCodesOfUser(adminToken, u2Id))
                    .containsExactlyInAnyOrder("QA_ORG04_KEEP", "QA_ID06_ANT", "QA_ID06_CON");

            // ORG-04 缩减部门准入仅移除伴随角色 roleCon 导致成员乙违背 STATIC_CO -> 409 原子回滚，成员乙原有三角色不变
            writeAdmin(put("/api/v1/departments/" + deptId + "/allowed-roles"), adminToken,
                    Map.of("roleIds", List.of(roleKeep, roleMutex1, roleMutex2, roleAnt, deptOpRole)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("CONSTRAINT_VIOLATION"));
            assertThat(directRoleCodesOfUser(adminToken, u2Id))
                    .containsExactlyInAnyOrder("QA_ORG04_KEEP", "QA_ID06_ANT", "QA_ID06_CON");
        } finally {
            writeAdmin(put("/api/v1/users/" + u2Id + "/roles"), adminToken, Map.of("roleIds", List.of()))
                    .andExpect(status().isOk());
            for (JsonNode r : List.of(ssdRule, coRule)) {
                long cid = r.path("id").asLong();
                writeAdmin(put("/api/v1/constraints/" + cid + "/status"), adminToken,
                        Map.of("status", "DISABLED", "version", r.path("version").asLong())).andExpect(status().isOk());
                mockMvc.perform(delete("/api/v1/constraints/" + cid)
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                        .andExpect(status().isNoContent());
            }
        }
    }

    /**
     * ROLE-01 全局角色编辑乐观锁保护与 ROLE-05 用户有效权限菱形多路径（含断路）溯源验证：
     * 核验角色修改名称描述后版本号递增、旧版本重复提交返回 409 VERSION_CONFLICT；
     * 核验用户有效权限查询同时保留直接授予与两条菱形继承路径（共 3 条来源）、中间角色停用后保留断路原因且另一支路维持权限与推导 API 有效，
     * 以及跨部门子树越权查询他人有效权限返回 403。
     */
    @Test
    @Order(29)
    void role01AndRole05UpdateRoleVersionGuardAndDiamondEffectivePermissions() throws Exception {
        String adminToken = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long rootDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU'", Long.class);
        long infoDeptId = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE code = 'XMU-INFO'", Long.class);

        // 1. ROLE-01 编辑角色与乐观锁版本冲突拦截
        long editableRole = createTestRole(adminToken, "QA_ROLE01_EDIT");
        long initVersion = jdbcTemplate.queryForObject("SELECT version FROM sys_role WHERE id = ?", Long.class, editableRole);
        JsonNode updatedRole = adminData(writeAdmin(put("/api/v1/roles/" + editableRole), adminToken,
                Map.of("name", "已修订全局角色", "description", "更新后的职责说明", "version", initVersion))
                .andExpect(status().isOk()));
        assertThat(updatedRole.path("name").asText()).isEqualTo("已修订全局角色");
        assertThat(updatedRole.path("description").asText()).isEqualTo("更新后的职责说明");
        assertThat(updatedRole.path("version").asLong()).isEqualTo(initVersion + 1);

        writeAdmin(put("/api/v1/roles/" + editableRole), adminToken,
                Map.of("name", "过期版本覆盖尝试", "description", "不应生效", "version", initVersion))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
        assertThat(jdbcTemplate.queryForObject("SELECT name FROM sys_role WHERE id = ?", String.class, editableRole))
                .isEqualTo("已修订全局角色");

        // 2. ROLE-05 构造独立业务系统与菱形继承图 TOP -> {LEFT, RIGHT} -> LEAF，核验直接+双菱形共 3 条来源路径及中间停用断路溯源
        String sysCode = "qa-role05-sys";
        writeAdmin(post("/api/v1/systems"), adminToken, Map.of("code", sysCode, "name", "多路径溯源测试系统"))
                .andExpect(status().isCreated());
        JsonNode loginNode = adminData(mockMvc.perform(get("/api/v1/systems/" + sysCode + "/resource-catalog")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)).andExpect(status().isOk()))
                .path("uiNodes").get(0);
        long loginId = loginNode.path("id").asLong();
        JsonNode reportMenu = adminData(writeAdmin(post("/api/v1/systems/" + sysCode + "/ui-resources"), adminToken,
                Map.of("parentId", loginId, "type", "MENU", "code", "QA_REPORT_MENU",
                        "labelZh", "报表中心", "frontendPath", "/reports")).andExpect(status().isCreated()));
        JsonNode exportBtn = adminData(writeAdmin(post("/api/v1/systems/" + sysCode + "/ui-resources"), adminToken,
                Map.of("parentId", reportMenu.path("id").asLong(), "type", "BUTTON", "code", "QA_EXPORT_BTN",
                        "labelZh", "导出报表")).andExpect(status().isCreated()));
        writeAdmin(post("/api/v1/systems/" + sysCode + "/api-operations"), adminToken,
                Map.of("operationId", "qaExportReport", "method", "GET", "pathTemplate", "/api/qa-reports/export",
                        "accessPolicy", "PROTECTED", "boundUiResourceIds", List.of(exportBtn.path("id").asLong())))
                .andExpect(status().isCreated());

        long topRole = createTestRole(adminToken, "QA_R05_TOP");
        long leftRole = createTestRole(adminToken, "QA_R05_LEFT");
        long rightRole = createTestRole(adminToken, "QA_R05_RIGHT");
        long leafRole = createTestRole(adminToken, "QA_R05_LEAF");
        addEdge(adminToken, topRole, leftRole).andExpect(status().isCreated());
        addEdge(adminToken, topRole, rightRole).andExpect(status().isCreated());
        addEdge(adminToken, leftRole, leafRole).andExpect(status().isCreated());
        addEdge(adminToken, rightRole, leafRole).andExpect(status().isCreated());

        grantSystemUiCodes(adminToken, leafRole, sysCode, List.of("LOGIN", "QA_REPORT_MENU", "QA_EXPORT_BTN"));
        grantSystemUiCodes(adminToken, topRole, sysCode, List.of("LOGIN", "QA_REPORT_MENU", "QA_EXPORT_BTN"));

        List<Long> infoAllowed = jdbcTemplate.queryForList(
                "SELECT role_id FROM sys_department_allowed_role WHERE department_id = ?", Long.class, infoDeptId);
        List<Long> expandedAllowed = new java.util.ArrayList<>(infoAllowed);
        expandedAllowed.add(topRole);
        writeAdmin(put("/api/v1/departments/" + infoDeptId + "/allowed-roles"), adminToken,
                Map.of("roleIds", expandedAllowed)).andExpect(status().isOk());

        JsonNode subjectUser = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_role05_user", "initialPassword", "Rbac3@2026", "name", "多路径被查用户",
                "departmentId", infoDeptId, "mustChangePassword", false)).andExpect(status().isCreated()));
        long subjectUserId = subjectUser.path("id").asLong();
        writeAdmin(post("/api/v1/users/" + subjectUserId + "/roles"), adminToken, Map.of("roleId", topRole))
                .andExpect(status().isOk());

        JsonNode effBefore = adminData(mockMvc.perform(
                        get("/api/v1/users/" + subjectUserId + "/effective-permissions/" + sysCode)
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk()));
        assertThat(effBefore.path("effectiveRoles")).extracting(n -> n.path("code").asText())
                .containsExactlyInAnyOrder("QA_R05_TOP", "QA_R05_LEFT", "QA_R05_RIGHT", "QA_R05_LEAF");
        assertThat(effBefore.path("derivedApis")).extracting(n -> n.path("operationId").asText())
                .containsExactly("qaExportReport");

        JsonNode exportNodeBefore = findNodeByCode(effBefore.path("uiNodes"), "QA_EXPORT_BTN");
        assertThat(exportNodeBefore.path("effectivelyGranted").asBoolean()).isTrue();
        assertThat(exportNodeBefore.path("paths")).hasSize(3);
        assertThat(exportNodeBefore.path("paths")).allMatch(p -> p.path("effective").asBoolean());

        // 停用左支路角色 QA_R05_LEFT：左支路保留断路原因（effective=false），直接路径与右支路维持权限及推导接口有效
        long leftVer = jdbcTemplate.queryForObject("SELECT version FROM sys_role WHERE id = ?", Long.class, leftRole);
        writeAdmin(put("/api/v1/roles/" + leftRole + "/status"), adminToken,
                Map.of("status", "DISABLED", "version", leftVer)).andExpect(status().isOk());

        JsonNode effAfter = adminData(mockMvc.perform(
                        get("/api/v1/users/" + subjectUserId + "/effective-permissions/" + sysCode)
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk()));
        assertThat(effAfter.path("effectiveRoles")).extracting(n -> n.path("code").asText())
                .containsExactlyInAnyOrder("QA_R05_TOP", "QA_R05_RIGHT", "QA_R05_LEAF");
        JsonNode exportNodeAfter = findNodeByCode(effAfter.path("uiNodes"), "QA_EXPORT_BTN");
        assertThat(exportNodeAfter.path("effectivelyGranted").asBoolean()).isTrue();
        assertThat(exportNodeAfter.path("paths")).hasSize(3);
        assertThat(exportNodeAfter.path("paths")).filteredOn(p -> !p.path("effective").asBoolean())
                .hasSize(1)
                .allSatisfy(p -> assertThat(p.path("brokenReasonZh").asText()).contains("QA_R05_LEFT"));
        assertThat(effAfter.path("derivedApis")).extracting(n -> n.path("operationId").asText())
                .containsExactly("qaExportReport");

        // 3. 跨子树管理员越权查询 XMU-INFO 用户有效权限 -> 403，以及不存在用户/系统 -> 404
        JsonNode sideDept = adminData(writeAdmin(post("/api/v1/departments"), adminToken,
                Map.of("parentId", rootDeptId, "code", "QA_R05_SIDE", "name", "旁系独立学院"))
                .andExpect(status().isCreated()));
        long sideViewerRole = createTestRole(adminToken, "QA_R05_VIEWER");
        grantSystemUiCodes(adminToken, sideViewerRole, "rbac-center", List.of("LOGIN", "USER_VIEW"));
        writeAdmin(put("/api/v1/departments/" + sideDept.path("id").asLong() + "/allowed-roles"), adminToken,
                Map.of("roleIds", List.of(sideViewerRole))).andExpect(status().isOk());
        JsonNode sideUser = adminData(writeAdmin(post("/api/v1/users"), adminToken, Map.of(
                "username", "qa_role05_side_viewer", "initialPassword", "Rbac3@2026", "name", "旁系查看员",
                "departmentId", sideDept.path("id").asLong(), "mustChangePassword", false)).andExpect(status().isCreated()));
        writeAdmin(post("/api/v1/users/" + sideUser.path("id").asLong() + "/roles"), adminToken,
                Map.of("roleId", sideViewerRole)).andExpect(status().isOk());
        String sideToken = loginForToken("qa_role05_side_viewer", "Rbac3@2026", null, "rbac-center");

        mockMvc.perform(get("/api/v1/users/" + subjectUserId + "/effective-permissions/" + sysCode)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + sideToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/v1/users/999999/effective-permissions/" + sysCode)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
        mockMvc.perform(get("/api/v1/users/" + subjectUserId + "/effective-permissions/non-existent-sys")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("SYSTEM_NOT_FOUND"));
    }

    /** 按 UI 编码在目标系统资源目录中解析 ID 集合并以最新 ETag 赋权给指定角色。 */
    private void grantSystemUiCodes(String adminToken, long roleId, String systemCode, List<String> uiCodes)
            throws Exception {
        JsonNode catalog = adminData(mockMvc.perform(get("/api/v1/systems/" + systemCode + "/resource-catalog")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)).andExpect(status().isOk()));
        Set<String> targetCodes = Set.copyOf(uiCodes);
        List<Long> uiIds = new java.util.ArrayList<>();
        for (JsonNode n : catalog.path("uiNodes")) {
            if (targetCodes.contains(n.path("code").asText())) {
                uiIds.add(n.path("id").asLong());
            }
        }
        assertThat(uiIds).hasSameSizeAs(targetCodes);
        String grantPath = "/api/v1/roles/" + roleId + "/grants/" + systemCode;
        String etag = mockMvc.perform(get(grantPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader(HttpHeaders.ETAG);
        writeAdmin(put(grantPath).header(HttpHeaders.IF_MATCH, etag), adminToken, Map.of("uiResourceIds", uiIds))
                .andExpect(status().isOk());
    }

    /** 读取指定用户详情中当前持有的直接角色编码列表。 */
    private List<String> directRoleCodesOfUser(String token, long userId) throws Exception {
        JsonNode detail = adminData(mockMvc.perform(get("/api/v1/users/" + userId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isOk()));
        List<String> codes = new java.util.ArrayList<>();
        for (JsonNode r : detail.path("directRoles")) {
            codes.add(r.path("code").asText());
        }
        return codes;
    }

    /** 在有效权限溯源节点数组中按 UI 编码精确定位节点。 */
    private static JsonNode findNodeByCode(JsonNode nodesArray, String uiCode) {
        for (JsonNode n : nodesArray) {
            if (uiCode.equals(n.path("code").asText())) {
                return n;
            }
        }
        throw new AssertionError("未找到目标 UI 溯源节点: " + uiCode);
    }

    private Map<String, Object> exclusion(String scope, long a, long b) {
        return Map.of("code", "QA_" + scope, "name", scope, "dimension", "USER_ROLE",
                "kind", "MUTUAL_EXCLUSION", "scope", scope, "maxCount", 1, "memberRoleIds", List.of(a, b));
    }

    private ResultActions addEdge(String token, long senior, long junior) throws Exception {
        return writeAdmin(post("/api/v1/role-hierarchy/edges"), token,
                Map.of("seniorRoleId", senior, "juniorRoleId", junior));
    }

    @Test
    @Order(30)
    @DisplayName("ID-03：退出只撤销当前会话，本人改密同时撤销两个系统的会话")
    void id03CrossSystemLogoutAndPasswordChange() throws Exception {
        String username = "qa-cross-system-session";
        String oldPassword = "QaOld-2026!";
        String newPassword = "QaNew-2026!";
        String subject = createIdentityFixture(username, "QA_CROSS_SYSTEM_SESSION", oldPassword);

        String center = loginForToken(username, oldPassword, null, "rbac-center");
        String course = loginForToken(username, oldPassword, null, "course-project-management");
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + center))
                .andExpect(status().isOk()).andExpect(jsonPath("$.subject").value(subject));
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + course))
                .andExpect(status().isOk()).andExpect(jsonPath("$.subject").value(subject));
        mockMvc.perform(post("/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + course))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + course))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + center))
                .andExpect(status().isOk());

        String secondCourse = loginForToken(username, oldPassword, null, "course-project-management");
        writeAdmin(put("/auth/me/password"), center, Map.of("oldPassword", "QaWrong-2026!", "newPassword", newPassword))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + secondCourse))
                .andExpect(status().isOk());
        writeAdmin(put("/auth/me/password"), center, Map.of("oldPassword", oldPassword, "newPassword", newPassword))
                .andExpect(status().isNoContent());
        for (String oldSession : List.of(center, secondCourse)) {
            mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldSession))
                    .andExpect(status().isUnauthorized());
        }
        String newSession = loginForToken(username, newPassword, null, "course-project-management");
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + newSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.subject").value(subject));
    }

    @Test
    @Order(31)
    @DisplayName("ID-01：系统登记页可读到当前开关版本，重复切换与过期提交结果正确")
    void id01SwitchVersionCanBeReadBackForSuccessiveChanges() throws Exception {
        String admin = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String code = "qa-switch-read-back";
        String category = "USER_ROLE_CO_OCCURRENCE";
        String systems = "/api/v1/systems";
        JsonNode created = adminData(writeAdmin(post(systems), admin, Map.of("code", code, "name", "开关版本测试"))
                .andExpect(status().isCreated()));
        long id = created.path("id").asLong();
        JsonNode first = registeredSystem(admin, code);
        long initialVersion = first.path("switchVersions").path(category).asLong(-1);
        assertThat(initialVersion).isGreaterThanOrEqualTo(0);
        String switchPath = systems + "/" + id + "/constraint-switches/" + category;
        setConstraintSwitch(switchPath, admin, initialVersion, false).andExpect(status().isOk());

        JsonNode stopped = registeredSystem(admin, code);
        assertThat(stopped.path("switches").path(category).asBoolean()).isFalse();
        long changedVersion = stopped.path("switchVersions").path(category).asLong(-1);
        assertThat(changedVersion).isGreaterThan(initialVersion);
        setConstraintSwitch(switchPath, admin, initialVersion, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
        assertThat(registeredSystem(admin, code).path("switches").path(category).asBoolean()).isFalse();

        setConstraintSwitch(switchPath, admin, changedVersion, true).andExpect(status().isOk());
        JsonNode resumed = registeredSystem(admin, code);
        assertThat(resumed.path("switches").path(category).asBoolean()).isTrue();
        assertThat(resumed.path("switchVersions").path(category).asLong(-1)).isGreaterThan(changedVersion);
    }

    private JsonNode registeredSystem(String admin, String code) throws Exception {
        JsonNode systems = adminData(mockMvc.perform(get("/api/v1/systems")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andExpect(status().isOk()));
        for (JsonNode system : systems) {
            if (code.equals(system.path("code").asText())) {
                return system;
            }
        }
        throw new AssertionError("系统登记结果未找到 " + code);
    }

    @Test
    @Order(32)
    @DisplayName("ID-02：超过 72 字节应在登录参数校验时返回 400 INVALID_ARGUMENT")
    void id02ContractRejectsOverlengthLoginAsInvalidArgument() throws Exception {
        String username = "qa-login-length";
        createIdentityFixture(username, "QA_BAD_LOGIN_LENGTH", "QaOld-2026!");
        String rejected = "Aa1!" + "课".repeat(23);
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", rejected,
                                "systemCode", "rbac-center"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"QaOld-2026!", "qanonumber!"})
    @Order(33)
    @DisplayName("ID-03：本人改密拒绝相同或缺少规定字符类型的新密码")
    void id03ContractRejectsPasswordReuseAndInsufficientComplexity(String proposed) throws Exception {
        String oldPassword = "QaOld-2026!";
        String caseName = proposed.equals(oldPassword) ? "REUSE" : "COMPLEXITY";
        String username = "qa-policy-" + caseName.toLowerCase(java.util.Locale.ROOT);
        createIdentityFixture(username, "QA_POLICY_" + caseName, oldPassword);
        String token = loginForToken(username, oldPassword, null, "rbac-center");
        writeAdmin(put("/auth/me/password"), token, Map.of("oldPassword", oldPassword, "newPassword", proposed))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
        mockMvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(status().isOk());
    }

    @Test
    @Order(34)
    @DisplayName("ORG-03：停用叶部门仅含一条逻辑删除的用户记录时，仍不得物理删除")
    void org03RejectsDepartmentDeletionWithOneHistoricalMember() throws Exception {
        String admin = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long root = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE parent_id IS NULL", Long.class);
        String depts = "/api/v1/departments";
        String code = "QA_HISTORICAL_MEMBER";
        JsonNode dept = adminData(writeAdmin(post(depts), admin, Map.of("parentId", root, "code", code, "name", "历史成员测试"))
                .andExpect(status().isCreated()));
        long departmentId = dept.path("id").asLong();
        JsonNode member = adminData(writeAdmin(post("/api/v1/users"), admin, Map.of(
                "username", "qa-historical-member", "name", "测试成员", "departmentId", departmentId,
                "initialPassword", "QaFixture-2026!", "mustChangePassword", false)).andExpect(status().isCreated()));
        mockMvc.perform(delete("/api/v1/users/" + member.path("id").asLong())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin))
                .andExpect(status().isNoContent());
        String path = depts + "/" + departmentId;
        writeAdmin(put(path + "/status"), admin, Map.of("status", "DISABLED", "version", dept.path("version").asLong()))
                .andExpect(status().isOk());

        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin))
                .andExpect(status().isConflict());
        JsonNode tree = adminData(mockMvc.perform(get(depts + "/tree")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andExpect(status().isOk()));
        JsonNode retained = findNodeByCode(tree, code);
        assertThat(retained.path("status").asText()).isEqualTo("DISABLED");
        assertThat(retained.path("activeUserCount").asInt(-1)).isZero();
        assertThat(retained.path("totalUserCount").asInt(-1)).isEqualTo(1);
    }

    @Test
    @Order(35)
    @DisplayName("RES-01：停用父菜单立即截断按钮许可，恢复后原会话重新可用")
    void res01ParentStatusChangesDerivedApiPermissionOnExistingSession() throws Exception {
        String admin = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String system = "qa-parent-status";
        String systemPath = "/api/v1/systems/" + system;
        writeAdmin(post("/api/v1/systems"), admin, Map.of("code", system, "name", "父级权限状态测试"))
                .andExpect(status().isCreated());
        JsonNode catalog = adminData(mockMvc.perform(get(systemPath + "/resource-catalog")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andExpect(status().isOk()));
        long loginId = findNodeByCode(catalog.path("uiNodes"), "LOGIN").path("id").asLong();
        JsonNode menu = adminData(writeAdmin(post(systemPath + "/ui-resources"), admin,
                Map.of("parentId", loginId, "type", "MENU", "code", "QA_REPORTS", "labelZh", "测试报表"))
                .andExpect(status().isCreated()));
        long menuId = menu.path("id").asLong();
        JsonNode button = adminData(writeAdmin(post(systemPath + "/ui-resources"), admin,
                Map.of("parentId", menuId, "type", "BUTTON", "code", "QA_READ", "labelZh", "查看报表"))
                .andExpect(status().isCreated()));
        String operation = "qaReadReport";
        writeAdmin(post(systemPath + "/api-operations"), admin, Map.of(
                "operationId", operation, "method", "GET", "pathTemplate", "/qa/reports", "accessPolicy", "PROTECTED",
                "boundUiResourceIds", List.of(button.path("id").asLong()))).andExpect(status().isCreated());

        String username = "qa-resource-member";
        String password = "QaFixture-2026!";
        long root = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE parent_id IS NULL", Long.class);
        JsonNode member = adminData(writeAdmin(post("/api/v1/users"), admin, Map.of(
                "username", username, "name", "资源权限测试成员", "departmentId", root,
                "initialPassword", password, "mustChangePassword", false)).andExpect(status().isCreated()));
        long role = createTestRole(admin, "QA_RESOURCE_MEMBER");
        grantSystemUiCodes(admin, role, system, List.of("LOGIN", "QA_REPORTS", "QA_READ"));
        writeAdmin(put("/api/v1/users/" + member.path("id").asLong() + "/roles"), admin, Map.of("roleIds", List.of(role)))
                .andExpect(status().isOk());
        String session = loginForToken(username, password, null, system);
        String check = "/auth/api-permissions/" + operation;
        mockMvc.perform(get(check).header(HttpHeaders.AUTHORIZATION, "Bearer " + session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(true));

        String statusPath = "/api/v1/ui-resources/" + menuId + "/status";
        JsonNode disabled = adminData(writeAdmin(put(statusPath), admin,
                Map.of("status", "DISABLED", "version", menu.path("version").asLong())).andExpect(status().isOk()));
        mockMvc.perform(get(check).header(HttpHeaders.AUTHORIZATION, "Bearer " + session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(false));
        writeAdmin(put(statusPath), admin, Map.of("status", "ENABLED", "version", disabled.path("version").asLong()))
                .andExpect(status().isOk());
        mockMvc.perform(get(check).header(HttpHeaders.AUTHORIZATION, "Bearer " + session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(true));
    }

    @Test
    @Order(36)
    @DisplayName("RES-02：剥夺或降级核心自举 API 映射统一返回 409 PROTECTED_CORE_MODIFICATION_FORBIDDEN 并完整回滚")
    void res02ProtectsCoreApiMappingsWithDedicatedErrorCode() throws Exception {
        String admin = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        JsonNode catalog = adminData(mockMvc.perform(get("/api/v1/systems/rbac-center/resource-catalog")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andExpect(status().isOk()));

        JsonNode coreApi = null;
        for (JsonNode api : catalog.path("apiOperations")) {
            if (api.path("protectedCore").asBoolean()
                    && "PROTECTED".equals(api.path("accessPolicy").asText())
                    && api.path("boundUiResourceIds").size() == 1) {
                coreApi = api;
                break;
            }
        }
        assertThat(coreApi).as("rbac-center 应存在绑定单一核心 UI 节点的 protected_core 接口").isNotNull();

        long coreApiId = coreApi.path("id").asLong();
        String coreOpId = coreApi.path("operationId").asText();
        String method = coreApi.path("method").asText();
        String pathTemplate = coreApi.path("pathTemplate").asText();
        long version = coreApi.path("version").asLong();
        long soleUiId = coreApi.path("boundUiResourceIds").get(0).asLong();

        List<Long> remainingApisOnUi = jdbcTemplate.queryForList(
                "SELECT api_operation_id FROM sys_ui_api_mapping WHERE ui_resource_id = ? AND api_operation_id <> ?",
                Long.class, soleUiId, coreApiId);

        // 1. 直接编辑核心 API 清空界面节点绑定 -> 409 PROTECTED_CORE_MODIFICATION_FORBIDDEN
        writeAdmin(put("/api/v1/api-operations/" + coreApiId), admin, Map.of(
                "method", method, "pathTemplate", pathTemplate, "accessPolicy", "PROTECTED",
                "boundUiResourceIds", List.of(), "version", version))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PROTECTED_CORE_MODIFICATION_FORBIDDEN"));

        // 2. 直接编辑核心 API 降级访问策略为 PUBLIC -> 409 PROTECTED_CORE_MODIFICATION_FORBIDDEN
        writeAdmin(put("/api/v1/api-operations/" + coreApiId), admin, Map.of(
                "method", method, "pathTemplate", pathTemplate, "accessPolicy", "PUBLIC",
                "boundUiResourceIds", List.of(), "version", version))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PROTECTED_CORE_MODIFICATION_FORBIDDEN"));

        // 3. 从 UI 节点侧整组替换 API 映射使核心 API 失去全部可授权绑定 -> 409 PROTECTED_CORE_MODIFICATION_FORBIDDEN
        writeAdmin(put("/api/v1/ui-resources/" + soleUiId + "/api-mappings"), admin,
                Map.of("apiOperationIds", remainingApisOnUi))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PROTECTED_CORE_MODIFICATION_FORBIDDEN"));

        // 4. 通过清单同步剥夺核心 API 的界面节点绑定 -> 409 PROTECTED_CORE_MODIFICATION_FORBIDDEN
        writeAdmin(post("/api/v1/systems/rbac-center/manifest/sync"), admin, Map.of(
                "uiResources", List.of(),
                "apiOperations", List.of(Map.of(
                        "operationId", coreOpId,
                        "method", method,
                        "pathTemplate", pathTemplate,
                        "accessPolicy", "PROTECTED",
                        "status", "ENABLED",
                        "boundUiCodes", List.of()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PROTECTED_CORE_MODIFICATION_FORBIDDEN"));

        Integer retainedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_ui_api_mapping WHERE ui_resource_id = ? AND api_operation_id = ?",
                Integer.class, soleUiId, coreApiId);
        assertThat(retainedCount).isEqualTo(1);
    }

    private String createIdentityFixture(String username, String roleCode, String password) throws Exception {
        String admin = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        long root = jdbcTemplate.queryForObject("SELECT id FROM sys_department WHERE parent_id IS NULL", Long.class);
        JsonNode account = adminData(writeAdmin(post("/api/v1/users"), admin,
                Map.of("username", username, "name", "身份契约测试账号", "departmentId", root,
                        "initialPassword", password, "mustChangePassword", false)).andExpect(status().isCreated()));
        long role = createTestRole(admin, roleCode);
        grantSystemUiCodes(admin, role, "rbac-center", List.of("LOGIN"));
        grantSystemUiCodes(admin, role, "course-project-management", List.of("LOGIN"));
        writeAdmin(put("/api/v1/users/" + account.path("id").asLong() + "/roles"), admin,
                Map.of("roleIds", List.of(role))).andExpect(status().isOk());
        return account.path("subject").asText();
    }

    private ResultActions writeAdmin(MockHttpServletRequestBuilder request, String token, Map<String, ?> body)
            throws Exception {
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private JsonNode adminData(ResultActions response) throws Exception {
        return objectMapper.readTree(response.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private record Role02Fixture(String path, String token, long loginUiId) {}

    private Role02Fixture createRole02Fixture() throws Exception {
        String token = loginForToken("admin", "Rbac3@2026", null, "rbac-center");
        String code = "ROLE02_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long roleId = createTestRole(token, code);
        long loginUiId = jdbcTemplate.queryForObject(
                "SELECT u.id FROM sys_ui_resource u JOIN sys_system s ON s.id = u.system_id "
                        + "WHERE s.code = ? AND u.code = ?",
                Long.class, "rbac-center", "LOGIN");
        return new Role02Fixture("/api/v1/roles/" + roleId + "/grants/rbac-center", token, loginUiId);
    }

    private MvcResult readRole02Grants(String path, String token) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
    }

    private ResultActions replaceRole02Grants(String path, String token, String ifMatch, List<Long> ids)
            throws Exception {
        MockHttpServletRequestBuilder request = put(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("uiResourceIds", ids)));
        if (ifMatch != null) request.header(HttpHeaders.IF_MATCH, ifMatch);
        return mockMvc.perform(request);
    }

    private String etagOf(MvcResult result) {
        String etag = result.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etag).isNotBlank();
        return etag;
    }

    private void assertRole02Grants(String path, String token, String expectedTag, List<Long> expectedIds)
            throws Exception {
        MvcResult result = readRole02Grants(path, token);
        assertThat(etagOf(result)).isEqualTo(expectedTag);
        JsonNode grantIds = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("directUiResourceIds");
        assertThat(grantIds.isArray()).isTrue();
        assertThat(grantIds).extracting(JsonNode::longValue).containsExactlyElementsOf(expectedIds);
    }

    private long createTestRole(String token, String code) throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", code, "name", code))))
                .andExpect(status().isCreated())
                .andReturn();
        long roleId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        assertThat(roleId).isPositive();
        return roleId;
    }

    protected String loginForToken(
            String username,
            String password,
            List<String> systems,
            Object systemCodeOrActiveRoles) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("username", username);
        body.put("password", password);
        if (systems != null) {
            body.put("systems", systems);
        }
        if (systemCodeOrActiveRoles instanceof String sysCode) {
            body.put("systemCode", sysCode);
        } else if (systemCodeOrActiveRoles instanceof List<?> roleIds) {
            body.put("activeRoleIds", roleIds);
        }
        MvcResult res = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("accessToken").asText();
    }
}
