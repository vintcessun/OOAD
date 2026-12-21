package com.xmu.rbac3.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.Transactional;

/** 范式一（{@code structured} 结构化设计）全链路等价契约验证。 */
@SpringBootTest(properties = {
    "app.backend-strategy=structured",
    "spring.data.redis.database=1",
    "spring.datasource.url=jdbc:h2:mem:rbac3_structured;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
class StructuredEquivalenceContractTest extends AbstractThreeParadigmEquivalenceContractTest {

    @Override
    protected String expectedStrategyName() {
        return "structured";
    }

    /** 回滚隔离模拟旧库，验证新路由只随原有 USER_EDIT 授权生效，重复迁移不重复推进缓存版本。 */
    @Test
    @Transactional
    void passwordResetMigrationPreservesExistingGrants() {
        String version = "SELECT system_grant_version FROM sys_system WHERE code = 'rbac-center'";
        String bindings = """
                SELECT u.code FROM sys_ui_api_mapping m
                JOIN sys_ui_resource u ON u.id = m.ui_resource_id
                JOIN sys_api_operation a ON a.id = m.api_operation_id
                JOIN sys_system s ON s.id = a.system_id
                WHERE s.code = 'rbac-center' AND a.operation_id = 'resetUserPassword'
                  AND a.method = 'PUT' AND a.path_template = '/api/v1/users/{userId}/password'
                  AND a.access_policy = 'PROTECTED' AND a.enabled = TRUE
                """;
        assertThat(jdbcTemplate.queryForList(bindings, String.class)).containsExactly("USER_EDIT");
        jdbcTemplate.update("DELETE FROM sys_ui_api_mapping WHERE api_operation_id IN " +
                "(SELECT id FROM sys_api_operation WHERE operation_id = 'resetUserPassword')");
        jdbcTemplate.update("DELETE FROM sys_api_operation WHERE operation_id = 'resetUserPassword'");
        long initial = jdbcTemplate.queryForObject(version, Long.class);
        ResourceDatabasePopulator migration = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V2__reset_user_password.sql"));
        migration.execute(jdbcTemplate.getDataSource());
        migration.execute(jdbcTemplate.getDataSource());
        assertThat(jdbcTemplate.queryForList(bindings, String.class)).containsExactly("USER_EDIT");
        assertThat(jdbcTemplate.queryForObject(version, Long.class)).isEqualTo(initial + 1);
    }
}
