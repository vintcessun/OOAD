package com.xmu.rbac3.blackbox.role04;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Role04ContractSupport extends AcceptanceHttpSupport {

    @Test
    void requiresDisabledRoleWithNoRemainingDepartmentReference() throws Exception {
        String admin = admin();
        JsonNode role = role(admin, "QA_BB_DELETE_ROLE");
        long dept = id(department(admin, rootDepartment(admin), "QA_BB_DELETE_ROLE_REF"));
        String rolePath = ROLES + "/" + id(role);
        String whitelist = DEPARTMENTS + "/" + dept + "/allowed-roles";
        putAs(admin, whitelist, Map.of("roleIds", List.of(id(role)))).expectStatus(200);
        deleteAs(admin, rolePath).expectStatus(409);
        putAs(admin, rolePath + "/status", Map.of("status", "DISABLED", "version", version(role))).expectStatus(200);
        deleteAs(admin, rolePath).expectStatus(409);
        putAs(admin, whitelist, Map.of("roleIds", List.of())).expectStatus(200);
        deleteAs(admin, rolePath).expectStatus(204);
        deleteAs(admin, rolePath).expectStatus(404);
        assertThat(values(getAs(admin, "/api/v1/role-hierarchy").expectStatus(200).data().path("roles"), "code"))
                .doesNotContain("QA_BB_DELETE_ROLE");
    }
}
