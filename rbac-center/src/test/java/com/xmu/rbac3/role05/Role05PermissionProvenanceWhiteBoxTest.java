package com.xmu.rbac3.role05;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ProvenanceSystemSnapshot;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.ProvenanceUiMeta;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.RoleSummaryRecord;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.VerifiedUserRecord;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.VerifiedUserRoleGrant;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.BoundApiSummaryItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.NodeProvenanceDetailItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.ProvenancePathItem;
import com.xmu.rbac3.service.port.governance.GovernanceCommonModels.SimpleRoleRef;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.ApiMappingSpec;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.shared.DepartmentGovernanceWhiteBoxSupport;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class Role05PermissionProvenanceWhiteBoxTest extends DepartmentGovernanceWhiteBoxSupport {

    private static final long USER = 70L;
    private static final String SYSTEM = "qa-provenance";
    private static final List<String> LEFT_PATH = List.of("TOP", "LEFT", "LEAF");
    private static final List<String> RIGHT_PATH = List.of("TOP", "RIGHT", "LEAF");

    @Test
    void keepsBothPathsForOnePermissionAndDerivesTheApiOnlyOnce() {
        arrange("ENABLED", "ENABLED");
        var result = service.getUserEffectivePermissions(USER, SYSTEM);
        var report = node(result.uiNodes(), "REPORT");
        assertThat(report.effectivelyGranted()).isTrue();
        assertThat(report.directlyGranted()).isFalse();
        assertThat(report.paths()).containsExactlyInAnyOrder(
                new ProvenancePathItem(LEFT_PATH, true, null), new ProvenancePathItem(RIGHT_PATH, true, null));
        assertThat(result.directRoles()).extracting(SimpleRoleRef::code).containsExactly("TOP");
        assertThat(result.effectiveRoles()).extracting(SimpleRoleRef::code).containsExactlyInAnyOrder("TOP", "LEFT", "RIGHT", "LEAF");
        assertThat(result.derivedApis()).extracting(BoundApiSummaryItem::operationId).containsExactly("report.read");
        verifyNoInteractions(audits);
    }

    @Test
    void keepsTheDisabledBranchForExplanationAndUsesTheOtherBranch() {
        arrange("DISABLED", "ENABLED");
        var result = service.getUserEffectivePermissions(USER, SYSTEM);
        var report = node(result.uiNodes(), "REPORT");
        assertThat(report.paths()).hasSize(2).contains(new ProvenancePathItem(RIGHT_PATH, true, null));
        assertThat(report.paths()).filteredOn(path -> path.roleCodes().equals(LEFT_PATH)).singleElement()
                .satisfies(path -> {
                    assertThat(path.effective()).isFalse();
                    assertThat(path.brokenReasonZh()).contains("LEFT", "停用");
                });
        assertThat(result.effectiveRoles()).extracting(SimpleRoleRef::code).containsExactlyInAnyOrder("TOP", "RIGHT", "LEAF");
        assertThat(result.derivedApis()).extracting(BoundApiSummaryItem::operationId).containsExactly("report.read");
    }

    @Test
    void removesApiAccessWhenTheParentIsDisabledAndPreservesRoleFailureReason() {
        arrange("DISABLED", "DISABLED");
        var result = service.getUserEffectivePermissions(USER, SYSTEM);
        var report = node(result.uiNodes(), "REPORT");
        assertThat(report.ancestorDisabled()).isTrue();
        assertThat(report.effectivelyGranted()).isFalse();
        assertThat(report.paths()).hasSize(2).noneMatch(ProvenancePathItem::effective);
        assertThat(report.paths()).filteredOn(path -> path.roleCodes().equals(LEFT_PATH)).singleElement()
                .satisfies(path -> assertThat(path.brokenReasonZh()).contains("LEFT"));
        assertThat(report.paths()).filteredOn(path -> path.roleCodes().equals(RIGHT_PATH)).singleElement()
                .satisfies(path -> assertThat(path.brokenReasonZh()).contains("上级目录或父菜单已停用"));
        assertThat(result.derivedApis()).isEmpty();
    }

    private void arrange(String leftStatus, String parentStatus) {
        department(2L, 1L, "/1/2/", "ENABLED", 0L);
        when(persistence.findVerifiedUserById(USER)).thenReturn(Optional.of(new VerifiedUserRecord(
                USER, "qa-subject", "qa-user", "Fixture User", null, 2L, "ACTIVE", 0L, 0L, false, 0L)));
        when(persistence.loadAllRolesMap()).thenReturn(Map.of(1L, role(1L, "TOP", "ENABLED"),
                2L, role(2L, "LEFT", leftStatus), 3L, role(3L, "RIGHT", "ENABLED"), 4L, role(4L, "LEAF", "ENABLED")));
        when(persistence.loadEnabledRoleIds()).thenReturn("ENABLED".equals(leftStatus)
                ? Set.of(1L, 2L, 3L, 4L) : Set.of(1L, 3L, 4L));
        when(persistence.loadGlobalAdjacency()).thenReturn(Map.of(1L, Set.of(2L, 3L), 2L, Set.of(4L), 3L, Set.of(4L)));
        when(persistence.loadVerifiedUserDirectRoles(USER)).thenReturn(List.of(new VerifiedUserRoleGrant(1L, null, null)));
        var api = new BoundApiSummaryItem(60L, "report.read", "GET", "/reports", "PROTECTED", true);
        var snapshot = new ProvenanceSystemSnapshot(10L, SYSTEM, "ENABLED",
                Map.of(20L, new UiNodeSpec(20L, null, "MENU", "LOGIN", "ENABLED", true),
                       21L, new UiNodeSpec(21L, 20L, "DIRECTORY", "GROUP", parentStatus, false),
                       22L, new UiNodeSpec(22L, 21L, "MENU", "REPORT", "ENABLED", false)),
                List.of(new ProvenanceUiMeta(20L, null, "MENU", "LOGIN", "Login", "ENABLED"),
                        new ProvenanceUiMeta(21L, 20L, "DIRECTORY", "GROUP", "Group", parentStatus),
                        new ProvenanceUiMeta(22L, 21L, "MENU", "REPORT", "Report", "ENABLED")),
                Map.of(22L, List.of(api)), List.of(new ApiMappingSpec("report.read", true, "PROTECTED", Set.of(22L))),
                List.of(api), Map.of(1L, Set.of(20L), 4L, Set.of(22L)));
        when(persistence.loadProvenanceSystemSnapshot(SYSTEM)).thenReturn(Optional.of(snapshot));
    }

    private static RoleSummaryRecord role(long id, String code, String status) {
        return new RoleSummaryRecord(id, code, code, status, false);
    }

    private static NodeProvenanceDetailItem node(List<NodeProvenanceDetailItem> nodes, String code) {
        return nodes.stream().filter(node -> node.code().equals(code)).findFirst().orElseThrow();
    }
}
