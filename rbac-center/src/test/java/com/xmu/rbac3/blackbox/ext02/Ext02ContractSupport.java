package com.xmu.rbac3.blackbox.ext02;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Ext02ContractSupport extends AcceptanceHttpSupport {

    @Test
    void externalDirectoryReturnsOnlyEnabledDepartmentsAndValidPageBounds() throws Exception {
        String admin = admin();
        String course = login("T1001", "Rbac3@2026", COURSE);
        long root = rootDepartment(admin);
        JsonNode enabled = department(admin, root, "QA_BB_DIR_ON");
        JsonNode disabled = department(admin, root, "QA_BB_DIR_OFF");
        putAs(admin, DEPARTMENTS + "/" + id(disabled) + "/status",
                Map.of("status", "DISABLED", "version", version(disabled))).expectStatus(200);
        JsonNode visible = getAs(course, "/auth/departments?keyword=QA_BB_DIR&page=1&pageSize=1").expectStatus(200).body();
        assertThat(values(visible.path("items"), "code")).containsExactly(enabled.path("code").asText());
        assertThat(visible.path("total").asInt()).isEqualTo(1);
        JsonNode end = getAs(course, "/auth/departments?keyword=QA_BB_DIR&page=2&pageSize=1").expectStatus(200).body();
        assertThat(end.path("items")).isEmpty();
        assertThat(end.path("total").asInt()).isEqualTo(1);
        getAs(course, "/auth/departments?pageSize=101").expectError(400, "INVALID_ARGUMENT");
        getAs(course, "/auth/departments/" + id(disabled) + "/users").expectError(404, "DEPARTMENT_NOT_FOUND");
    }
}
