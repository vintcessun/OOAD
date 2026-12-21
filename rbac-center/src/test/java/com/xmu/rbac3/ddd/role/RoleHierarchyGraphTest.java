package com.xmu.rbac3.ddd.role;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.xmu.rbac3.service.ddd.domain.RoleHierarchyGraph;
import com.xmu.rbac3.service.ddd.domain.RoleHierarchyGraph.DomainRoleNode;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.model.RoleStatus;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RoleHierarchyGraphTest {

    @Test
    void cycleIsRejectedBeforeTheGraphIsModified() {
        var graph = graph();
        var before = graph.snapshotAdjacency();

        assertThatThrownBy(() -> graph.addEdge(3, 1)).isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.errorCode()).isEqualTo(BusinessErrorCode.ROLE_CYCLE));
        assertThat(graph.snapshotAdjacency()).isEqualTo(before);
    }

    @Test
    void removingAnEdgeReturnsOnlyTheChangedRoleAndItsAncestors() {
        var graph = graph();

        assertThat(graph.removeEdge(2, 3)).containsExactlyInAnyOrder(1L, 2L);
        assertThat(graph.edges()).containsExactly(new RoleHierarchyGraph.DomainHierarchyEdge(1, 2, true));
        assertThatThrownBy(() -> graph.removeEdge(2, 3)).isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.errorCode()).isEqualTo(BusinessErrorCode.ROLE_EDGE_NOT_FOUND));
    }

    private static RoleHierarchyGraph graph() {
        return new RoleHierarchyGraph(List.of(node(1), node(2), node(3), node(4)),
                Map.of(1L, Set.of(2L), 2L, Set.of(3L)));
    }

    private static DomainRoleNode node(long id) {
        return new DomainRoleNode(id, "R" + id, "Role " + id, null, RoleStatus.ENABLED, false, 0, 0);
    }
}
