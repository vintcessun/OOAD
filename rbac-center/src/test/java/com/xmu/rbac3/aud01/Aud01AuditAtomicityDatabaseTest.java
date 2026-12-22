package com.xmu.rbac3.aud01;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.xmu.rbac3.shared.AuditRollbackDatabaseSupport;
import com.xmu.rbac3.shared.DatabaseWriteProbe;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=10",
    "spring.datasource.url=jdbc:h2:mem:rbac3_audit_atomicity;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(DatabaseWriteProbe.class)
class Aud01AuditAtomicityDatabaseTest extends AuditRollbackDatabaseSupport {

    @Test
    void rejectsBusinessChangeWhenTheSuccessAuditCannotBeStored() throws Exception {
        String admin = admin();
        String code = "QA_AUD01_ATOMIC";
        String event = "ROLE_CREATED";
        Long originalAudits = successAuditCount(event);
        rejectAuditAfterBusinessWrites(event, () -> assertThat(rolesWithCode(code)).isEqualTo(1L), admin,
                post(ROLES), Map.of("code", code, "name", code));

        assertThat(rolesWithCode(code)).isZero();
        assertThat(successAuditCount(event)).isEqualTo(originalAudits);
        role(admin, code);
        assertThat(rolesWithCode(code)).isEqualTo(1L);
        assertThat(successAuditCount(event)).isEqualTo(originalAudits + 1);
    }

    private Long rolesWithCode(String code) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_role WHERE code=?", Long.class, code);
    }
}
