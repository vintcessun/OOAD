package com.xmu.rbac3.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import jakarta.servlet.ServletException;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Rejects a specific success audit in the isolated test schema after observing earlier business writes. */
public abstract class AuditRollbackDatabaseSupport extends AcceptanceHttpSupport {

    private static final String REJECTION = "ck_qa_reject_success_audit";

    @Autowired protected JdbcTemplate jdbc;
    @Autowired private DatabaseWriteProbe writes;

    protected void rejectAuditAfterBusinessWrites(String eventType, Runnable verifyBeforeAudit, String token,
            MockHttpServletRequestBuilder request, Object payload) throws Exception {
        var sawBusinessWrites = new AtomicBoolean();
        Long lastAuditId = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM sys_audit_log", Long.class);
        jdbc.execute("ALTER TABLE sys_audit_log ADD CONSTRAINT " + REJECTION
                + " CHECK (id <= " + lastAuditId + " OR event_type <> '" + eventType + "')");
        try {
            writes.beforeAuditSave(entity -> {
                AuditLogEntity audit = (AuditLogEntity) entity;
                if (eventType.equals(audit.getEventType())) {
                    verifyBeforeAudit.run();
                    sawBusinessWrites.set(true);
                }
            });
            Exception failure;
            try {
                var result = perform(token, request, payload);
                status().is5xxServerError().match(result);
                failure = result.getResolvedException();
            } catch (ServletException unresolved) {
                failure = unresolved;
            }
            assertThat(failure).hasRootCauseInstanceOf(SQLException.class)
                    .rootCause().hasMessageMatching("(?is).*" + REJECTION + ".*");
            assertThat(sawBusinessWrites).isTrue();
        } finally {
            writes.reset();
            jdbc.execute("ALTER TABLE sys_audit_log DROP CONSTRAINT " + REJECTION);
        }
    }

    protected Map<String, Object> userVersionsAndDepartment(long userId) {
        return jdbc.queryForMap("""
                SELECT department_id, version, user_role_version, token_version
                FROM sys_user WHERE id=?
                """, userId);
    }

    protected Long directRoleCount(long userId, long roleId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_role WHERE user_id=? AND role_id=?",
                Long.class, userId, roleId);
    }

    protected Long activeSessionCount(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_session WHERE user_id=? AND status='ACTIVE'",
                Long.class, userId);
    }

    protected Long successAuditCount(String eventType) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_audit_log WHERE event_type=? AND result='SUCCESS'",
                Long.class, eventType);
    }
}
