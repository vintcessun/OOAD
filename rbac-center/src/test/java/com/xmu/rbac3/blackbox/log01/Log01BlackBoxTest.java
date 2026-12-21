package com.xmu.rbac3.blackbox.log01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.blackbox.AcceptanceHttpTest;
import org.junit.jupiter.api.Test;

class Log01BlackBoxTest extends AcceptanceHttpTest {

    @Test
    void operationLogCanBeReadByTraceAndRejectsAnUnsupportedCategory() throws Exception {
        String admin = admin();
        Response read = getAs(admin, DEPARTMENTS + "/tree").expectStatus(200);
        assertThat(read.traceId()).isNotBlank();
        String endpoint = "/api/v1/system-logs";
        JsonNode items = getAs(admin, endpoint + "?logCategory=OPERATION&traceId=" + read.traceId())
                .expectStatus(200).data().path("items");
        assertThat(items).isNotEmpty().allSatisfy(row -> assertThat(row.path("traceId").asText()).isEqualTo(read.traceId()));
        assertThat(values(items, "spanLayer")).contains("API", "SERVICE");
        assertThat(values(items, "backendStrategy")).contains(System.getProperty("rbac3.blackbox.strategy", "ddd"));
        getAs(admin, endpoint + "?logCategory=UNKNOWN").expectError(400, "INVALID_ARGUMENT");
    }
}
