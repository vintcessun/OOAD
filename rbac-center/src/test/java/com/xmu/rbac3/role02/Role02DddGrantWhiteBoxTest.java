package com.xmu.rbac3.role02;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.xmu.rbac3.service.ddd.domain.RoleSystemGrantAggregate;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class Role02DddGrantWhiteBoxTest {

    private final RoleSystemGrantAggregate grant = new RoleSystemGrantAggregate(10L, "REVIEWER", false, 20L, "center",
            Map.of(1L, new UiNodeSpec(1L, null, "MENU", "LOGIN", "ENABLED", false),
                   2L, new UiNodeSpec(2L, 1L, "DIRECTORY", "GROUP", "ENABLED", false),
                   3L, new UiNodeSpec(3L, 1L, "MENU", "REPORTS", "ENABLED", false)), Set.of(1L));

    @Test
    void validatesTheVersionAndNodeTypeBeforeChangingTheGrant() {
        String originalTag = grant.strongEtag();
        assertThatThrownBy(() -> grant.replaceDirectGrants("\"stale\"", Set.of(3L)))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.PRECONDITION_FAILED));
        assertThatThrownBy(() -> grant.replaceDirectGrants(originalTag, Set.of(1L, 2L)))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT));
        assertThat(grant.directUiIds()).containsExactly(1L);
        assertThat(grant.strongEtag()).isEqualTo(originalTag);

        assertThat(grant.replaceDirectGrants(originalTag, Set.of(1L, 3L))).containsExactly(3L);
        assertThat(grant.directUiIds()).containsExactlyInAnyOrder(1L, 3L);
        assertThat(grant.strongEtag()).isNotEqualTo(originalTag);
    }
}
