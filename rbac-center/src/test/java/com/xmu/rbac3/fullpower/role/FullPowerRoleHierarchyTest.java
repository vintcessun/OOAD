package com.xmu.rbac3.fullpower.role;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.xmu.rbac3.service.fullpower.domain.FullPowerComplianceGateway;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleHierarchy;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleHierarchy.RoleNode;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.model.RoleStatus;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FullPowerRoleHierarchyTest {

    private final FullPowerComplianceGateway compliance = mock(FullPowerComplianceGateway.class);
    private final FullPowerRolePersistencePort persistence = mock(FullPowerRolePersistencePort.class);
    private final OperatorContext operator = new OperatorContext(1, "operator-subject", "operator", "Editor",
            1, "/1/", 42, "rbac-center", 1, 1, false, Set.of(), Set.of(), List.of(), Map.of());
    private final FullPowerRoleHierarchy hierarchy = new FullPowerRoleHierarchy(List.of(node(1), node(2), node(3)),
            Map.of(1L, Set.of(2L))).reattachCollaborators(new FullPowerRoleCollaborators(persistence, compliance));

    @Test
    void persistedEdgeFollowsComplianceAndBumpsTheChangedRoleAndItsAncestors() {
        hierarchy.addInheritanceEdge(operator, 2, 3);

        var checks = inOrder(compliance, persistence);
        checks.verify(compliance).assertRootDepartmentOperator(operator);
        checks.verify(compliance).assertHierarchyDeltaWithinCeiling(operator, Map.of(1L, Set.of(2L)),
                Map.of(1L, Set.of(2L), 2L, Set.of(3L)), 2);
        checks.verify(compliance).assertAllSystemsStaticAndRolePermCompliant(
                Map.of(1L, Set.of(2L), 2L, Set.of(3L)), null, null, null, BusinessErrorCode.CONSTRAINT_VIOLATION);
        checks.verify(persistence).insertHierarchyEdgeAndBumpAncestors(2, 3, Set.of(1L, 2L));
    }

    @Test
    void rejectedCandidateIsNeverPassedToPersistence() {
        doThrow(new BusinessException(BusinessErrorCode.CONSTRAINT_VIOLATION, "fixture rule"))
                .when(compliance).assertAllSystemsStaticAndRolePermCompliant(
                        Map.of(1L, Set.of(2L), 2L, Set.of(3L)), null, null, null, BusinessErrorCode.CONSTRAINT_VIOLATION);

        assertThatThrownBy(() -> hierarchy.addInheritanceEdge(operator, 2, 3))
                .isInstanceOfSatisfying(BusinessException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo(BusinessErrorCode.CONSTRAINT_VIOLATION));
        verifyNoInteractions(persistence);
    }

    private static RoleNode node(long id) {
        return new RoleNode(id, "R" + id, "Role " + id, null, RoleStatus.ENABLED, false, 0, 0);
    }
}
