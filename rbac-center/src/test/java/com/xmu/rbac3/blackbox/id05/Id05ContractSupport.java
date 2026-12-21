package com.xmu.rbac3.blackbox.id05;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Id05ContractSupport extends AcceptanceHttpSupport {

    @Test
    void movesToAnActiveDepartmentClearingRolesAndRevokingOldSession() throws Exception {
        String admin = admin();
        long root = rootDepartment(admin);
        long from = id(department(admin, root, "QA_BB_MOVE_FROM"));
        JsonNode to = department(admin, root, "QA_BB_MOVE_TO");
        JsonNode disabled = department(admin, root, "QA_BB_MOVE_STOP");
        putAs(admin, DEPARTMENTS + "/" + id(disabled) + "/status",
                Map.of("status", "DISABLED", "version", version(disabled))).expectStatus(200);
        String username = "qa-bb-mover";
        JsonNode user = user(admin, username, from);
        long role = id(role(admin, "QA_BB_MOVER"));
        grant(admin, role, CENTER, "LOGIN");
        assign(admin, id(user), role);
        String path = USERS + "/" + id(user);
        String session = login(username, INITIAL_PASSWORD, CENTER);
        long current = version(getAs(admin, path).expectStatus(200).data());
        putAs(admin, path + "/department", Map.of("targetDepartmentId", id(disabled), "version", current)).expectStatus(409);
        assertThat(getAs(admin, path).expectStatus(200).data().path("departmentId").asLong()).isEqualTo(from);
        getAs(session, "/auth/me").expectStatus(200);
        JsonNode moved = putAs(admin, path + "/department", Map.of("targetDepartmentId", id(to), "version", current))
                .expectStatus(200).data();
        assertThat(moved.path("departmentId").asLong()).isEqualTo(id(to));
        assertThat(moved.path("directRoles")).isEmpty();
        getAs(session, "/auth/me").expectStatus(401);
    }
}
