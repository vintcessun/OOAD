package com.xmu.rbac3.con01;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import com.xmu.rbac3.shared.ConcurrentWriteSupport;

class Con01RoleHolderConcurrencyTest extends ConcurrentWriteSupport {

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
}
