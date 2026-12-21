package com.xmu.rbac3.blackbox.res02;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Res02ContractSupport extends AcceptanceHttpSupport {

    @Test
    void rejectsInvalidManifestWithoutKeepingTheEarlierValidRow() throws Exception {
        String admin = admin();
        String system = "qa-bb-manifest";
        system(admin, system);
        JsonNode before = catalog(admin, system);
        Map<String, Object> draft = Map.of(
                "uiResources", List.of(Map.of("code", "QA_BB_VALID_NODE", "type", "MENU", "parentCode", "LOGIN",
                        "labelZh", "可创建的菜单", "status", "ENABLED")),
                "apiOperations", List.of(Map.of("operationId", "qaBbManifestRead", "method", "GET", "pathTemplate", "/reports",
                        "accessPolicy", "PROTECTED", "boundUiCodes", List.of("QA_BB_MISSING_NODE"))));
        postAs(admin, SYSTEMS + "/" + system + "/manifest/sync", draft).expectStatus(400);
        assertThat(catalog(admin, system)).isEqualTo(before);
    }

    @Test
    void requiresGrantableUiMappingBeforeCreatingAnEnabledProtectedApi() throws Exception {
        String admin = admin();
        String system = "qa-bb-api-mapping";
        system(admin, system);
        long root = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        long directory = id(ui(admin, system, root, "QA_BB_API_DIR", "DIRECTORY"));
        long menu = id(ui(admin, system, root, "QA_BB_API_MENU", "MENU"));
        String path = SYSTEMS + "/" + system + "/api-operations";
        postAs(admin, path, operation(directory)).expectError(400, "INVALID_ARGUMENT");
        assertThat(catalog(admin, system).path("apiOperations")).isEmpty();
        JsonNode created = postAs(admin, path, operation(menu)).expectStatus(201).data();
        assertThat(created.path("pathTemplate").asText()).isEqualTo("/reports");
        assertThat(created.path("boundUiResourceIds")).extracting(JsonNode::asLong).containsExactly(menu);
    }

    private static Map<String, Object> operation(long ui) {
        return Map.of("operationId", "qaBbMappedRead", "method", "GET", "pathTemplate", "/reports",
                "accessPolicy", "PROTECTED", "boundUiResourceIds", List.of(ui));
    }
}
