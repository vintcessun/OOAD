package com.xmu.rbac3.blackbox.id01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Id01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void registersLoginAndSixSwitchesAndRejectsDuplicateAndStaleSwitch() throws Exception {
        String admin = admin();
        String code = "qa-bb-registry";
        JsonNode system = system(admin, code);
        assertThat(system.path("switches").size()).isEqualTo(6);
        assertThat(system.path("switches")).allSatisfy(value -> assertThat(value.asBoolean()).isTrue());
        assertThat(find(catalog(admin, code).path("uiNodes"), "code", "LOGIN").path("parentId").isNull()).isTrue();
        postAs(admin, SYSTEMS, Map.of("code", code, "name", "duplicate")).expectStatus(409);

        String category = "USER_ROLE_CO_OCCURRENCE";
        long switchVersion = system.path("switchVersions").path(category).asLong(-1);
        assertThat(switchVersion).isGreaterThanOrEqualTo(0);
        String path = SYSTEMS + "/" + id(system) + "/constraint-switches/" + category;
        putAs(admin, path, Map.of("enabled", false, "version", switchVersion)).expectStatus(200);
        putAs(admin, path, Map.of("enabled", true, "version", switchVersion)).expectError(409, "VERSION_CONFLICT");
        JsonNode read = find(getAs(admin, SYSTEMS).expectStatus(200).data(), "code", code);
        assertThat(read.path("switches").path(category).asBoolean()).isFalse();
        putAs(admin, path, Map.of("enabled", true, "version", read.path("switchVersions").path(category).asLong()))
                .expectStatus(200);
        assertThat(find(getAs(admin, SYSTEMS).expectStatus(200).data(), "code", code)
                .path("switches").path(category).asBoolean()).isTrue();
    }
}
