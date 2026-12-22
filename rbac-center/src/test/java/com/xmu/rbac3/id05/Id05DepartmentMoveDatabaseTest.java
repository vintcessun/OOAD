package com.xmu.rbac3.id05;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.xmu.rbac3.shared.AuditRollbackDatabaseSupport;
import com.xmu.rbac3.shared.DatabaseWriteProbe;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=11",
    "spring.datasource.url=jdbc:h2:mem:rbac3_department_move;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(DatabaseWriteProbe.class)
class Id05DepartmentMoveDatabaseTest extends AuditRollbackDatabaseSupport {

    @Test
    void rollsBackDepartmentRolesAndSessionWhenTheLastWriteFails() throws Exception {
        String admin = admin();
        long root = rootDepartment(admin);
        long original = id(department(admin, root, "QA_ID05_ORIGINAL"));
        long target = id(department(admin, root, "QA_ID05_TARGET"));
        String username = "qa-id05-transaction";
        long member = id(user(admin, username, original));
        long role = id(role(admin, "QA_ID05_TX"));
        grant(admin, role, CENTER, "LOGIN");
        assign(admin, member, role);
        String token = login(username, INITIAL_PASSWORD, CENTER);
        Map<String, Object> originalUser = userVersionsAndDepartment(member);
        assertThat(originalUser).containsEntry("department_id", original);
        assertThat(directRoleCount(member, role)).isEqualTo(1L);
        assertThat(activeSessionCount(member)).isEqualTo(1L);

        String path = USERS + "/" + member + "/department";
        String event = "USER_DEPARTMENT_MOVED";
        Long originalAudits = successAuditCount(event);
        rejectAuditAfterBusinessWrites(event, () -> {
            assertThat(userVersionsAndDepartment(member)).containsEntry("department_id", target);
            assertThat(directRoleCount(member, role)).isZero();
            assertThat(activeSessionCount(member)).isZero();
        }, admin, put(path), Map.of("targetDepartmentId", target, "version", originalUser.get("version")));

        assertThat(userVersionsAndDepartment(member)).isEqualTo(originalUser);
        assertThat(directRoleCount(member, role)).isEqualTo(1L);
        assertThat(activeSessionCount(member)).isEqualTo(1L);
        assertThat(successAuditCount(event)).isEqualTo(originalAudits);
        getAs(token, "/auth/me").expectStatus(200);
    }
}
