package com.xmu.rbac3.con01;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators.DynamicCoOccurrenceEvaluator;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators.UserRoleCountEvaluator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import com.xmu.rbac3.shared.ConstraintEvaluatorTestSupport;

class Con01ConstraintEvaluatorWhiteBoxTest extends ConstraintEvaluatorTestSupport {

    @ParameterizedTest
    @CsvSource({
            "1, 2, true, true",
            "1, , true, false",
            ", 2, false, true"
    })
    void con01UserRoleCountChecksInclusiveBounds(Integer min, Integer max, boolean rejectsBelow, boolean rejectsAbove) {
        var evaluator = new UserRoleCountEvaluator();
        var rule = countRule(evaluator, min, max);
        evaluator.validateDefinition(rule);

        // Users have 0, 1, 2 and 3 effective roles, including inherited roles in the input closure.
        var context = new ConstraintEvaluationContext(SYSTEM, Set.of(10L, 20L, 30L), Map.of(
                1L, Set.of(), 2L, Set.of(10L), 3L, Set.of(10L, 20L), 4L, Set.of(10L, 20L, 30L)),
                Map.of(), Map.of(), Set.of(), Set.of());

        var violations = evaluator.evaluate(rule, context);
        assertSubjects(violations, rule, rejectsBelow, "user:1", rejectsAbove, "user:4");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sessionRoleCases")
    void con01DynamicCoOccurrenceUsesEffectiveRoles(String scenario, Set<Long> effectiveRoles, boolean conflicts) {
        var evaluator = new DynamicCoOccurrenceEvaluator();
        var rule = coOccurrenceRule(evaluator, null, null, ANTECEDENT, Set.of(FIRST_REQUIRED, SECOND_REQUIRED));
        evaluator.validateDefinition(rule);
        var directRoles = Set.of(99L);
        var context = new ConstraintEvaluationContext(SYSTEM, Set.of(10L, 20L, 30L, 99L),
                Map.of(), Map.of(), Map.of(), directRoles, effectiveRoles);

        assertThat(evaluator.evaluate(rule, context))
                .extracting(ConstraintViolationDetail::subjectRef)
                .containsExactlyElementsOf(conflicts ? List.of("session") : List.of());
    }

    private static Stream<Arguments> sessionRoleCases() {
        return Stream.of(
                Arguments.of("尚无会话快照", null, false),
                Arguments.of("没有前提角色", Set.of(FIRST_REQUIRED), false),
                Arguments.of("继承前提角色，但少一个必需角色", Set.of(99L, ANTECEDENT, FIRST_REQUIRED), true),
                Arguments.of("继承得到全部共现角色", Set.of(99L, ANTECEDENT, FIRST_REQUIRED, SECOND_REQUIRED), false));
    }
}
