package com.xmu.rbac3.id01;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.xmu.rbac3.shared.AuditRollbackDatabaseSupport;
import com.xmu.rbac3.shared.DatabaseWriteProbe;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=13",
    "spring.datasource.url=jdbc:h2:mem:rbac3_system_registration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(DatabaseWriteProbe.class)
class Id01SystemRegistrationDatabaseTest extends AuditRollbackDatabaseSupport {

    @Test
    void rollsBackRegistrationAndItsDefaultsWhenTheLastWriteFails() throws Exception {
        String admin = admin();
        String code = "qa-id01-init-rollback";
        String event = "SYSTEM_CREATED";
        Long originalAudits = successAuditCount(event);
        var systemId = new AtomicLong();
        rejectAuditAfterBusinessWrites(event, () -> {
            systemId.set(jdbc.queryForObject("SELECT id FROM sys_system WHERE code=?", Long.class, code));
            assertThat(loginRoots(systemId.get())).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_system_constraint_switch WHERE system_id=? AND enabled",
                    Long.class, systemId.get())).isEqualTo(6L);
        }, admin, post(SYSTEMS), Map.of("code", code, "name", code));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_system WHERE code=?", Long.class, code)).isZero();
        assertThat(loginRoots(systemId.get())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_system_constraint_switch WHERE system_id=?",
                Long.class, systemId.get())).isZero();
        assertThat(successAuditCount(event)).isEqualTo(originalAudits);
    }

    private Long loginRoots(long systemId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_ui_resource WHERE system_id=? AND code='LOGIN' AND parent_id IS NULL",
                Long.class, systemId);
    }
}
