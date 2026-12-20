package com.xmu.rbac3.service.shared.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RoleInheritanceExclusionPolicyTest {
    @Test
    void diamondCountsSharedDescendantOnceAndDisabledPathIsCut() {
        var graph = Map.of(1L, Set.of(2L, 3L), 2L, Set.of(4L), 3L, Set.of(4L, 5L));
        var codes = Map.of(1L, "A", 2L, "B", 3L, "C", 4L, "D", 5L, "E");
        var rule = new ConstraintRuleSpec(1L, 0L, "_global", "S", "S", null, ConstraintDimension.USER_ROLE,
                ConstraintKind.MUTUAL_EXCLUSION, "SSD", null, 2, true, 0, null, Set.of(1L, 4L, 5L),
                null, Set.of(), null, Set.of(), null, Set.of());
        var switches = Set.of("USER_ROLE_MUTUAL_EXCLUSION");
        var error = BusinessErrorCode.CONSTRAINT_VIOLATION;
        var all = codes.keySet();
        var diamond = new RoleInheritanceExclusionPolicy(graph, codes, Set.of(1L, 2L, 3L, 4L));
        assertThat(diamond.closure(1)).containsExactlyInAnyOrder(1L, 2L, 3L, 4L);
        diamond.check(List.of(rule), switches, all, error);
        var cut = new RoleInheritanceExclusionPolicy(graph, codes, Set.of(1L, 2L, 4L, 5L));
        assertThat(cut.closure(1)).containsExactlyInAnyOrder(1L, 2L, 4L);
        cut.check(List.of(rule), switches, all, error);
        var restored = new RoleInheritanceExclusionPolicy(graph, codes, all);
        restored.check(List.of(rule), Set.of(), all, error);
        assertThatThrownBy(() -> restored.check(List.of(rule), switches, all, error))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.details())
                        .containsEntry("hitCount", 3).containsEntry("maxCount", 2)
                        .containsEntry("inheritancePaths", List.of(List.of(1L), List.of(1L, 2L, 4L), List.of(1L, 3L, 5L))));
    }
}
