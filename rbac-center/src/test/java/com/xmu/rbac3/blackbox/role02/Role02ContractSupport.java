package com.xmu.rbac3.blackbox.role02;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import org.junit.jupiter.api.Test;

abstract class Role02ContractSupport extends AcceptanceHttpSupport {

    @Test
    void rejectsMissingEmptyAndStaleTagsWithoutOverwritingFirstSave() throws Exception {
        String first = admin();
        String secondUsername = "qa-bb-grants-second-admin";
        long secondUser = id(user(first, secondUsername, rootDepartment(first)));
        JsonNode roles = getAs(first, "/api/v1/role-hierarchy").expectStatus(200).data().path("roles");
        assign(first, secondUser, id(find(roles, "code", "SUPER_ADMIN")));
        String second = login(secondUsername, INITIAL_PASSWORD, CENTER);
        assertThat(getAs(first, "/auth/me").expectStatus(200).body().path("subject").asText())
                .isNotBlank().isNotEqualTo(getAs(second, "/auth/me").expectStatus(200).body().path("subject").asText());
        String system = "qa-bb-grants";
        system(first, system);
        long role = id(role(first, "QA_BB_GRANTS"));
        long login = id(find(catalog(first, system).path("uiNodes"), "code", "LOGIN"));
        String path = grantPath(role, system);
        String initial = getAs(first, path).expectStatus(200).etag();
        assertThat(initial).isNotBlank().isEqualTo(getAs(second, path).expectStatus(200).etag());

        replaceGrants(first, system, role, null, List.of(login)).expectError(412, "PRECONDITION_FAILED");
        replaceGrants(first, system, role, "", List.of(login)).expectError(412, "PRECONDITION_FAILED");
        Response unchanged = getAs(first, path).expectStatus(200);
        assertThat(unchanged.data().path("directUiResourceIds")).isEmpty();
        assertThat(unchanged.etag()).isEqualTo(initial);
        String saved = replaceGrants(first, system, role, initial, List.of(login)).expectStatus(200).etag();
        assertThat(saved).isNotBlank().isNotEqualTo(initial);
        replaceGrants(second, system, role, initial, List.of()).expectError(412, "PRECONDITION_FAILED");
        Response actual = getAs(second, path).expectStatus(200);
        assertThat(actual.etag()).isEqualTo(saved);
        assertThat(actual.data().path("directUiResourceIds")).extracting(JsonNode::asLong).containsExactly(login);
    }

    @Test
    void refusesDirectoryAsDirectGrant() throws Exception {
        String admin = admin();
        String system = "qa-bb-grant-directory";
        system(admin, system);
        long role = id(role(admin, "QA_BB_GRANT_DIRECTORY"));
        long root = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        long dir = id(ui(admin, system, root, "QA_BB_FOLDER", "DIRECTORY"));
        String path = grantPath(role, system);
        String tag = getAs(admin, path).expectStatus(200).etag();
        replaceGrants(admin, system, role, tag, List.of(root, dir)).expectError(400, "INVALID_ARGUMENT");
        Response snapshot = getAs(admin, path).expectStatus(200);
        assertThat(snapshot.etag()).isEqualTo(tag);
        assertThat(snapshot.data().path("directUiResourceIds")).isEmpty();
    }
}
