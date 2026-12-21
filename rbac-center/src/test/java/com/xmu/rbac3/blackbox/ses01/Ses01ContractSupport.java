package com.xmu.rbac3.blackbox.ses01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Ses01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void existingSessionRecoversProtectedRequestAfterDynamicRuleIsAdded() throws Exception {
        String admin = admin();
        String system = "qa-bb-session-recovery";
        system(admin, system);
        long loginNode = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        ui(admin, system, loginNode, "DEPT_VIEW", "MENU");
        long firstRole = id(role(admin, "QA_BB_RECOVERY_FIRST"));
        long secondRole = id(role(admin, "QA_BB_RECOVERY_SECOND"));
        grant(admin, firstRole, system, "LOGIN", "DEPT_VIEW");
        grant(admin, secondRole, system, "LOGIN");
        String username = "qa-bb-session-recovery";
        long userId = id(user(admin, username, rootDepartment(admin)));
        assign(admin, userId, firstRole, secondRole);
        String token = login(username, INITIAL_PASSWORD, system);
        String directory = "/auth/departments";
        String activeRoles = "/auth/session/active-roles";
        getAs(token, directory).expectStatus(200);

        postAs(admin, SYSTEMS + "/" + system + "/constraints", Map.of("code", "QA_BB_RECOVERY_DSD",
                "name", "recovery role separation", "dimension", "USER_ROLE", "kind", "MUTUAL_EXCLUSION",
                "scope", "DSD", "memberRoleIds", List.of(firstRole, secondRole), "maxCount", 1)).expectStatus(201);
        getAs(token, directory).expectError(403, "SESSION_ROLE_CONFLICT");
        JsonNode conflict = getAs(token, activeRoles).expectStatus(200).body();
        assertThat(conflict.path("conflict").asBoolean()).isTrue();
        putAs(token, activeRoles, Map.of("roleIds", List.of(firstRole, secondRole), "version", version(conflict)))
                .expectError(409, "SESSION_CONSTRAINT_VIOLATION");
        JsonNode recovered = putAs(token, activeRoles,
                Map.of("roleIds", List.of(firstRole), "version", version(conflict))).expectStatus(200).body();
        assertThat(recovered.path("conflict").asBoolean()).isFalse();
        assertThat(recovered.path("sessionId")).isEqualTo(conflict.path("sessionId"));
        assertThat(recovered.path("activeRoleIds")).extracting(JsonNode::asLong).containsExactly(firstRole);
        getAs(token, directory).expectStatus(200);
    }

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
