package com.xmu.rbac3.blackbox.id02;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.blackbox.AcceptanceHttpTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class Id02BlackBoxTest extends AcceptanceHttpTest {

    @Test
    void rejects73ByteLoginAndLocksAtFifthIncorrectPassword() throws Exception {
        String admin = admin();
        String username = "qa-bb-lock";
        long user = id(user(admin, username, rootDepartment(admin)));
        long role = id(role(admin, "QA_BB_LOCK"));
        grant(admin, role, CENTER, "LOGIN");
        assign(admin, user, role);
        loginResult(username, "Aa1!" + "课".repeat(23), CENTER).expectError(400, "INVALID_ARGUMENT");
        for (int attempt = 1; attempt < 5; attempt++) {
            loginResult(username, "Incorrect!42", CENTER).expectStatus(401);
        }
        loginResult(username, "Incorrect!42", CENTER).expectError(423, "ACCOUNT_LOCKED");
        loginResult(username, INITIAL_PASSWORD, CENTER).expectError(423, "ACCOUNT_LOCKED");
    }

    @Test
    void signsInWithASingleSystemAndRejectsAnAmbiguousTarget() throws Exception {
        postAs(null, "/auth/login", Map.of("username", "admin", "password", "Rbac3@2026",
                "systemCode", CENTER, "systems", List.of(COURSE))).expectError(400, "INVALID_ARGUMENT");
        assertThat(getAs(admin(), "/auth/me").expectStatus(200).body().path("subject").asText()).isNotBlank();
    }
}
