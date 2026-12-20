package com.xmu.rbac3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class ConstraintOwnershipMigrationTest {
    @Test
    void upgradePreservesMembershipAndEffectiveStatusAcrossSystems() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:ownership;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V1__rbac3_baseline_schema.sql"),
                new ClassPathResource("db/migration/V2__reset_user_password.sql")).execute(db);
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO sys_system(id,code,name,status) VALUES "
                + "(1,'A','A','ENABLED'),(2,'B','B','DISABLED'),(3,'C','C','ENABLED')");
        jdbc.update("INSERT INTO sys_system_constraint_switch(system_id,category,enabled) VALUES "
                + "(1,'USER_ROLE_MUTUAL_EXCLUSION',TRUE),(2,'USER_ROLE_MUTUAL_EXCLUSION',TRUE),"
                + "(3,'USER_ROLE_MUTUAL_EXCLUSION',FALSE)");
        for (int id = 1; id <= 4; id++) {
            jdbc.update("INSERT INTO sys_constraint_rule(id,system_id,code,name,dimension,kind,scope,status,max_count) "
                    + "VALUES (?,?,?, 'test','USER_ROLE','MUTUAL_EXCLUSION',?,'ENABLED',1)",
                    id, id == 4 ? 1 : id, id == 4 ? "D" : "S", id == 4 ? "DSD" : "SSD");
        }
        jdbc.update("INSERT INTO sys_role(id,code,name,status) VALUES (1,'R','R','ENABLED')");
        jdbc.update("INSERT INTO sys_constraint_role_member VALUES (2,1,'MEMBER')");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V3__constraint_ownership.sql")).execute(db);
        assertThat(jdbc.queryForList("SELECT CONCAT(system_id,code,status) FROM sys_constraint_rule ORDER BY id", String.class))
                .containsExactly("0SENABLED", "0G2_SDISABLED", "0G3_SDISABLED", "1DENABLED");
        assertThat(jdbc.queryForObject("SELECT constraint_id FROM sys_constraint_role_member", Long.class)).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_system_constraint_switch WHERE system_id=0 AND enabled",
                Integer.class)).isEqualTo(3);
        assertThatThrownBy(() -> jdbc.update("UPDATE sys_constraint_rule SET system_id=0 WHERE id=4"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE sys_constraint_rule SET system_id=3 WHERE id=1"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
