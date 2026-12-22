package com.xmu.rbac3.org04;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.xmu.rbac3.shared.AuditRollbackDatabaseSupport;
import com.xmu.rbac3.shared.DatabaseWriteProbe;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=12",
    "spring.datasource.url=jdbc:h2:mem:rbac3_department_admission;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(DatabaseWriteProbe.class)
class Org04RoleAdmissionDatabaseTest extends AuditRollbackDatabaseSupport {

    @Test
    void rollsBackAdmissionAndMemberRevocationsWhenTheLastWriteFails() throws Exception {
        String admin = admin();
        long department = id(department(admin, rootDepartment(admin), "QA_ORG04_TX"));
        String username = "qa-org04-transaction";
        long member = id(user(admin, username, department));
        long role = id(role(admin, "QA_ORG04_TX"));
        grant(admin, role, CENTER, "LOGIN");
        String path = DEPARTMENTS + "/" + department + "/allowed-roles";
        putAs(admin, path, Map.of("roleIds", List.of(role))).expectStatus(200);
        assign(admin, member, role);
        String token = login(username, INITIAL_PASSWORD, CENTER);
        Map<String, Object> originalUser = userVersionsAndDepartment(member);
        assertThat(allowedRoles(department)).containsExactly(role);
        assertThat(directRoleCount(member, role)).isEqualTo(1L);
        assertThat(activeSessionCount(member)).isEqualTo(1L);

        String event = "DEPARTMENT_ALLOWED_ROLES_REPLACED";
        Long originalAudits = successAuditCount(event);
        rejectAuditAfterBusinessWrites(event, () -> {
            assertThat(allowedRoles(department)).isEmpty();
            assertThat(directRoleCount(member, role)).isZero();
            assertThat(activeSessionCount(member)).isZero();
        }, admin, put(path), Map.of("roleIds", List.of()));

        assertThat(allowedRoles(department)).containsExactly(role);
        assertThat(userVersionsAndDepartment(member)).isEqualTo(originalUser);
        assertThat(directRoleCount(member, role)).isEqualTo(1L);
        assertThat(activeSessionCount(member)).isEqualTo(1L);
        assertThat(successAuditCount(event)).isEqualTo(originalAudits);
        getAs(token, "/auth/me").expectStatus(200);
    }

    private List<Long> allowedRoles(long department) {
        return jdbc.queryForList("SELECT role_id FROM sys_department_allowed_role WHERE department_id=?",
                Long.class, department);
    }
}
