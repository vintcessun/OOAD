package com.xmu.rbac3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.shared.TestInfraInitializer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 细粒度三级并发控制（L1 乐观锁 / L2 行级悲观锁 / L3 作用域条件协调锁）与写偏序（Write Skew）防护集成测试。
 *
 * <p>严格覆盖七类真实双线程并发竞态场景（对齐 {@code NFR-02} 与 {@code database-rbac3-final.adoc} 第 8 章）：
 * <ol>
 *   <li>反向全局角色继承边并发添加（L3 串行化防有向环）；</li>
 *   <li>不同普通用户并发独立角色赋权（共享协调行并获取各自 L2 用户行锁，双成功且不推进 {@code sys_grant_version} L3 锁）；</li>
 *   <li>{@code ROLE_HOLDER_COUNT}（{@code maxCount=1}）最后 1 个名额跨两用户并发争抢（L2 用户行锁 + 升序 L2 目标角色行锁防超额写偏序）；</li>
 *   <li>同一用户并发指派两条 {@code SSD} 静态互斥角色（L2 用户行锁防互斥绕过）；</li>
 *   <li>同一用户并发“指派前件角色 + 撤销后件角色”触发 {@code STATIC_CO} 静态共生写偏序（L2 用户行锁保证绝不落入单独持有前件的非法态）；</li>
 *   <li>全系统仅存两位有效 {@code SUPER_ADMIN} 时跨不同用户行并发撤销彼此超管角色（条件触发 {@code L3 -> L2(user)} 锁 + {@code @PreserveOperableSuperAdmin} 防超管归零）；</li>
 *   <li>两个不同角色并发争抢命中 {@code PERMISSION_ROLE_COUNT}（{@code maxCount=1}）的最后 1 个 UI 权限席位（条件触发 {@code L3 -> L2(role)} 锁防跨角色基数超限）。</li>
 * </ol>
 */
@SpringBootTest(properties = {
    "app.backend-strategy=ddd",
    "spring.data.redis.database=7",
    "spring.datasource.url=jdbc:h2:mem:rbac3_concurrency;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
@ContextConfiguration(initializers = TestInfraInitializer.class)
class ConcurrencyWriteSkewTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private record RaceHttpOutcome(int status, String body) {
    }

    @Test
    void concurrentOppositeInheritanceEdges_strictlyOneSucceedsAndOneFailsWithRoleCycle() throws Exception {
        String adminToken = login("admin", "Rbac3@2026");

        Long roleA = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'COURSE_SUBMITTER'", Long.class);
        Long roleB = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'student'", Long.class);

        List<RaceHttpOutcome> outcomes = runTwoThreadRace(
                () -> performJsonPost(
                        "/api/v1/role-hierarchy/edges",
                        adminToken,
                        "{\"seniorRoleId\":" + roleA + ",\"juniorRoleId\":" + roleB + "}"),
                () -> performJsonPost(
                        "/api/v1/role-hierarchy/edges",
                        adminToken,
                        "{\"seniorRoleId\":" + roleB + ",\"juniorRoleId\":" + roleA + "}"));

        assertThat(outcomes.stream().map(RaceHttpOutcome::status).toList())
                .containsExactlyInAnyOrder(201, 409);

        Integer storedBetweenPair = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_role_hierarchy WHERE (senior_role_id = ? AND junior_role_id = ?) "
                        + "OR (senior_role_id = ? AND junior_role_id = ?)",
                Integer.class, roleA, roleB, roleB, roleA);
        assertThat(storedBetweenPair).isEqualTo(1);
    }

    @Test
    void concurrentDifferentOrdinaryUsersRoleAssignment_bothSucceedWithoutIncrementingGlobalGrantVersion() throws Exception {
        String adminToken = login("admin", "Rbac3@2026");
        long role1 = createRole(adminToken, "R_CONC_INDEP_1", "并发独立角色一");
        long role2 = createRole(adminToken, "R_CONC_INDEP_2", "并发独立角色二");
        long userA = createActiveRootUser(adminToken, "u_conc_indep_a", "普通并发甲");
        long userB = createActiveRootUser(adminToken, "u_conc_indep_b", "普通并发乙");

        Long grantVersionBefore = jdbcTemplate.queryForObject(
                "SELECT version FROM sys_grant_version WHERE id = 1", Long.class);

        List<RaceHttpOutcome> outcomes = runTwoThreadRace(
                () -> performJsonPost("/api/v1/users/" + userA + "/roles", adminToken, "{\"roleId\":" + role1 + "}"),
                () -> performJsonPost("/api/v1/users/" + userB + "/roles", adminToken, "{\"roleId\":" + role2 + "}"));

        assertThat(outcomes.stream().map(RaceHttpOutcome::status).toList())
                .containsExactly(200, 200);

        Long grantVersionAfter = jdbcTemplate.queryForObject(
                "SELECT version FROM sys_grant_version WHERE id = 1", Long.class);
        assertThat(grantVersionAfter)
                .as("不同普通用户的独立角色赋权共享协调行，不应递增 sys_grant_version")
                .isEqualTo(grantVersionBefore);

        Integer countA = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role WHERE user_id = ? AND role_id = ?", Integer.class, userA, role1);
        Integer countB = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role WHERE user_id = ? AND role_id = ?", Integer.class, userB, role2);
        assertThat(countA).isEqualTo(1);
        assertThat(countB).isEqualTo(1);
    }

    @Test
    void concurrentRoleHolderCountLastSeatContention_strictlyOneSucceedsAndOneFailsWithConstraintViolation() throws Exception {
        String adminToken = login("admin", "Rbac3@2026");
        ensureConstraintSwitchEnabled(adminToken, "_global", "USER_ROLE_CARDINALITY");

        long limitedRole = createRole(adminToken, "R_CONC_HOLDER_MAX1", "单席位受限角色");
        long user1 = createActiveRootUser(adminToken, "u_conc_seat_1", "席位竞争者一");
        long user2 = createActiveRootUser(adminToken, "u_conc_seat_2", "席位竞争者二");

        mockMvc.perform(post("/api/v1/systems/_global/constraints")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "code": "CONC_ROLE_HOLDER_MAX_1",
                                  "name": "并发单席位角色持有人上限",
                                  "dimension": "USER_ROLE",
                                  "kind": "CARDINALITY",
                                  "scope": "ROLE_HOLDER_COUNT",
                                  "maxCount": 1,
                                  "targetRoleId": %d
                                }
                                """.formatted(limitedRole)))
                .andExpect(status().isCreated());

        List<RaceHttpOutcome> outcomes = runTwoThreadRace(
                () -> performJsonPost("/api/v1/users/" + user1 + "/roles", adminToken, "{\"roleId\":" + limitedRole + "}"),
                () -> performJsonPost("/api/v1/users/" + user2 + "/roles", adminToken, "{\"roleId\":" + limitedRole + "}"));

        assertThat(outcomes.stream().map(RaceHttpOutcome::status).toList())
                .containsExactlyInAnyOrder(200, 409);
        RaceHttpOutcome conflict = outcomes.stream().filter(o -> o.status() == 409).findFirst().orElseThrow();
        assertThat(conflict.body()).contains("CONSTRAINT_VIOLATION");

        Integer holderCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role WHERE role_id = ?", Integer.class, limitedRole);
        assertThat(holderCount).isEqualTo(1);
    }

    @Test
    void concurrentSameUserSsdMutualExclusionRace_strictlyOneSucceedsAndOneFailsWithConstraintViolation() throws Exception {
        String adminToken = login("admin", "Rbac3@2026");
        ensureConstraintSwitchEnabled(adminToken, "_global", "USER_ROLE_MUTUAL_EXCLUSION");

        long ssdRoleA = createRole(adminToken, "R_CONC_SSD_A", "并发静态互斥甲");
        long ssdRoleB = createRole(adminToken, "R_CONC_SSD_B", "并发静态互斥乙");
        long targetUser = createActiveRootUser(adminToken, "u_conc_ssd_target", "同用户互斥目标");

        mockMvc.perform(post("/api/v1/systems/_global/constraints")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "code": "CONC_SSD_PAIR",
                                  "name": "并发同用户SSD互斥",
                                  "dimension": "USER_ROLE",
                                  "kind": "MUTUAL_EXCLUSION",
                                  "scope": "SSD",
                                  "maxCount": 1,
                                  "memberRoleIds": [%d, %d]
                                }
                                """.formatted(ssdRoleA, ssdRoleB)))
                .andExpect(status().isCreated());

        List<RaceHttpOutcome> outcomes = runTwoThreadRace(
                () -> performJsonPost("/api/v1/users/" + targetUser + "/roles", adminToken, "{\"roleId\":" + ssdRoleA + "}"),
                () -> performJsonPost("/api/v1/users/" + targetUser + "/roles", adminToken, "{\"roleId\":" + ssdRoleB + "}"));

        assertThat(outcomes.stream().map(RaceHttpOutcome::status).toList())
                .containsExactlyInAnyOrder(200, 409);
        RaceHttpOutcome conflict = outcomes.stream().filter(o -> o.status() == 409).findFirst().orElseThrow();
        assertThat(conflict.body()).contains("CONSTRAINT_VIOLATION");

        Integer assignedMutuallyExclusiveCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role WHERE user_id = ? AND role_id IN (?, ?)",
                Integer.class, targetUser, ssdRoleA, ssdRoleB);
        assertThat(assignedMutuallyExclusiveCount).isEqualTo(1);
    }

    @Test
    void concurrentSameUserStaticCoOccurrenceRace_preventsInvalidAntecedentWithoutConsequentState() throws Exception {
        String adminToken = login("admin", "Rbac3@2026");
        ensureConstraintSwitchEnabled(adminToken, "_global", "USER_ROLE_CO_OCCURRENCE");

        long antecedentRole = createRole(adminToken, "R_CONC_CO_ANT", "并发共生前件");
        long consequentRole = createRole(adminToken, "R_CONC_CO_CON", "并发共生后件");
        long targetUser = createActiveRootUser(adminToken, "u_conc_co_target", "同用户共生目标");

        // 初始仅持有后件角色（合法状态：未持前件）；随后线程1并发新增前件、线程2并发撤销后件
        mockMvc.perform(post("/api/v1/users/" + targetUser + "/roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleId\":" + consequentRole + "}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/systems/_global/constraints")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "code": "CONC_STATIC_CO_PAIR",
                                  "name": "并发静态共生前件必含后件",
                                  "dimension": "USER_ROLE",
                                  "kind": "CO_OCCURRENCE",
                                  "scope": "STATIC_CO",
                                  "antecedentRoleId": %d,
                                  "consequentRoleIds": [%d]
                                }
                                """.formatted(antecedentRole, consequentRole)))
                .andExpect(status().isCreated());

        List<RaceHttpOutcome> outcomes = runTwoThreadRace(
                () -> performJsonPost("/api/v1/users/" + targetUser + "/roles", adminToken, "{\"roleId\":" + antecedentRole + "}"),
                () -> performDelete("/api/v1/users/" + targetUser + "/roles/" + consequentRole, adminToken));

        assertThat(outcomes.stream().map(RaceHttpOutcome::status).toList())
                .containsExactlyInAnyOrder(200, 409);
        RaceHttpOutcome conflict = outcomes.stream().filter(o -> o.status() == 409).findFirst().orElseThrow();
        assertThat(conflict.body()).contains("CONSTRAINT_VIOLATION");

        boolean holdsAnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role WHERE user_id = ? AND role_id = ?",
                Integer.class, targetUser, antecedentRole) > 0;
        boolean holdsCon = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role WHERE user_id = ? AND role_id = ?",
                Integer.class, targetUser, consequentRole) > 0;
        assertThat(!holdsAnt || holdsCon)
                .as("L2 用户行锁串行化后绝不能出现仅持有前件角色却丢失后件角色的写偏序非法态")
                .isTrue();
    }

    @Test
    void concurrentRemovalOfLastTwoSuperAdmins_strictlyOneSucceedsAndOneFailsWithLastSuperAdmin() throws Exception {
        String adminToken = login("admin", "Rbac3@2026");
        Long adminUserId = jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = 'admin'", Long.class);
        Long superRoleId = jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'SUPER_ADMIN'", Long.class);

        long coSuperId = createActiveRootUser(adminToken, "u_conc_cosuper", "第二超管并发测试员");
        mockMvc.perform(post("/api/v1/users/" + coSuperId + "/roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleId\":" + superRoleId + "}"))
                .andExpect(status().isOk());
        String coSuperToken = login("u_conc_cosuper", "Rbac3@2026");

        try {
            // 线程1用 admin 撤销 coSuperId 的超管，线程2用 coSuper 撤销 adminUserId 的超管（锁定两行不同 sys_user，必须靠条件 L3 串行化）
            List<RaceHttpOutcome> outcomes = runTwoThreadRace(
                    () -> performDelete("/api/v1/users/" + coSuperId + "/roles/" + superRoleId, adminToken),
                    () -> performDelete("/api/v1/users/" + adminUserId + "/roles/" + superRoleId, coSuperToken));

            assertThat(outcomes.stream().map(RaceHttpOutcome::status).toList())
                    .containsExactlyInAnyOrder(200, 409);
            RaceHttpOutcome conflict = outcomes.stream().filter(o -> o.status() == 409).findFirst().orElseThrow();
            assertThat(conflict.body()).contains("LAST_SUPER_ADMIN");

            Integer remainingSuperHolders = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_user u ON u.id = ur.user_id "
                            + "WHERE ur.role_id = ? AND u.status = 'ACTIVE'",
                    Integer.class, superRoleId);
            assertThat(remainingSuperHolders).isEqualTo(1);
        } finally {
            // 无论哪一方在竞态中保留了超管身份，均恢复内置 admin 的 SUPER_ADMIN 角色并清理临时测试超管账号
            Integer adminStillSuper = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sys_user_role WHERE user_id = ? AND role_id = ?",
                    Integer.class, adminUserId, superRoleId);
            if (adminStillSuper == 0) {
                mockMvc.perform(post("/api/v1/users/" + adminUserId + "/roles")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + coSuperToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"roleId\":" + superRoleId + "}"))
                        .andExpect(status().isOk());
            }
            String freshAdminToken = login("admin", "Rbac3@2026");
            mockMvc.perform(delete("/api/v1/users/" + coSuperId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + freshAdminToken))
                    .andExpect(status().isNoContent());
        }
    }

    @Test
    void concurrentPermissionRoleCountLastSlotRace_strictlyOneSucceedsAndOneFailsWithRolePermissionViolation() throws Exception {
        String adminToken = login("admin", "Rbac3@2026");
        ensureConstraintSwitchEnabled(adminToken, "course-project-management", "ROLE_PERMISSION_CARDINALITY");

        Long cpmSystemId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_system WHERE code = 'course-project-management'", Long.class);
        Long loginUiId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_ui_resource WHERE system_id = ? AND code = 'LOGIN'", Long.class, cpmSystemId);

        MvcResult createUiRes = mockMvc.perform(post("/api/v1/systems/course-project-management/ui-resources")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parentId": %d,
                                  "type": "BUTTON",
                                  "code": "BTN_CONC_PERM_CAP_1",
                                  "labelZh": "并发单角色独占测试按钮"
                                }
                                """.formatted(loginUiId)))
                .andExpect(status().isCreated())
                .andReturn();
        long exclusiveUiId = objectMapper.readTree(createUiRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asLong();

        mockMvc.perform(post("/api/v1/systems/course-project-management/constraints")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "code": "CONC_PERM_ROLE_MAX_1",
                                  "name": "并发权限最多授予1个角色",
                                  "dimension": "ROLE_PERMISSION",
                                  "kind": "CARDINALITY",
                                  "scope": "PERMISSION_ROLE_COUNT",
                                  "maxCount": 1,
                                  "targetUiResourceId": %d
                                }
                                """.formatted(exclusiveUiId)))
                .andExpect(status().isCreated());

        long role1 = createRole(adminToken, "R_CONC_PCAP_1", "权限容量竞争角色一");
        long role2 = createRole(adminToken, "R_CONC_PCAP_2", "权限容量竞争角色二");
        String etag1 = fetchRoleGrantEtag(adminToken, role1, "course-project-management");
        String etag2 = fetchRoleGrantEtag(adminToken, role2, "course-project-management");
        String grantBody = "{\"uiResourceIds\":[" + loginUiId + "," + exclusiveUiId + "]}";

        List<RaceHttpOutcome> outcomes = runTwoThreadRace(
                () -> performJsonPutWithIfMatch(
                        "/api/v1/roles/" + role1 + "/grants/course-project-management", adminToken, etag1, grantBody),
                () -> performJsonPutWithIfMatch(
                        "/api/v1/roles/" + role2 + "/grants/course-project-management", adminToken, etag2, grantBody));

        assertThat(outcomes.stream().map(RaceHttpOutcome::status).toList())
                .containsExactlyInAnyOrder(200, 409);
        RaceHttpOutcome conflict = outcomes.stream().filter(o -> o.status() == 409).findFirst().orElseThrow();
        assertThat(conflict.body()).contains("ROLE_PERMISSION_CONSTRAINT_VIOLATION");

        Integer grantedRolesCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_role_ui_resource WHERE ui_resource_id = ?", Integer.class, exclusiveUiId);
        assertThat(grantedRolesCount).isEqualTo(1);
    }

    @Test
    void concurrentSsdAndEdgeCannotBothCommit() throws Exception {
        String token = login("admin", "Rbac3@2026");
        long parent = createRole(token, "QA_RACE_PARENT", "父角色");
        long child = createRole(token, "QA_RACE_CHILD", "子角色");
        String edge = """
                {"seniorRoleId":%d,"juniorRoleId":%d}
                """.formatted(parent, child);
        String rule = """
                {"code":"QA_RACE_SSD","name":"互斥","dimension":"USER_ROLE","kind":"MUTUAL_EXCLUSION",
                 "scope":"SSD","maxCount":1,"memberRoleIds":[%d,%d]}
                """.formatted(parent, child);
        var outcomes = runTwoThreadRace(
                () -> performJsonPost("/api/v1/role-hierarchy/edges", token, edge),
                () -> performJsonPost("/api/v1/systems/_global/constraints", token, rule));
        assertThat(outcomes).extracting(RaceHttpOutcome::status).containsExactlyInAnyOrder(201, 409);
        assertThat(outcomes).filteredOn(o -> o.status() == 409).singleElement()
                .satisfies(o -> assertThat(o.body()).contains("QA_RACE_SSD", "QA_RACE_PARENT", "inheritancePaths"));
    }

    @Test
    void concurrentDsdAndFirstGrantCannotBothCommit() throws Exception {
        String token = login("admin", "Rbac3@2026");
        long parent = createRole(token, "QA_DSD_RACE_PARENT", "上级角色");
        long child = createRole(token, "QA_DSD_RACE_CHILD", "下级角色");
        var edge = performJsonPost("/api/v1/role-hierarchy/edges", token, """
                {"seniorRoleId":%d,"juniorRoleId":%d}
                """.formatted(parent, child));
        assertThat(edge.status()).isEqualTo(201);
        long loginUi = jdbcTemplate.queryForObject("SELECT u.id FROM sys_ui_resource u JOIN sys_system s "
                + "ON s.id=u.system_id WHERE s.code='rbac-center' AND u.code='LOGIN'", Long.class);
        String tag = fetchRoleGrantEtag(token, child, "rbac-center");
        String grant = """
                {"uiResourceIds":[%d]}
                """.formatted(loginUi);
        String rule = """
                {"code":"QA_RACE_DSD","name":"互斥","dimension":"USER_ROLE","kind":"MUTUAL_EXCLUSION",
                 "scope":"DSD","maxCount":1,"memberRoleIds":[%d,%d]}
                """.formatted(parent, child);
        var outcomes = runTwoThreadRace(
                () -> performJsonPutWithIfMatch("/api/v1/roles/" + child + "/grants/rbac-center", token, tag, grant),
                () -> performJsonPost("/api/v1/systems/rbac-center/constraints", token, rule));
        assertThat(outcomes).filteredOn(o -> o.status() == 409).singleElement()
                .satisfies(o -> assertThat(o.body()).contains("QA_RACE_DSD", "QA_DSD_RACE_PARENT", "inheritancePaths"));
        assertThat(outcomes).filteredOn(o -> o.status() == 200 || o.status() == 201).hasSize(1);
    }

    @Test
    void concurrentRoleGrantReplacementWithSameEtagPreservesTheFirstCommit() throws Exception {
        String first = login("admin", "Rbac3@2026");
        String second = login("admin", "Rbac3@2026");
        long role = createRole(first, "QA_RACE_GRANT_REPLACE", "并发替换角色授权");
        String system = "qa-race-grant";
        var registration = performJsonPost("/api/v1/systems", first,
                "{\"code\":\"qa-race-grant\",\"name\":\"授权并发测试\"}");
        assertThat(registration.status()).isEqualTo(201);
        var catalog = mockMvc.perform(get("/api/v1/systems/" + system + "/resource-catalog")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + first))
                .andExpect(status().isOk()).andReturn();
        long login = objectMapper.readTree(catalog.getResponse().getContentAsByteArray())
                .path("data").path("uiNodes").get(0).path("id").asLong();
        var extra = performJsonPost("/api/v1/systems/" + system + "/ui-resources", first,
                """
                {"parentId":%d,"type":"MENU","code":"REPORTS","labelZh":"报表"}
                """.formatted(login));
        assertThat(extra.status()).isEqualTo(201);
        long reports = objectMapper.readTree(extra.body()).path("data").path("id").asLong();

        String version = fetchRoleGrantEtag(first, role, system);
        assertThat(fetchRoleGrantEtag(second, role, system)).isEqualTo(version);
        String path = "/api/v1/roles/" + role + "/grants/" + system;
        var outcomes = runTwoThreadRace(
                () -> performJsonPutWithIfMatch(path, first, version, "{\"uiResourceIds\":[" + login + "]}"),
                () -> performJsonPutWithIfMatch(path, second, version, "{\"uiResourceIds\":[" + login + "," + reports + "]}"));
        assertThat(outcomes).extracting(RaceHttpOutcome::status).containsExactlyInAnyOrder(200, 412);
        var winner = outcomes.stream().filter(o -> o.status() == 200).findFirst().orElseThrow();
        var loser = outcomes.stream().filter(o -> o.status() == 412).findFirst().orElseThrow();
        assertThat(objectMapper.readTree(loser.body()).path("error").path("code").asText())
                .isEqualTo("PRECONDITION_FAILED");
        var read = mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + first))
                .andExpect(status().isOk()).andReturn();
        assertThat(read.getResponse().getHeader(HttpHeaders.ETAG)).isNotBlank().isNotEqualTo(version);
        assertThat(objectMapper.readTree(read.getResponse().getContentAsByteArray()).path("data").path("directUiResourceIds"))
                .isEqualTo(objectMapper.readTree(winner.body()).path("data").path("directUiResourceIds"));
    }

    private String login(String username, String password) throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password
                                + "\",\"systemCode\":\"rbac-center\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(loginRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("accessToken").asText();
    }

    private long createRole(String adminToken, String code, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/roles")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asLong();
    }

    private long createActiveRootUser(String adminToken, String username, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "%s",
                                  "initialPassword": "Rbac3@2026",
                                  "name": "%s",
                                  "departmentId": 1,
                                  "mustChangePassword": false
                                }
                                """.formatted(username, name)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asLong();
    }

    private String fetchRoleGrantEtag(String adminToken, long roleId, String systemCode) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/roles/" + roleId + "/grants/" + systemCode)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        return res.getResponse().getHeader(HttpHeaders.ETAG);
    }

    private void ensureConstraintSwitchEnabled(String adminToken, String systemCode, String category) throws Exception {
        Long sysId = "_global".equals(systemCode) ? 0L : jdbcTemplate.queryForObject(
                "SELECT id FROM sys_system WHERE code = ?", Long.class, systemCode);
        Boolean enabled = jdbcTemplate.queryForObject(
                "SELECT enabled FROM sys_system_constraint_switch WHERE system_id = ? AND category = ?",
                Boolean.class, sysId, category);
        if (Boolean.TRUE.equals(enabled)) {
            return;
        }
        Long version = jdbcTemplate.queryForObject(
                "SELECT version FROM sys_system_constraint_switch WHERE system_id = ? AND category = ?",
                Long.class, sysId, category);
        mockMvc.perform(put("/api/v1/systems/" + sysId + "/constraint-switches/" + category)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"version\":" + version + "}"))
                .andExpect(status().isOk());
    }

    private RaceHttpOutcome performJsonPost(String path, String bearerToken, String jsonBody) throws Exception {
        MvcResult res = mockMvc.perform(post(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody))
                .andReturn();
        return new RaceHttpOutcome(
                res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private RaceHttpOutcome performJsonPutWithIfMatch(String path, String bearerToken, String ifMatch, String jsonBody)
            throws Exception {
        MvcResult res = mockMvc.perform(put(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
                        .header(HttpHeaders.IF_MATCH, ifMatch)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody))
                .andReturn();
        return new RaceHttpOutcome(
                res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private RaceHttpOutcome performDelete(String path, String bearerToken) throws Exception {
        MvcResult res = mockMvc.perform(delete(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken))
                .andReturn();
        return new RaceHttpOutcome(
                res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private List<RaceHttpOutcome> runTwoThreadRace(
            Callable<RaceHttpOutcome> action1, Callable<RaceHttpOutcome> action2) throws Exception {
        CountDownLatch readyLatch = new CountDownLatch(2);
        CountDownLatch startGun = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<RaceHttpOutcome> f1 = pool.submit(() -> {
                readyLatch.countDown();
                assertThat(startGun.await(5, TimeUnit.SECONDS)).isTrue();
                return action1.call();
            });
            Future<RaceHttpOutcome> f2 = pool.submit(() -> {
                readyLatch.countDown();
                assertThat(startGun.await(5, TimeUnit.SECONDS)).isTrue();
                return action2.call();
            });
            assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue();
            startGun.countDown();
            return List.of(f1.get(20, TimeUnit.SECONDS), f2.get(20, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
