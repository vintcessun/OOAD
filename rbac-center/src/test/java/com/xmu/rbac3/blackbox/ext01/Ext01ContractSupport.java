package com.xmu.rbac3.blackbox.ext01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Ext01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void externalIdentityUsesFlatResponseAndOnlyCoursePermissions() throws Exception {
        Response response = postAs(null, "/auth/login", Map.of("username", "T1001", "password", "Rbac3@2026",
                "systems", List.of(COURSE))).expectStatus(200);
        String token = response.body().path("accessToken").asText();
        assertThat(token).isNotBlank();
        assertThat(response.body().has("data")).isFalse();
        JsonNode current = getAs(token, "/auth/me").expectStatus(200).body();
        assertThat(current.path("subject").asText()).isNotBlank();
        assertThat(current.path("permissions")).extracting(JsonNode::asText).contains("LOGIN", "CR")
                .doesNotContain("ROLE_HIER_VIEW");
        JsonNode known = getAs(token, "/auth/api-permissions/CR").expectStatus(200).body();
        assertThat(known.path("allowed").asBoolean()).isTrue();
        JsonNode absent = getAs(token, "/auth/api-permissions/QA_UNKNOWN_OPERATION").expectStatus(200).body();
        assertThat(absent.path("operationId").asText()).isEqualTo("QA_UNKNOWN_OPERATION");
        assertThat(absent.path("allowed").asBoolean()).isFalse();
        getAs(null, "/auth/me").expectStatus(401);
    }
}
