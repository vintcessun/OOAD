package com.xmu.rbac3.blackbox.role03;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Role03ContractSupport extends AcceptanceHttpSupport {

    @Test
    void addsAndRemovesEdgeWithoutAcceptingCyclesOrDuplicates() throws Exception {
        String admin = admin();
        long senior = id(role(admin, "QA_BB_EDGE_PARENT"));
        long junior = id(role(admin, "QA_BB_EDGE_CHILD"));
        String path = "/api/v1/role-hierarchy/edges";
        Map<String, Long> forward = Map.of("seniorRoleId", senior, "juniorRoleId", junior);
        postAs(admin, path, forward).expectStatus(201);
        postAs(admin, path, forward).expectError(409, "ROLE_EDGE_EXISTS");
        postAs(admin, path, Map.of("seniorRoleId", junior, "juniorRoleId", senior)).expectError(409, "ROLE_CYCLE");
        postAs(admin, path, Map.of("seniorRoleId", senior, "juniorRoleId", senior)).expectError(409, "ROLE_CYCLE");
        assertThat(edges(admin, senior, junior)).isEqualTo(1);
        deleteAs(admin, path + "/" + senior + "/" + junior).expectStatus(204);
        deleteAs(admin, path + "/" + senior + "/" + junior).expectError(404, "ROLE_EDGE_NOT_FOUND");
        assertThat(edges(admin, senior, junior)).isZero();
    }

    private int edges(String admin, long a, long b) throws Exception {
        int count = 0;
        for (JsonNode edge : getAs(admin, "/api/v1/role-hierarchy").expectStatus(200).data().path("edges")) {
            long source = edge.path("seniorRoleId").asLong();
            long target = edge.path("juniorRoleId").asLong();
            if ((source == a && target == b) || (source == b && target == a)) count++;
        }
        return count;
    }
}
