package com.xmu.rbac3.blackbox.id02;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

abstract class Id02ContractSupport extends AcceptanceHttpSupport {

    @ParameterizedTest
    @ValueSource(ints = {71, 72})
    void acceptsValidUtf8PasswordsAtAndImmediatelyBelowLimit(int byteLength) throws Exception {
        String admin = admin();
        String username = "qa-bb-password-" + byteLength;
        String password = "Aa1!" + "课".repeat(22) + "x".repeat(byteLength - 70);
        long userId = id(postAs(admin, USERS, Map.of("username", username, "name", username,
                "departmentId", rootDepartment(admin), "initialPassword", password, "mustChangePassword", false))
                .expectStatus(201).data());
        long roleId = id(role(admin, "QA_BB_PWD_" + byteLength));
        grant(admin, roleId, CENTER, "LOGIN");
        assign(admin, userId, roleId);

        String token = login(username, password, CENTER);
        assertThat(getAs(token, "/auth/me").expectStatus(200).body().path("subject").asText()).isNotBlank();
    }

    @Test
    void successfulLoginResetsConsecutiveFailureCount() throws Exception {
        String admin = admin();
        String username = "qa-bb-reset-login-failures";
        long account = id(user(admin, username, rootDepartment(admin)));
        long roleId = id(role(admin, "QA_BB_RESET_LOGIN_FAILURES"));
        grant(admin, roleId, CENTER, "LOGIN");
        assign(admin, account, roleId);

        for (int attempt = 0; attempt < 4; attempt++) {
            loginResult(username, "Incorrect!42", CENTER).expectStatus(401);
        }
        login(username, INITIAL_PASSWORD, CENTER);
        loginResult(username, "Incorrect!42", CENTER).expectStatus(401);
        login(username, INITIAL_PASSWORD, CENTER);
    }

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
