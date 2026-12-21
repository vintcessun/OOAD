package com.xmu.rbac3.blackbox.id06;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Id06ContractSupport extends AcceptanceHttpSupport {

    @Test
    void supportsSingleAssignmentRevocationAndAtomicReplacement() throws Exception {
        String admin = admin();
        long user = id(user(admin, "qa-bb-assign", rootDepartment(admin)));
        long first = id(role(admin, "QA_BB_ASSIGN_ONE"));
        long second = id(role(admin, "QA_BB_ASSIGN_TWO"));
        String path = USERS + "/" + user;
        postAs(admin, path + "/roles", Map.of("roleId", first)).expectStatus(200);
        assertThat(values(getAs(admin, path).expectStatus(200).data().path("directRoles"), "code"))
                .containsExactly("QA_BB_ASSIGN_ONE");
        putAs(admin, path + "/roles", Map.of("roleIds", List.of(second, 999999999L))).expectStatus(404);
        assertThat(values(getAs(admin, path).expectStatus(200).data().path("directRoles"), "code"))
                .containsExactly("QA_BB_ASSIGN_ONE");
        assign(admin, user, first, second);
        deleteAs(admin, path + "/roles/" + first).expectStatus(200);
        assertThat(values(getAs(admin, path).expectStatus(200).data().path("directRoles"), "code"))
                .containsExactly("QA_BB_ASSIGN_TWO");
    }
}
