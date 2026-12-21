package com.xmu.rbac3.blackbox.role01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Role01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void createsEditsAndTogglesOrdinaryRoleWhileProtectingCoreRole() throws Exception {
        String admin = admin();
        JsonNode created = role(admin, "QA_BB_ROLE_LIFECYCLE");
        postAs(admin, ROLES, Map.of("code", "QA_BB_ROLE_LIFECYCLE", "name", "duplicate")).expectStatus(409);
        String path = ROLES + "/" + id(created);
        JsonNode renamed = putAs(admin, path, Map.of("name", "新名称", "description", "职责", "version", version(created)))
                .expectStatus(200).data();
        assertThat(renamed.path("name").asText()).isEqualTo("新名称");
        JsonNode disabled = putAs(admin, path + "/status", Map.of("status", "DISABLED", "version", version(renamed)))
                .expectStatus(200).data();
        assertThat(disabled.path("status").asText()).isEqualTo("DISABLED");
        putAs(admin, path + "/status", Map.of("status", "ENABLED", "version", version(disabled))).expectStatus(200);
        JsonNode graph = getAs(admin, "/api/v1/role-hierarchy").expectStatus(200).data();
        JsonNode core = find(graph.path("roles"), "code", "SUPER_ADMIN");
        putAs(admin, ROLES + "/" + id(core) + "/status", Map.of("status", "DISABLED", "version", version(core)))
                .expectError(409, "PROTECTED_CORE_MODIFICATION_FORBIDDEN");
        assertThat(find(graph.path("roles"), "code", "QA_BB_ROLE_LIFECYCLE").path("status").asText())
                .isEqualTo("ENABLED");
    }
}
