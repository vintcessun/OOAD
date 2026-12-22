package com.xmu.rbac3.res01;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.shared.SchemaConstraintTestSupport;
import org.junit.jupiter.api.Test;

class Res01ResourceTreeDatabaseTest extends SchemaConstraintTestSupport {

    @Test
    void databaseRejectsAParentFromADifferentSystem() throws Exception {
        String admin = admin();
        String first = "qa-resource-db-first";
        String second = "qa-resource-db-second";
        system(admin, first);
        system(admin, second);
        long firstRoot = id(find(catalog(admin, first).path("uiNodes"), "code", "LOGIN"));
        long otherRoot = id(find(catalog(admin, second).path("uiNodes"), "code", "LOGIN"));
        long menu = id(ui(admin, first, firstRoot, "QA_RESOURCE_DB_MENU", "MENU"));

        assertSqlConstraintRejects("fk_ui_parent_same_sys", "UPDATE sys_ui_resource SET parent_id=? WHERE id=?",
                otherRoot, menu);
        assertThat(jdbc.queryForObject("SELECT parent_id FROM sys_ui_resource WHERE id=?", Long.class, menu))
                .isEqualTo(firstRoot);
    }
}
