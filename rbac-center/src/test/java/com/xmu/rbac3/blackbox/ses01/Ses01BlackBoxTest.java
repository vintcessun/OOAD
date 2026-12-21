package com.xmu.rbac3.blackbox.ses01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.blackbox.AcceptanceHttpTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class Ses01BlackBoxTest extends AcceptanceHttpTest {

    @Test
    void switchesOnlyDirectRolesAndPreservesSelectionAfterStaleWrite() throws Exception {
        String admin = admin();
        String system = "qa-bb-session";
        system(admin, system);
        long parent = id(role(admin, "QA_BB_SESSION_PARENT"));
        long child = id(role(admin, "QA_BB_SESSION_CHILD"));
        postAs(admin, "/api/v1/role-hierarchy/edges", Map.of("seniorRoleId", parent, "juniorRoleId", child)).expectStatus(201);
        grant(admin, child, system, "LOGIN");
        String username = "qa-bb-session";
        long uid = id(user(admin, username, rootDepartment(admin)));
        assign(admin, uid, parent);
        String token = login(username, INITIAL_PASSWORD, system);
        String path = "/auth/session/active-roles";
        JsonNode initial = getAs(token, path).expectStatus(200).body();
        assertThat(values(initial.path("activatableRoles"), "code")).containsExactly("QA_BB_SESSION_PARENT");
        assertThat(putAs(token, path, Map.of("roleIds", List.of(child), "version", version(initial))).status())
                .isIn(400, 403);
        JsonNode cleared = putAs(token, path, Map.of("roleIds", List.of(), "version", version(initial))).expectStatus(200).body();
        assertThat(cleared.path("activeRoleIds")).isEmpty();
        putAs(token, path, Map.of("roleIds", List.of(parent), "version", version(initial)))
                .expectError(409, "VERSION_CONFLICT");
        assertThat(getAs(token, path).expectStatus(200).body().path("activeRoleIds")).isEmpty();
        JsonNode recovered = putAs(token, path, Map.of("roleIds", List.of(parent), "version", version(cleared)))
                .expectStatus(200).body();
        assertThat(recovered.path("activeRoleIds")).extracting(JsonNode::asLong).containsExactly(parent);
        getAs(token, "/auth/me").expectStatus(200);
    }
}
