package com.xmu.rbac3.blackbox.org01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.blackbox.AcceptanceHttpTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

class Org01BlackBoxTest extends AcceptanceHttpTest {

    @Test
    void createsAndRenamesOneChildWhileRejectingDuplicateDepartmentCodes() throws Exception {
        String admin = admin();
        long parent = rootDepartment(admin);
        JsonNode child = department(admin, parent, "QA_BB_ORG_TREE");
        postAs(admin, DEPARTMENTS, Map.of("code", "QA_BB_ORG_TREE", "name", "duplicate", "parentId", parent))
                .expectStatus(409);
        putAs(admin, DEPARTMENTS + "/" + id(child), Map.of("name", "树节点新名称", "version", version(child)))
                .expectStatus(200);
        JsonNode read = find(getAs(admin, DEPARTMENTS + "/tree").expectStatus(200).data(), "code", "QA_BB_ORG_TREE");
        assertThat(read.path("parentId").asLong()).isEqualTo(parent);
        assertThat(read.path("name").asText()).isEqualTo("树节点新名称");
    }
}
