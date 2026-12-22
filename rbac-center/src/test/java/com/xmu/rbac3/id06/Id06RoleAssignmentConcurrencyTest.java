package com.xmu.rbac3.id06;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import com.xmu.rbac3.shared.ConcurrentWriteSupport;

class Id06RoleAssignmentConcurrencyTest extends ConcurrentWriteSupport {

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
}
