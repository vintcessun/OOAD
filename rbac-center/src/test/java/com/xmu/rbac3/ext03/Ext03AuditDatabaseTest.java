package com.xmu.rbac3.ext03;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import com.xmu.rbac3.shared.DatabaseWriteProbe;
import com.xmu.rbac3.shared.TransactionTestDatabase;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=9",
    "spring.datasource.url=jdbc:h2:mem:rbac3_external_audit_tx;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(DatabaseWriteProbe.class)
class Ext03AuditDatabaseTest extends AcceptanceHttpSupport {

    private static final String AUDIT = "/auth/audit-logs";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DatabaseWriteProbe writes;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TransactionTestDatabase.useLocalMySqlIfRequested(registry, "ooad_test_ext03");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentRequestsWithTheSameIdConvergeOnOneCommittedRow(boolean differentPayload) throws Exception {
        String requestId = differentPayload ? "qa-ext03-race-different" : "qa-ext03-race-identical";
        String token = login("T1001", "Rbac3@2026", COURSE);
        var bothReadyToInsert = new CyclicBarrier(2);
        var attempts = new AtomicInteger();
        writes.beforeFlush(entity -> {
            if (entity instanceof AuditLogEntity row && requestId.equals(row.getRequestId())) {
                attempts.incrementAndGet();
                bothReadyToInsert.await(10, TimeUnit.SECONDS);
            }
        });

        List<Response> responses;
        try (var threads = Executors.newFixedThreadPool(2)) {
            var left = threads.submit(() -> postAs(token, AUDIT, entry(requestId, 88)));
            var right = threads.submit(() -> postAs(token, AUDIT, entry(requestId, differentPayload ? 91 : 88)));
            responses = List.of(left.get(20, TimeUnit.SECONDS), right.get(20, TimeUnit.SECONDS));
        } finally {
            writes.reset();
        }

        assertThat(attempts).hasValue(2);
        assertThat(responses).extracting(Response::status).containsExactlyInAnyOrder(201, differentPayload ? 400 : 200);
        Response created = responses.stream().filter(result -> result.status() == 201).findFirst().orElseThrow();
        long firstId = id(created.body());
        int winningScore = created.body().path("after").path("score").asInt(-1);
        assertThat(winningScore).isIn(88, differentPayload ? 91 : 88);
        Response second = responses.stream().filter(result -> result.status() != 201).findFirst().orElseThrow();
        if (differentPayload) {
            second.expectError(400, "AUDIT_DUPLICATE_CONFLICT");
        } else {
            assertThat(id(second.body())).isEqualTo(firstId);
        }
        assertThat(jdbc.queryForList("SELECT id FROM sys_audit_log WHERE request_id=?", Long.class, requestId))
                .containsExactly(firstId);
        assertThat(jdbc.queryForObject("SELECT after_json FROM sys_audit_log WHERE request_id=?", String.class, requestId))
                .isEqualTo("{\"score\":" + winningScore + "}");
    }

    private static Map<String, Object> entry(String requestId, int score) {
        return Map.of("requestId", requestId, "type", "qa_ext03_score", "objectType", "course",
                "objectId", "92003", "target", "score", "before", Map.of("score", 70), "after", Map.of("score", score));
    }
}
