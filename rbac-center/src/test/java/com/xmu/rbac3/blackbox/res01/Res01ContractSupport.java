package com.xmu.rbac3.blackbox.res01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Res01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void disablingAndRestoringParentChangesDerivedPermissionOnSameSession() throws Exception {
        String admin = admin();
        String system = "qa-bb-parent-status";
        system(admin, system);
        long root = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        JsonNode menu = ui(admin, system, root, "QA_BB_MENU", "MENU");
        long button = id(ui(admin, system, id(menu), "QA_BB_BUTTON", "BUTTON"));
        postAs(admin, SYSTEMS + "/" + system + "/ui-resources",
                Map.of("parentId", button, "code", "QA_BB_ILLEGAL", "type", "BUTTON", "labelZh", "illegal"))
                .expectError(400, "INVALID_ARGUMENT");
        postAs(admin, SYSTEMS + "/" + system + "/api-operations", Map.of("operationId", "qaBbReports",
                "method", "GET", "pathTemplate", "/reports", "accessPolicy", "PROTECTED",
                "boundUiResourceIds", List.of(button))).expectStatus(201);
        long role = id(role(admin, "QA_BB_RES_MEMBER"));
        grant(admin, role, system, "LOGIN", "QA_BB_MENU", "QA_BB_BUTTON");
        String username = "qa-bb-parent-state";
        assign(admin, id(user(admin, username, rootDepartment(admin))), role);
        String session = login(username, INITIAL_PASSWORD, system);
        String check = "/auth/api-permissions/qaBbReports";
        assertThat(getAs(session, check).expectStatus(200).body().path("allowed").asBoolean()).isTrue();
        String statusPath = "/api/v1/ui-resources/" + id(menu) + "/status";
        JsonNode stopped = putAs(admin, statusPath, Map.of("status", "DISABLED", "version", version(menu))).expectStatus(200).data();
        assertThat(getAs(session, check).expectStatus(200).body().path("allowed").asBoolean()).isFalse();
        putAs(admin, statusPath, Map.of("status", "ENABLED", "version", version(stopped))).expectStatus(200);
        assertThat(getAs(session, check).expectStatus(200).body().path("allowed").asBoolean()).isTrue();
    }
}
