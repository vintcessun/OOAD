package com.xmu.rbac3.blackbox.ext03;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Ext03ContractSupport extends AcceptanceHttpSupport {

    @Test
    void idempotencyReturnsOriginalRecordAndRejectsPayloadMismatch() throws Exception {
        String course = login("T1001", "Rbac3@2026", COURSE);
        String path = "/auth/audit-logs";
        JsonNode created = postAs(course, path, entry(88)).expectStatus(201).body();
        JsonNode replay = postAs(course, path, entry(88)).expectStatus(200).body();
        assertThat(id(replay)).isEqualTo(id(created));
        postAs(course, path, entry(91)).expectError(400, "AUDIT_DUPLICATE_CONFLICT");
        JsonNode page = getAs(course, path + "?courseId=cpm-course-918277&type=qa_bb_score").expectStatus(200).body();
        assertThat(page.path("total").asInt(-1)).isEqualTo(1);
        assertThat(page.path("items").get(0).path("after").path("score").asInt()).isEqualTo(88);
    }

    private static Map<String, Object> entry(int score) {
        return Map.of("requestId", "qa-bb-audit-918277", "type", "qa_bb_score", "objectType", "course",
                "objectId", "918277", "target", "score", "before", Map.of("score", 70), "after", Map.of("score", score));
    }
}
