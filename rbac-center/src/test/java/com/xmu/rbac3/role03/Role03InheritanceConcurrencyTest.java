package com.xmu.rbac3.role03;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import com.xmu.rbac3.shared.ConcurrentWriteSupport;

class Role03InheritanceConcurrencyTest extends ConcurrentWriteSupport {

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
}
