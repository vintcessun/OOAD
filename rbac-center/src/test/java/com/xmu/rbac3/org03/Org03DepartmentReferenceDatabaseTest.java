package com.xmu.rbac3.org03;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.shared.SchemaConstraintTestSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

class Org03DepartmentReferenceDatabaseTest extends SchemaConstraintTestSupport {

    @Test
    void databaseRetainsDepartmentWithAHistoricUserReference() throws Exception {
        String admin = admin();
        var department = department(admin, rootDepartment(admin), "QA_ORG03_HISTORY");
        long departmentId = id(department);
        long formerMember = id(user(admin, "qa-org03-history", departmentId));
        deleteAs(admin, USERS + "/" + formerMember).expectStatus(204);
        putAs(admin, DEPARTMENTS + "/" + departmentId + "/status",
                Map.of("status", "DISABLED", "version", version(department))).expectStatus(200);

        assertSqlConstraintRejects("fk_user_dept", "DELETE FROM sys_department WHERE id=?", departmentId);
        assertThat(jdbc.queryForObject("SELECT status FROM sys_department WHERE id=?", String.class, departmentId))
                .isEqualTo("DISABLED");
        assertThat(jdbc.queryForMap("SELECT department_id, status FROM sys_user WHERE id=?", formerMember))
                .containsEntry("department_id", departmentId).containsEntry("status", "DELETED");
    }
}
