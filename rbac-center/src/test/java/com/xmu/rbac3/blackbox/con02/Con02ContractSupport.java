package com.xmu.rbac3.blackbox.con02;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

abstract class Con02ContractSupport extends AcceptanceHttpSupport {

    @Test
    void rechecksExistingPermissionCountsAndAllowsACompliantRule() throws Exception {
        String admin = admin();
        String system = "qa-bb-con02";
        system(admin, system);
        long root = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        ui(admin, system, root, "QA_BB_COUNT_MENU", "MENU");
        long role = id(role(admin, "QA_BB_COUNT_ROLE"));
        grant(admin, role, system, "LOGIN", "QA_BB_COUNT_MENU");
        String rules = SYSTEMS + "/" + system + "/constraints";
        postAs(admin, rules, rule(1)).expectError(409, "ROLE_PERMISSION_EXISTING_VIOLATION");
        assertThat(values(getAs(admin, rules).expectStatus(200).data().path("rules"), "code")).doesNotContain("QA_BB_COUNT");
        JsonNode created = postAs(admin, rules, rule(2)).expectStatus(201).data();
        assertThat(created.path("enabled").asBoolean()).isTrue();
        String path = "/api/v1/constraints/" + id(created);
        putAs(admin, path + "/status", Map.of("status", "DISABLED", "version", version(created))).expectStatus(200);
        deleteAs(admin, path).expectStatus(204);
        assertThat(values(getAs(admin, rules).expectStatus(200).data().path("rules"), "code")).doesNotContain("QA_BB_COUNT");
    }

    private static Map<String, Object> rule(int max) {
        return Map.of("code", "QA_BB_COUNT", "name", "permission bounds", "dimension", "ROLE_PERMISSION",
                "kind", "CARDINALITY", "scope", "ROLE_PERMISSION_COUNT", "maxCount", max);
    }

    @Test
    void stopsSecondRoleFromTakingTheLastPermissionSeat() throws Exception {
        String admin = admin();
        String system = "qa-bb-permission-seats";
        system(admin, system);
        long login = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        long menu = id(ui(admin, system, login, "QA_BB_SEAT_MENU", "MENU"));
        long a = id(role(admin, "QA_BB_PA_SEAT"));
        long b = id(role(admin, "QA_BB_PB_SEAT"));
        createRule(admin, system, "PERMISSION_ROLE_COUNT", "CARDINALITY",
                Map.of("targetUiResourceId", menu, "maxCount", 1));
        grant(admin, a, system, "LOGIN", "QA_BB_SEAT_MENU");
        String path = grantPath(b, system);
        String before = getAs(admin, path).expectStatus(200).etag();
        replaceGrants(admin, system, b, before, List.of(login, menu)).expectError(409, "ROLE_PERMISSION_CONSTRAINT_VIOLATION");
        Response after = getAs(admin, path).expectStatus(200);
        assertThat(after.etag()).isEqualTo(before);
        assertThat(after.data().path("directUiResourceIds")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UI_MUTUAL_EXCLUSION", "UI_CO_OCCURRENCE"})
    void rejectsInvalidPermissionCombinationsAndKeepsLastGoodSnapshot(String scope) throws Exception {
        String admin = admin();
        String system = "qa-bb-" + scope.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        system(admin, system);
        long login = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        long a = id(ui(admin, system, login, "QA_BB_ACCESS_A", "MENU"));
        long b = id(ui(admin, system, login, "QA_BB_ACCESS_B", "MENU"));
        long role = id(role(admin, "QA_BB_" + scope));
        boolean mutual = scope.equals("UI_MUTUAL_EXCLUSION");
        createRule(admin, system, scope, mutual ? "MUTUAL_EXCLUSION" : "CO_OCCURRENCE",
                mutual ? Map.of("memberUiResourceIds", List.of(a, b), "maxCount", 1)
                        : Map.of("antecedentUiResourceId", a, "consequentUiResourceIds", List.of(b)));
        String path = grantPath(role, system);
        String initial = getAs(admin, path).expectStatus(200).etag();
        List<Long> permitted = mutual ? List.of(login, a) : List.of(login, a, b);
        String accepted = replaceGrants(admin, system, role, initial, permitted).expectStatus(200).etag();
        replaceGrants(admin, system, role, accepted, mutual ? List.of(login, a, b) : List.of(login, a))
                .expectError(409, "ROLE_PERMISSION_CONSTRAINT_VIOLATION");
        assertThat(getAs(admin, path).expectStatus(200).data().path("directUiResourceIds"))
                .extracting(JsonNode::asLong).containsExactlyInAnyOrderElementsOf(permitted);
    }

    @Test
    void inheritedMutuallyExclusiveButtonsRejectTheSecondEdgeAndPreserveTheFirst() throws Exception {
        String admin = admin();
        String system = "qa-bb-inherited-permissions";
        system(admin, system);
        long login = id(find(catalog(admin, system).path("uiNodes"), "code", "LOGIN"));
        long menu = id(ui(admin, system, login, "QA_BB_INHERIT_MENU", "MENU"));
        long review = id(ui(admin, system, menu, "QA_BB_INHERIT_REVIEW", "BUTTON"));
        long publish = id(ui(admin, system, menu, "QA_BB_INHERIT_PUBLISH", "BUTTON"));
        long senior = id(role(admin, "QA_BB_INHERIT_SENIOR"));
        long reviewer = id(role(admin, "QA_BB_INHERIT_REVIEWER"));
        long publisher = id(role(admin, "QA_BB_INHERIT_PUBLISHER"));
        grant(admin, reviewer, system, "LOGIN", "QA_BB_INHERIT_MENU", "QA_BB_INHERIT_REVIEW");
        grant(admin, publisher, system, "LOGIN", "QA_BB_INHERIT_MENU", "QA_BB_INHERIT_PUBLISH");
        createRule(admin, system, "UI_MUTUAL_EXCLUSION", "MUTUAL_EXCLUSION",
                Map.of("memberUiResourceIds", List.of(review, publish), "maxCount", 1));

        String edges = "/api/v1/role-hierarchy/edges";
        postAs(admin, edges, Map.of("seniorRoleId", senior, "juniorRoleId", reviewer)).expectStatus(201);
        Response rejected = postAs(admin, edges, Map.of("seniorRoleId", senior, "juniorRoleId", publisher))
                .expectError(409, "CONSTRAINT_VIOLATION");
        assertThat(rejected.body().toString()).contains("QA_BB_CASE_UI_MUTUAL_EXCLUSION");
        JsonNode snapshot = getAs(admin, grantPath(senior, system)).expectStatus(200).data();
        assertThat(snapshot.path("effectiveUiResourceIds")).extracting(JsonNode::asLong)
                .contains(review).doesNotContain(publish);
    }

    private void createRule(String admin, String system, String scope, String kind, Map<String, ?> fields)
            throws Exception {
        Map<String, Object> draft = new LinkedHashMap<>(Map.of("code", "QA_BB_CASE_" + scope, "name", scope,
                "dimension", "ROLE_PERMISSION", "kind", kind, "scope", scope));
        draft.putAll(fields);
        postAs(admin, SYSTEMS + "/" + system + "/constraints", draft).expectStatus(201);
    }
}
