package com.xmu.rbac3.blackbox.org03;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Org03ContractSupport extends AcceptanceHttpSupport {

    @Test
    void deletesDisabledEmptyDepartmentButPreservesOneWithHistory() throws Exception {
        String admin = admin();
        long root = rootDepartment(admin);
        JsonNode empty = department(admin, root, "QA_BB_ORG_EMPTY");
        JsonNode historical = department(admin, root, "QA_BB_ORG_HISTORICAL");
        long deleted = id(user(admin, "qa-bb-deleted", id(historical)));
        deleteAs(admin, USERS + "/" + deleted).expectStatus(204);
        deleteAs(admin, DEPARTMENTS + "/" + id(empty)).expectStatus(409);
        for (JsonNode dept : List.of(empty, historical)) {
            putAs(admin, DEPARTMENTS + "/" + id(dept) + "/status", Map.of("status", "DISABLED", "version", version(dept)))
                    .expectStatus(200);
        }
        deleteAs(admin, DEPARTMENTS + "/" + id(empty)).expectStatus(204);
        deleteAs(admin, DEPARTMENTS + "/" + id(historical)).expectStatus(409);
        JsonNode tree = getAs(admin, DEPARTMENTS + "/tree").expectStatus(200).data();
        assertThat(values(tree, "code")).doesNotContain("QA_BB_ORG_EMPTY");
        JsonNode retained = find(tree, "code", "QA_BB_ORG_HISTORICAL");
        assertThat(retained.path("activeUserCount").asInt(-1)).isZero();
        assertThat(retained.path("totalUserCount").asInt(-1)).isEqualTo(1);
    }
}
