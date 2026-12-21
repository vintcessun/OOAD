package com.xmu.rbac3.blackbox.org01;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.xmu.rbac3.shared.AcceptanceHttpSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

abstract class Org01ContractSupport extends AcceptanceHttpSupport {

    @Test
    void departmentEditorCreatesInsideOwnSubtreeAndCannotCreateUnderParentOrSibling() throws Exception {
        String admin = admin();
        long root = rootDepartment(admin);
        long own = id(department(admin, root, "QA_BB_ORG_OWN"));
        long sibling = id(department(admin, root, "QA_BB_ORG_SIBLING"));
        long editor = id(role(admin, "QA_BB_ORG_EDITOR"));
        grant(admin, editor, CENTER, "LOGIN", "DEPT_VIEW", "DEPT_EDIT");
        putAs(admin, DEPARTMENTS + "/" + own + "/allowed-roles", Map.of("roleIds", List.of(editor))).expectStatus(200);
        String username = "qa-bb-department-editor";
        long account = id(user(admin, username, own));
        assign(admin, account, editor);
        String editorToken = login(username, INITIAL_PASSWORD, CENTER);

        assertThat(department(editorToken, own, "QA_BB_ORG_INSIDE").path("parentId").asLong()).isEqualTo(own);
        postAs(editorToken, DEPARTMENTS, Map.of("code", "QA_BB_ORG_UNDER_ROOT",
                "name", "outside the editor subtree", "parentId", root)).expectError(403, "FORBIDDEN");
        postAs(editorToken, DEPARTMENTS, Map.of("code", "QA_BB_ORG_UNDER_SIBLING",
                "name", "outside the editor subtree", "parentId", sibling)).expectError(403, "FORBIDDEN");
        JsonNode tree = getAs(admin, DEPARTMENTS + "/tree").expectStatus(200).data();
        assertThat(values(tree, "code")).contains("QA_BB_ORG_INSIDE")
                .doesNotContain("QA_BB_ORG_UNDER_ROOT", "QA_BB_ORG_UNDER_SIBLING");
    }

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
