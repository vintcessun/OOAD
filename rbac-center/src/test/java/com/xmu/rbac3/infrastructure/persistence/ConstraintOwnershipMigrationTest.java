package com.xmu.rbac3.infrastructure.persistence;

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

    /**
     * 验证 V4 旧库核心管理接口与 UI-API 映射补齐脚本的完整性与幂等性：
     * 模拟仅含早期 10 个核心 UI 节点与旧接口集的存量库（缺少 {@code listSystems}、{@code getSystemResourceCatalog}、
     * {@code getRoleProvenanceDetails}、{@code getSessionProfile}、{@code updateConstraintRule}），
     * 执行 {@code V4__reconcile_core_admin_apis.sql} 后应准确补齐角色授权页与访问约束页所需接口映射并推进 1 次 {@code system_grant_version}；
     * 重复执行 V4 不得报错、不得重复推进版本号，亦不得篡改管理员原有的接口启停状态。
     */
    @Test
    void v4CoreAdminApiReconciliationUpgradesLegacyCatalogIdempotently() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:v4_upgrade;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V1__rbac3_baseline_schema.sql"),
                new ClassPathResource("db/migration/V2__reset_user_password.sql")).execute(db);
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO sys_system(id,code,name,status,system_grant_version) VALUES "
                + "(1,'rbac-center','统一身份与权限中心','ENABLED',5)");
        jdbc.update("INSERT INTO sys_ui_resource(id,system_id,parent_id,type,code,label_zh,description_zh,status,protected_core) VALUES "
                + "(1,1,NULL,'MENU','LOGIN','登录权限中心','登录','ENABLED',TRUE),"
                + "(2,1,1,'DIRECTORY','DIR_GOV','角色与约束治理','目录','ENABLED',TRUE),"
                + "(3,1,2,'MENU','ROLE_HIER_VIEW','角色继承与赋权','角色页','ENABLED',TRUE),"
                + "(4,1,2,'MENU','CONSTRAINT_VIEW','访问约束','约束页','ENABLED',TRUE),"
                + "(5,1,4,'BUTTON','CONSTRAINT_EDIT','创建与启停约束','编辑约束','ENABLED',TRUE),"
                + "(6,1,2,'MENU','AUTHZ_SIM_VIEW','鉴权排查','排查页','ENABLED',TRUE)");
        jdbc.update("INSERT INTO sys_api_operation(id,system_id,operation_id,method,path_template,access_policy,enabled,protected_core) VALUES "
                + "(10,1,'getGlobalRoleHierarchy','GET','/api/v1/role-hierarchy','PROTECTED',TRUE,TRUE),"
                + "(11,1,'createConstraintRule','POST','/api/v1/systems/{systemCode}/constraints','PROTECTED',FALSE,TRUE)");
        jdbc.update("INSERT INTO sys_ui_api_mapping(system_id,ui_resource_id,api_operation_id) VALUES "
                + "(1,3,10),(1,5,11)");

        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V3__constraint_ownership.sql"),
                new ClassPathResource("db/migration/V4__reconcile_core_admin_apis.sql")).execute(db);

        assertThat(jdbc.queryForObject(
                "SELECT system_grant_version FROM sys_system WHERE code='rbac-center'", Long.class))
                .isEqualTo(6L);
        assertThat(jdbc.queryForList(
                "SELECT a.operation_id FROM sys_ui_api_mapping m "
                        + "JOIN sys_ui_resource u ON u.id = m.ui_resource_id "
                        + "JOIN sys_api_operation a ON a.id = m.api_operation_id "
                        + "WHERE u.code = 'ROLE_HIER_VIEW' ORDER BY a.operation_id",
                String.class))
                .containsExactly("getGlobalRoleHierarchy", "getRoleProvenanceDetails", "getSystemResourceCatalog", "listSystems");
        assertThat(jdbc.queryForList(
                "SELECT a.operation_id FROM sys_ui_api_mapping m "
                        + "JOIN sys_ui_resource u ON u.id = m.ui_resource_id "
                        + "JOIN sys_api_operation a ON a.id = m.api_operation_id "
                        + "WHERE u.code = 'CONSTRAINT_VIEW' ORDER BY a.operation_id",
                String.class))
                .containsExactly("getGlobalRoleHierarchy", "getSystemResourceCatalog", "listSystems");
        // updateConstraintRule 继承原 createConstraintRule 的 enabled = FALSE 设置，不擅自越权开启
        assertThat(jdbc.queryForObject(
                "SELECT enabled FROM sys_api_operation WHERE operation_id='updateConstraintRule'", Boolean.class))
                .isFalse();

        // 二次重跑 V4 严格幂等且不再递增 system_grant_version
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V4__reconcile_core_admin_apis.sql")).execute(db);
        assertThat(jdbc.queryForObject(
                "SELECT system_grant_version FROM sys_system WHERE code='rbac-center'", Long.class))
                .isEqualTo(6L);
    }
}
