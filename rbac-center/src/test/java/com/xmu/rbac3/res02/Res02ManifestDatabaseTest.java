package com.xmu.rbac3.res02;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import com.xmu.rbac3.shared.DatabaseWriteProbe;
import com.xmu.rbac3.shared.TransactionTestDatabase;
import jakarta.servlet.ServletException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=8",
    "spring.datasource.url=jdbc:h2:mem:rbac3_manifest_tx;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(DatabaseWriteProbe.class)
class Res02ManifestDatabaseTest extends AcceptanceHttpSupport {

    private static final String SYSTEM = "qa-res02-rollback";
    private static final String REJECTED_OPERATION = "qaRes02RejectedWrite";
    private static final String FAILURE_CONSTRAINT = "ck_res02_test_fail_write";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DatabaseWriteProbe writes;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TransactionTestDatabase.useLocalMySqlIfRequested(registry, "ooad_test_res02");
    }

    @Test
    void databaseFailureAfterEarlierFlushesRollsBackResourcesMappingsVersionAndAudit() throws Exception {
        String admin = admin();
        long systemId = id(system(admin, SYSTEM));
        long login = id(find(catalog(admin, SYSTEM).path("uiNodes"), "code", "LOGIN"));
        ui(admin, SYSTEM, login, "QA_RES02_EXISTING", "MENU");
        var baseline = catalog(admin, SYSTEM);
        Long grantVersion = grantVersion(systemId);
        Long auditCount = manifestAuditCount();
        var manifest = Map.of(
                "uiResources", List.of(uiItem("QA_RES02_EXISTING", "changed"), uiItem("QA_RES02_NEW", "new")),
                "apiOperations", List.of(apiItem("qaRes02FirstWrite", "/first"), apiItem(REJECTED_OPERATION, "/second")));
        String path = SYSTEMS + "/" + SYSTEM + "/manifest/";
        assertThat(postAs(admin, path + "preview", manifest).expectStatus(200).data().path("valid").asBoolean()).isTrue();

        var earlierWritesWereVisible = new AtomicBoolean();
        writes.beforeFlush(entity -> {
            if (!(entity instanceof ApiOperationEntity api) || !REJECTED_OPERATION.equals(api.getOperationId())) {
                return;
            }
            assertThat(jdbc.queryForObject("SELECT label_zh FROM sys_ui_resource WHERE system_id=? AND code=?",
                    String.class, systemId, "QA_RES02_EXISTING")).isEqualTo("changed");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_ui_resource WHERE system_id=? AND code=?",
                    Long.class, systemId, "QA_RES02_NEW")).isEqualTo(1L);
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM sys_ui_api_mapping m
                    JOIN sys_api_operation a ON a.id=m.api_operation_id
                    WHERE a.system_id=? AND a.operation_id=?
                    """, Long.class, systemId, "qaRes02FirstWrite")).isEqualTo(1L);
            earlierWritesWereVisible.set(true);
        });

        jdbc.execute("ALTER TABLE sys_api_operation ADD CONSTRAINT " + FAILURE_CONSTRAINT + " "
                + "CHECK (operation_id <> '" + REJECTED_OPERATION + "')");
        try {
            Exception rejection = syncFailure(admin, path + "sync", manifest);
            assertThat(rejection).hasRootCauseInstanceOf(SQLException.class)
                    .rootCause().hasMessageMatching("(?is).*" + FAILURE_CONSTRAINT + ".*");
        } finally {
            writes.reset();
            jdbc.execute("ALTER TABLE sys_api_operation DROP CONSTRAINT " + FAILURE_CONSTRAINT);
        }

        assertThat(earlierWritesWereVisible).isTrue();
        assertThat(catalog(admin, SYSTEM)).isEqualTo(baseline);
        assertThat(grantVersion(systemId)).isEqualTo(grantVersion);
        assertThat(manifestAuditCount()).isEqualTo(auditCount);
    }

    private Exception syncFailure(String admin, String path, Map<String, ?> manifest) throws Exception {
        try {
            var result = perform(admin, post(path), manifest);
            status().isServiceUnavailable().match(result);
            jsonPath("$.error.code").value("AUTHORIZATION_STATE_UNAVAILABLE").match(result);
            return result.getResolvedException();
        } catch (ServletException unresolved) {
            return unresolved;
        }
    }

    private Long grantVersion(long systemId) {
        return jdbc.queryForObject("SELECT system_grant_version FROM sys_system WHERE id=?", Long.class, systemId);
    }

    private Long manifestAuditCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_audit_log WHERE event_type=? AND object_id=?",
                Long.class, "SYSTEM_MANIFEST_SYNCED", SYSTEM);
    }

    private static Map<String, Object> uiItem(String code, String label) {
        return Map.of("code", code, "parentCode", "LOGIN", "type", "MENU", "labelZh", label, "status", "ENABLED");
    }

    private static Map<String, Object> apiItem(String operationId, String path) {
        return Map.of("operationId", operationId, "method", "GET", "pathTemplate", path,
                "accessPolicy", "PROTECTED", "boundUiCodes", List.of("QA_RES02_NEW"));
    }
}
