package com.xmu.rbac3.blackbox.org02;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Org02ContractSupport extends AcceptanceHttpSupport {

    @Test
    void requiresBottomUpDisableAndTopDownEnable() throws Exception {
        String admin = admin();
        JsonNode parent = department(admin, rootDepartment(admin), "QA_BB_ORG_PARENT");
        JsonNode child = department(admin, id(parent), "QA_BB_ORG_CHILD");
        update(admin, parent, "DISABLED").expectStatus(409);
        JsonNode stoppedChild = update(admin, child, "DISABLED").expectStatus(200).data();
        JsonNode stoppedParent = update(admin, parent, "DISABLED").expectStatus(200).data();
        update(admin, stoppedChild, "ENABLED").expectStatus(409);
        update(admin, stoppedParent, "ENABLED").expectStatus(200);
        assertThat(update(admin, stoppedChild, "ENABLED").expectStatus(200).data().path("status").asText())
                .isEqualTo("ENABLED");
    }

    private Response update(String admin, JsonNode node, String status) throws Exception {
        return putAs(admin, DEPARTMENTS + "/" + id(node) + "/status", Map.of("status", status, "version", version(node)));
    }
}
