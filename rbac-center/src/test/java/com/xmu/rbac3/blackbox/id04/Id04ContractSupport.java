package com.xmu.rbac3.blackbox.id04;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Id04ContractSupport extends AcceptanceHttpSupport {

    @Test
    void editsOrdinaryUserWithVersionAndReadsOnlySupportedLifecycleStates() throws Exception {
        String admin = admin();
        String username = "qa-bb-user";
        long root = rootDepartment(admin);
        JsonNode user = user(admin, username, root);
        postAs(admin, USERS, Map.of("username", username, "name", "duplicate",
                "departmentId", root, "initialPassword", INITIAL_PASSWORD)).expectStatus(409);
        String path = USERS + "/" + id(user);
        JsonNode renamed = putAs(admin, path, Map.of("name", "更新后的测试账号", "version", version(user)))
                .expectStatus(200).data();
        putAs(admin, path, Map.of("name", "旧页面修改", "version", version(user)))
                .expectError(409, "VERSION_CONFLICT");
        assertThat(getAs(admin, path).expectStatus(200).data().path("name").asText()).isEqualTo("更新后的测试账号");
        JsonNode stopped = putAs(admin, path + "/status", Map.of("status", "DISABLED", "version", version(renamed)))
                .expectStatus(200).data();
        assertThat(stopped.path("status").asText()).isEqualTo("DISABLED");
        putAs(admin, path + "/status", Map.of("status", "ACTIVE", "version", version(stopped))).expectStatus(200);
        deleteAs(admin, path).expectStatus(204);
        assertThat(getAs(admin, USERS + "?keyword=" + username).expectStatus(200).data().path("items")).isEmpty();
    }
}
