package com.xmu.rbac3.org01;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.shared.SchemaConstraintTestSupport;
import org.junit.jupiter.api.Test;

class Org01DepartmentCodeDatabaseTest extends SchemaConstraintTestSupport {

    @Test
    void databaseEnforcesUniqueDepartmentCodeAcrossParents() throws Exception {
        String admin = admin();
        long root = rootDepartment(admin);
        long otherParent = id(department(admin, root, "QA_ORG01_ALTERNATE"));
        String code = "QA_ORG01_UNIQUE";
        long existing = id(department(admin, root, code));

        assertSqlConstraintRejects("uq_sys_dept_code", """
                INSERT INTO sys_department(parent_id, code, name, path, status)
                VALUES (?, ?, 'Duplicate fixture', '/duplicate/', 'ENABLED')
                """, otherParent, code);
        assertThat(jdbc.queryForList("SELECT id FROM sys_department WHERE code=?", Long.class, code))
                .containsExactly(existing);
    }
}
