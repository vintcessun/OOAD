package com.xmu.rbac3.blackbox.id03;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Id03ContractSupport extends AcceptanceHttpSupport {

    @Test
    void onlyLogsOutOneSessionAndRevokesBothSystemsWhenPasswordActuallyChanges() throws Exception {
        String admin = admin();
        String username = "qa-bb-password";
        JsonNode user = user(admin, username, rootDepartment(admin));
        long role = id(role(admin, "QA_BB_PASSWORD"));
        grant(admin, role, CENTER, "LOGIN");
        grant(admin, role, COURSE, "LOGIN");
        assign(admin, id(user), role);

        String center = login(username, INITIAL_PASSWORD, CENTER);
        String course = login(username, INITIAL_PASSWORD, COURSE);
        postAs(course, "/auth/logout", null).expectStatus(204);
        getAs(course, "/auth/me").expectStatus(401);
        getAs(center, "/auth/me").expectStatus(200);
        String other = login(username, INITIAL_PASSWORD, COURSE);
        for (String rejected : List.of(INITIAL_PASSWORD, "lowercase!")) {
            putAs(center, "/auth/me/password", Map.of("oldPassword", INITIAL_PASSWORD, "newPassword", rejected))
                    .expectError(400, "INVALID_ARGUMENT");
            getAs(center, "/auth/me").expectStatus(200);
            getAs(other, "/auth/me").expectStatus(200);
        }
        String valid = "QaNewPassword!44";
        putAs(center, "/auth/me/password", Map.of("oldPassword", INITIAL_PASSWORD, "newPassword", valid))
                .expectStatus(204);
        getAs(center, "/auth/me").expectStatus(401);
        getAs(other, "/auth/me").expectStatus(401);
        assertThat(getAs(login(username, valid, COURSE), "/auth/me").expectStatus(200)
                .body().path("subject").asText()).isEqualTo(user.path("subject").asText());
    }
}
