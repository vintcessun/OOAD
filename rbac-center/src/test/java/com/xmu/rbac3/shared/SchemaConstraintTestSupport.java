package com.xmu.rbac3.shared;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=15",
    "spring.datasource.url=jdbc:h2:mem:rbac3_schema_checks;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
public abstract class SchemaConstraintTestSupport extends AcceptanceHttpSupport {

    @Autowired protected JdbcTemplate jdbc;

    protected void assertSqlConstraintRejects(String constraint, String sql, Object... arguments) {
        assertThatThrownBy(() -> jdbc.update(sql, arguments)).isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().hasMessageMatching("(?is).*" + constraint + ".*");
    }
}
