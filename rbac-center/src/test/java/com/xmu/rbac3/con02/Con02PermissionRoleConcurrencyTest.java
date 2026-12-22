package com.xmu.rbac3.con02;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import com.xmu.rbac3.shared.ConcurrentWriteSupport;

class Con02PermissionRoleConcurrencyTest extends ConcurrentWriteSupport {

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
}
