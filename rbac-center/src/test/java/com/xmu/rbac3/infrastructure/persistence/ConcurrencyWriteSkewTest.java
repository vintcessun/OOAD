package com.xmu.rbac3.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import com.xmu.rbac3.shared.ConcurrentWriteSupport;

class ConcurrencyWriteSkewTest extends ConcurrentWriteSupport {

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
}
