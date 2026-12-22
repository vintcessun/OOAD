package com.xmu.rbac3.id03;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.xmu.rbac3.shared.AuditRollbackDatabaseSupport;
import com.xmu.rbac3.shared.DatabaseWriteProbe;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(properties = {
    "app.backend-strategy=ddd", "spring.data.redis.database=0",
    "spring.datasource.url=jdbc:h2:mem:rbac3_password_session;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(DatabaseWriteProbe.class)
class Id03PasswordSessionDatabaseTest extends AuditRollbackDatabaseSupport {

    private static final String PASSWORD_PATH = "/auth/me/password";
    private static final String PASSWORD_EVENT = "USER_SELF_PASSWORD_CHANGE";
    private static final String NEW_PASSWORD = "QaId03Password!42";

    @Test
    void rollsBackPasswordAndCrossSystemSessionRevocationThenCommitsBothOnRetry() throws Exception {
        String username = "qa-id03-password-transaction";
        long userId = createAccountWithBothSystems(username, true);
        String center = login(username, INITIAL_PASSWORD, CENTER);
        String course = login(username, INITIAL_PASSWORD, COURSE);
        PasswordState before = passwordState(userId);
        assertThat(before.mustChangePassword()).isTrue();
        assertThat(activeSessionCount(userId)).isEqualTo(2L);
        Long audits = successAuditCount(PASSWORD_EVENT);
        var change = Map.of("oldPassword", INITIAL_PASSWORD, "newPassword", NEW_PASSWORD);

        rejectAuditAfterBusinessWrites(PASSWORD_EVENT, () -> {
            assertPasswordChange(before, passwordState(userId));
            assertThat(activeSessionCount(userId)).isZero();
        }, center, put(PASSWORD_PATH), change);

        PasswordState restored = passwordState(userId);
        assertThat(restored.passwordHash().equals(before.passwordHash())).isTrue();
        assertThat(restored.tokenVersion()).isEqualTo(before.tokenVersion());
        assertThat(restored.mustChangePassword()).isTrue();
        assertThat(activeSessionCount(userId)).isEqualTo(2L);
        assertThat(successAuditCount(PASSWORD_EVENT)).isEqualTo(audits);
        getAs(center, "/auth/me").expectStatus(200);
        getAs(course, "/auth/me").expectStatus(200);

        putAs(center, PASSWORD_PATH, change).expectStatus(204);
        assertPasswordChange(before, passwordState(userId));
        assertThat(activeSessionCount(userId)).isZero();
        assertThat(successAuditCount(PASSWORD_EVENT)).isEqualTo(audits + 1);
        getAs(center, "/auth/me").expectStatus(401);
        getAs(course, "/auth/me").expectStatus(401);
        loginResult(username, INITIAL_PASSWORD, COURSE).expectStatus(401);
        getAs(login(username, NEW_PASSWORD, COURSE), "/auth/me").expectStatus(200);
    }

    @Test
    void logoutPersistsOnlyTheSelectedSessionAndTokenRevocation() throws Exception {
        String username = "qa-id03-one-logout";
        long userId = createAccountWithBothSystems(username, false);
        String center = login(username, INITIAL_PASSWORD, CENTER);
        String course = login(username, INITIAL_PASSWORD, COURSE);
        Long version = passwordState(userId).tokenVersion();
        String subject = jdbc.queryForObject("SELECT subject FROM sys_user WHERE id=?", String.class, userId);

        postAs(course, "/auth/logout", null).expectStatus(204);

        assertThat(jdbc.queryForMap("""
                SELECT s.code, ss.status FROM sys_session ss
                JOIN sys_system s ON s.id=ss.system_id
                WHERE ss.user_id=? AND s.code=?
                """, userId, COURSE)).containsEntry("status", "REVOKED");
        assertThat(activeSessionCount(userId)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_token_revocation WHERE subject=?", Long.class, subject))
                .isEqualTo(1L);
        assertThat(passwordState(userId).tokenVersion()).isEqualTo(version);
        getAs(center, "/auth/me").expectStatus(200);
        getAs(course, "/auth/me").expectStatus(401);
    }

    private long createAccountWithBothSystems(String username, boolean mustChangePassword) throws Exception {
        String admin = admin();
        long userId = id(postAs(admin, USERS, Map.of("username", username, "name", username,
                "initialPassword", INITIAL_PASSWORD, "departmentId", rootDepartment(admin),
                "mustChangePassword", mustChangePassword)).expectStatus(201).data());
        long roleId = id(role(admin, username.replace('-', '_').toUpperCase(Locale.ROOT)));
        grant(admin, roleId, CENTER, "LOGIN");
        grant(admin, roleId, COURSE, "LOGIN");
        assign(admin, userId, roleId);
        return userId;
    }

    private PasswordState passwordState(long userId) {
        return jdbc.queryForObject("SELECT password_hash, token_version, must_change_password FROM sys_user WHERE id=?",
                (row, index) -> new PasswordState(row.getString(1), row.getLong(2), row.getBoolean(3)), userId);
    }

    private static void assertPasswordChange(PasswordState before, PasswordState after) {
        assertThat(after.passwordHash().equals(before.passwordHash())).isFalse();
        assertThat(after.tokenVersion()).isEqualTo(before.tokenVersion() + 1);
        assertThat(after.mustChangePassword()).isFalse();
    }

    private record PasswordState(String passwordHash, long tokenVersion, boolean mustChangePassword) {}
}
