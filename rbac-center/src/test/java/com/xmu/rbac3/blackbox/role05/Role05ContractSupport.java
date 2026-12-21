package com.xmu.rbac3.blackbox.role05;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Role05ContractSupport extends AcceptanceHttpSupport {

    @Test
    void showsBothInheritedPathsAndStillGrantsPermissionAfterOneBranchStops() throws Exception {
        String admin = admin();
        String system = "qa-bb-provenance";
        system(admin, system);
        JsonNode left = role(admin, "QA_BB_PATH_LEFT");
        long right = id(role(admin, "QA_BB_PATH_RIGHT"));
        long head = id(role(admin, "QA_BB_PATH_HEAD"));
        long leaf = id(role(admin, "QA_BB_PATH_LEAF"));
        String edge = "/api/v1/role-hierarchy/edges";
        for (var pair : List.of(List.of(head, id(left)), List.of(head, right), List.of(id(left), leaf), List.of(right, leaf))) {
            postAs(admin, edge, Map.of("seniorRoleId", pair.get(0), "juniorRoleId", pair.get(1))).expectStatus(201);
        }
        grant(admin, leaf, system, "LOGIN");
        long uid = id(user(admin, "qa-bb-paths", rootDepartment(admin)));
        assign(admin, uid, head);
        String path = USERS + "/" + uid + "/effective-permissions/" + system;
        JsonNode before = find(getAs(admin, path).expectStatus(200).data().path("uiNodes"), "code", "LOGIN");
        assertThat(before.path("paths")).hasSize(2).allMatch(n -> n.path("effective").asBoolean());
        JsonNode current = find(getAs(admin, "/api/v1/role-hierarchy").expectStatus(200).data().path("roles"),
                "code", "QA_BB_PATH_LEFT");
        putAs(admin, ROLES + "/" + id(left) + "/status", Map.of("status", "DISABLED", "version", version(current)))
                .expectStatus(200);
        JsonNode after = find(getAs(admin, path).expectStatus(200).data().path("uiNodes"), "code", "LOGIN");
        assertThat(after.path("effectivelyGranted").asBoolean()).isTrue();
        assertThat(after.path("paths")).filteredOn(p -> !p.path("effective").asBoolean()).hasSize(1);
        getAs(admin, USERS + "/" + uid + "/effective-permissions/qa-no-such-system").expectError(404, "SYSTEM_NOT_FOUND");
    }
}
