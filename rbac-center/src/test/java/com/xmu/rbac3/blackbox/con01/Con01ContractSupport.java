package com.xmu.rbac3.blackbox.con01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

abstract class Con01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void validatesGlobalSsdOwnershipMemberBoundaryAndDeletionState() throws Exception {
        String admin = admin();
        String system = "qa-bb-con01";
        system(admin, system);
        long a = id(role(admin, "QA_BB_SSD_A"));
        long b = id(role(admin, "QA_BB_SSD_B"));
        String global = SYSTEMS + "/_global/constraints";
        postAs(admin, global, ssd(List.of(a))).expectError(400, "INVALID_CONSTRAINT_DEFINITION");
        postAs(admin, SYSTEMS + "/" + system + "/constraints", ssd(List.of(a, b)))
                .expectError(400, "INVALID_CONSTRAINT_DEFINITION");
        JsonNode created = postAs(admin, global, ssd(List.of(a, b))).expectStatus(201).data();
        String item = "/api/v1/constraints/" + id(created);
        deleteAs(admin, item).expectError(409, "CONSTRAINT_ACTIVE_DELETE_FORBIDDEN");
        putAs(admin, item + "/status", Map.of("status", "DISABLED", "version", version(created))).expectStatus(200);
        deleteAs(admin, item).expectStatus(204);
        assertThat(values(getAs(admin, global).expectStatus(200).data().path("rules"), "code"))
                .doesNotContain("QA_BB_SSD");
    }

    @Test
    void limitsRoleHoldersAndKeepsSecondUsersAssignmentsUnchanged() throws Exception {
        String admin = admin();
        long role = id(role(admin, "QA_BB_HOLDER_ROLE"));
        long root = rootDepartment(admin);
        long first = id(user(admin, "qa-bb-holder-one", root));
        long second = id(user(admin, "qa-bb-holder-two", root));
        JsonNode rule = createRule(admin, "_global", "ROLE_HOLDER_COUNT", "CARDINALITY",
                Map.of("targetRoleId", role, "maxCount", 1));
        try {
            assign(admin, first, role);
            putAs(admin, USERS + "/" + second + "/roles", Map.of("roleIds", List.of(role)))
                    .expectError(409, "CONSTRAINT_VIOLATION");
            assertThat(getAs(admin, USERS + "/" + second).expectStatus(200).data().path("directRoles")).isEmpty();
        } finally {
            removeRule(admin, rule);
        }
    }

    @Test
    void allowsExactUserRoleCountAndRejectsOneOverTheLimit() throws Exception {
        String admin = admin();
        long userId = id(user(admin, "qa-bb-counted-user", rootDepartment(admin)));
        int maximum = 12;
        List<Long> roles = new ArrayList<>();
        for (int i = 1; i <= maximum + 1; i++) roles.add(id(role(admin, "QA_BB_USER_COUNT_" + i)));
        JsonNode rule = createRule(admin, "_global", "USER_ROLE_COUNT", "CARDINALITY", Map.of("maxCount", maximum));
        String path = USERS + "/" + userId;
        try {
            putAs(admin, path + "/roles", Map.of("roleIds", roles.subList(0, maximum))).expectStatus(200);
            putAs(admin, path + "/roles", Map.of("roleIds", roles)).expectError(409, "CONSTRAINT_VIOLATION");
            assertThat(getAs(admin, path).expectStatus(200).data().path("directRoles")).hasSize(maximum);
        } finally {
            removeRule(admin, rule);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SSD", "STATIC_CO"})
    void enforcesGlobalRoleCombinationsOnAssignment(String scope) throws Exception {
        String admin = admin();
        long a = id(role(admin, "QA_BB_" + scope + "_FIRST"));
        long b = id(role(admin, "QA_BB_" + scope + "_SECOND"));
        long member = id(user(admin, "qa-bb-global-" + scope.toLowerCase(java.util.Locale.ROOT), rootDepartment(admin)));
        boolean mutual = scope.equals("SSD");
        JsonNode rule = createRule(admin, "_global", scope, mutual ? "MUTUAL_EXCLUSION" : "CO_OCCURRENCE",
                mutual ? Map.of("memberRoleIds", List.of(a, b), "maxCount", 1)
                        : Map.of("antecedentRoleId", a, "consequentRoleIds", List.of(b)));
        String path = USERS + "/" + member + "/roles";
        try {
            putAs(admin, path, Map.of("roleIds", mutual ? List.of(a, b) : List.of(a)))
                    .expectError(409, "CONSTRAINT_VIOLATION");
            assertThat(getAs(admin, USERS + "/" + member).expectStatus(200).data().path("directRoles")).isEmpty();
            putAs(admin, path, Map.of("roleIds", mutual ? List.of(a) : List.of(a, b))).expectStatus(200);
        } finally {
            removeRule(admin, rule);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SESSION_ROLE_COUNT", "DSD", "DYNAMIC_CO"})
    void enforcesEachSystemScopedUserRoleRuleOnExplicitLogin(String scope) throws Exception {
        String admin = admin();
        String system = "qa-bb-" + scope.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        system(admin, system);
        long a = id(role(admin, "QA_BB_" + scope + "_FIRST"));
        long b = id(role(admin, "QA_BB_" + scope + "_SECOND"));
        grant(admin, a, system, "LOGIN");
        grant(admin, b, system, "LOGIN");
        String username = system + "-user";
        long member = id(user(admin, username, rootDepartment(admin)));
        assign(admin, member, a, b);
        String kind = switch (scope) {
            case "DSD" -> "MUTUAL_EXCLUSION";
            case "DYNAMIC_CO" -> "CO_OCCURRENCE";
            default -> "CARDINALITY";
        };
        Map<String, ?> fields = switch (scope) {
            case "DSD" -> Map.of("memberRoleIds", List.of(a, b), "maxCount", 1);
            case "DYNAMIC_CO" -> Map.of("antecedentRoleId", a, "consequentRoleIds", List.of(b));
            default -> Map.of("maxCount", 1);
        };
        createRule(admin, system, scope, kind, fields);
        boolean coOccurrence = scope.equals("DYNAMIC_CO");
        explicitLogin(username, system, coOccurrence ? List.of(a) : List.of(a, b))
                .expectError(409, "SESSION_CONSTRAINT_VIOLATION");
        explicitLogin(username, system, coOccurrence ? List.of(a, b) : List.of(a)).expectStatus(200);
    }

    private Response explicitLogin(String username, String system, List<Long> roles) throws Exception {
        return postAs(null, "/auth/login", Map.of("username", username, "password", INITIAL_PASSWORD,
                "systemCode", system, "activeRoleIds", roles));
    }

    private JsonNode createRule(String admin, String system, String scope, String kind, Map<String, ?> fields)
            throws Exception {
        Map<String, Object> draft = new LinkedHashMap<>(Map.of("code", "QA_BB_CASE_" + scope, "name", scope,
                "dimension", "USER_ROLE", "kind", kind, "scope", scope));
        draft.putAll(fields);
        return postAs(admin, SYSTEMS + "/" + system + "/constraints", draft).expectStatus(201).data();
    }

    private void removeRule(String admin, JsonNode rule) throws Exception {
        String path = "/api/v1/constraints/" + id(rule);
        putAs(admin, path + "/status", Map.of("status", "DISABLED", "version", version(rule))).expectStatus(200);
        deleteAs(admin, path).expectStatus(204);
    }

    private static Map<String, Object> ssd(List<Long> members) {
        return Map.of("code", "QA_BB_SSD", "name", "global separation", "dimension", "USER_ROLE",
                "kind", "MUTUAL_EXCLUSION", "scope", "SSD", "maxCount", 1, "memberRoleIds", members);
    }
}
