package com.xmu.rbac3.blackbox.aud01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Aud01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void successfulRoleChangeIsAuditedExactlyOnceWhenDuplicateFails() throws Exception {
        String admin = admin();
        String code = "QA_BB_AUDIT";
        role(admin, code);
        postAs(admin, ROLES, Map.of("code", code, "name", "duplicate")).expectStatus(409);
        String search = "/api/v1/audit-logs?eventType=ROLE_CREATED&target=" + code;
        JsonNode result = getAs(admin, search).expectStatus(200).data();
        assertThat(result.path("total").asInt(-1)).isEqualTo(1);
        JsonNode item = result.path("items").get(0);
        assertThat(item.path("target").asText()).contains(code);
        assertThat(item.path("actor").path("name").asText()).isNotBlank();
        assertThat(item.path("after").isObject()).isTrue();
        getAs(admin, search + "&pageSize=0").expectError(400, "INVALID_ARGUMENT");
    }
}
