package com.xmu.rbac3.con02;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.shared.constraint.RolePermissionConstraintEvaluators.RolePermissionCountEvaluator;
import com.xmu.rbac3.service.shared.constraint.RolePermissionConstraintEvaluators.UiCoOccurrenceEvaluator;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.xmu.rbac3.shared.ConstraintEvaluatorTestSupport;

class Con02ConstraintEvaluatorWhiteBoxTest extends ConstraintEvaluatorTestSupport {

    @ParameterizedTest
    @CsvSource({
            "1, 2, true, true",
            "1, , true, false",
            ", 2, false, true"
    })
    void con02RolePermissionCountChecksInclusiveBounds(Integer min, Integer max, boolean rejectsBelow, boolean rejectsAbove) {
        var evaluator = new RolePermissionCountEvaluator();
        var rule = countRule(evaluator, min, max);
        evaluator.validateDefinition(rule);

        // Role 1 has no effective permissions. Role 5 also exceeds the limit but is disabled.
        var context = new ConstraintEvaluationContext(SYSTEM, Set.of(1L, 2L, 3L, 4L), Map.of(), Map.of(),
                Map.of(2L, Set.of(10L), 3L, Set.of(10L, 20L), 4L, Set.of(10L, 20L, 30L),
                        5L, Set.of(10L, 20L, 30L)), Set.of(), Set.of());

        var violations = evaluator.evaluate(rule, context);
        assertSubjects(violations, rule, rejectsBelow, "role:1", rejectsAbove, "role:4");
    }

    @Test
    void con02UiCoOccurrenceRejectsOnlyEnabledRoleMissingRequiredPermission() {
        var evaluator = new UiCoOccurrenceEvaluator();
        var rule = coOccurrenceRule(evaluator, null, null, ANTECEDENT, Set.of(FIRST_REQUIRED, SECOND_REQUIRED));
        evaluator.validateDefinition(rule);
        var context = new ConstraintEvaluationContext(SYSTEM, Set.of(1L, 2L, 3L), Map.of(), Map.of(),
                Map.of(1L, Set.of(FIRST_REQUIRED), 2L, Set.of(ANTECEDENT, FIRST_REQUIRED),
                        3L, Set.of(ANTECEDENT, FIRST_REQUIRED, SECOND_REQUIRED), 4L, Set.of(ANTECEDENT)),
                Set.of(), Set.of());

        assertThat(evaluator.evaluate(rule, context)).singleElement().satisfies(violation -> {
            assertThat(violation.subjectRef()).isEqualTo("role:2");
            assertThat(violation.ruleCode()).isEqualTo(rule.code());
            assertThat(violation.key()).isEqualTo(evaluator.supportedKey());
        });
    }
}
