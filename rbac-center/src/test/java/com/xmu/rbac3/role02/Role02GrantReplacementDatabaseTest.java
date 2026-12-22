package com.xmu.rbac3.role02;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.xmu.rbac3.shared.AuditRollbackDatabaseSupport;
import com.xmu.rbac3.shared.DatabaseWriteProbe;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=14",
    "spring.datasource.url=jdbc:h2:mem:rbac3_grant_replacement;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(DatabaseWriteProbe.class)
class Role02GrantReplacementDatabaseTest extends AuditRollbackDatabaseSupport {

    @Test
    void preservesGrantsAndVersionWhenTheLastWriteFails() throws Exception {
        String admin = admin();
        String system = "qa-role02-rollback";
        long systemId = id(system(admin, system));
        long login = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        long menu = id(ui(admin, system, login, "QA_ROLE02_MENU", "MENU"));
        long role = id(role(admin, "QA_ROLE02_TX"));
        grant(admin, role, system, "LOGIN");
        String path = grantPath(role, system);
        String etag = getAs(admin, path).expectStatus(200).etag();
        Long originalVersion = closureVersion(role);
        assertThat(directGrants(role, systemId)).containsExactly(login);

        String event = "ROLE_UI_GRANTS_REPLACED";
        Long originalAudits = successAuditCount(event);
        rejectAuditAfterBusinessWrites(event, () -> {
            assertThat(directGrants(role, systemId)).containsExactlyInAnyOrder(login, menu);
            assertThat(closureVersion(role)).isGreaterThan(originalVersion);
        }, admin, put(path).header(HttpHeaders.IF_MATCH, etag), Map.of("uiResourceIds", List.of(login, menu)));

        assertThat(directGrants(role, systemId)).containsExactly(login);
        assertThat(closureVersion(role)).isEqualTo(originalVersion);
        assertThat(getAs(admin, path).expectStatus(200).etag()).isEqualTo(etag);
        assertThat(successAuditCount(event)).isEqualTo(originalAudits);
    }

    private List<Long> directGrants(long roleId, long systemId) {
        return jdbc.queryForList("SELECT ui_resource_id FROM sys_role_ui_resource WHERE role_id=? AND system_id=?",
                Long.class, roleId, systemId);
    }

    private Long closureVersion(long roleId) {
        return jdbc.queryForObject("SELECT closure_version FROM sys_role WHERE id=?", Long.class, roleId);
    }
}
