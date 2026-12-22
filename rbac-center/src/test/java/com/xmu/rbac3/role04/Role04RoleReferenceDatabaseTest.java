package com.xmu.rbac3.role04;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.shared.SchemaConstraintTestSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class Role04RoleReferenceDatabaseTest extends SchemaConstraintTestSupport {

    @Test
    void databaseRejectsDeletionWhileDepartmentStillReferencesTheRole() throws Exception {
        String admin = admin();
        long department = id(department(admin, rootDepartment(admin), "QA_ROLE04_DB"));
        var role = role(admin, "QA_ROLE04_DB");
        long roleId = id(role);
        String admission = DEPARTMENTS + "/" + department + "/allowed-roles";
        putAs(admin, admission, Map.of("roleIds", List.of(roleId))).expectStatus(200);
        putAs(admin, ROLES + "/" + roleId + "/status", Map.of("status", "DISABLED", "version", version(role)))
                .expectStatus(200);

        assertSqlConstraintRejects("fk_dar_role", "DELETE FROM sys_role WHERE id=?", roleId);
        assertThat(jdbc.queryForObject("SELECT status FROM sys_role WHERE id=?", String.class, roleId))
                .isEqualTo("DISABLED");
        assertThat(jdbc.queryForList("SELECT role_id FROM sys_department_allowed_role WHERE department_id=?",
                Long.class, department)).containsExactly(roleId);

        putAs(admin, admission, Map.of("roleIds", List.of())).expectStatus(200);
        deleteAs(admin, ROLES + "/" + roleId).expectStatus(204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_role WHERE id=?", Long.class, roleId)).isZero();
    }
}
