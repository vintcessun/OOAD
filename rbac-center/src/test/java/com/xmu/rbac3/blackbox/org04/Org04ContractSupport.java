package com.xmu.rbac3.blackbox.org04;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Org04ContractSupport extends AcceptanceHttpSupport {

    @Test
    void previewsRevocationBeforeChangingAnyAssignment() throws Exception {
        String admin = admin();
        long dept = id(department(admin, rootDepartment(admin), "QA_BB_ALLOW"));
        long role = id(role(admin, "QA_BB_ALLOW"));
        long user = id(user(admin, "qa-bb-allow", dept));
        String path = DEPARTMENTS + "/" + dept + "/allowed-roles";
        putAs(admin, path, Map.of("roleIds", List.of(role))).expectStatus(200);
        assign(admin, user, role);
        JsonNode preview = postAs(admin, path + "/preview", Map.of("roleIds", List.of())).expectStatus(200).data();
        assertThat(values(preview.path("affectedMembers"), "username")).containsExactly("qa-bb-allow");
        assertThat(values(getAs(admin, USERS + "/" + user).expectStatus(200).data().path("directRoles"), "code"))
                .containsExactly("QA_BB_ALLOW");
        putAs(admin, path, Map.of("roleIds", List.of())).expectStatus(200);
        assertThat(getAs(admin, USERS + "/" + user).expectStatus(200).data().path("directRoles")).isEmpty();
    }
}
