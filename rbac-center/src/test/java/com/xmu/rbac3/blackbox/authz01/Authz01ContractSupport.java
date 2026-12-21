package com.xmu.rbac3.blackbox.authz01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Authz01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void simulationAndExplanationAgreeWithoutChangingRealSession() throws Exception {
        String admin = admin();
        String teacher = login("T1001", "Rbac3@2026", COURSE);
        JsonNode fixture = find(getAs(admin, USERS + "?keyword=T1001").expectStatus(200).data().path("items"), "username", "T1001");
        String session = "/auth/session/active-roles";
        JsonNode original = getAs(teacher, session).expectStatus(200).body();
        Map<String, Object> valid = Map.of("systemCode", COURSE, "userId", id(fixture),
                "sessionId", original.path("sessionId").asLong(), "apiOperationId", "CR");
        JsonNode fast = postAs(admin, "/api/v1/authorization/evaluations", valid).expectStatus(200).data();
        JsonNode explanation = postAs(admin, "/api/v1/authorization/explanations", valid).expectStatus(200).data();
        boolean allowed = getAs(teacher, "/auth/api-permissions/CR").expectStatus(200).body().path("allowed").asBoolean();
        assertThat(fast.path("allowed").asBoolean()).isEqualTo(allowed);
        assertThat(explanation.path("allowed").asBoolean()).isEqualTo(allowed);
        assertThat(explanation.path("decisionSteps")).hasSize(5);
        postAs(admin, "/api/v1/authorization/evaluations", Map.of("systemCode", COURSE, "userId", id(fixture)))
                .expectError(400, "INVALID_ARGUMENT");
        JsonNode afterward = getAs(teacher, session).expectStatus(200).body();
        assertThat(afterward.path("version")).isEqualTo(original.path("version"));
        assertThat(afterward.path("activeRoleIds")).isEqualTo(original.path("activeRoleIds"));
    }
}
