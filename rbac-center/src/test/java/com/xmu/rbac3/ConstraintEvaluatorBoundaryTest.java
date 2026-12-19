package com.xmu.rbac3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluator;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKey;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.constraint.RolePermissionConstraintEvaluators.RolePermissionCountEvaluator;
import com.xmu.rbac3.service.shared.constraint.RolePermissionConstraintEvaluators.UiCoOccurrenceEvaluator;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators.DynamicCoOccurrenceEvaluator;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators.UserRoleCountEvaluator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class ConstraintEvaluatorBoundaryTest {
    private static final String SYSTEM = "test-system";
    private static final long ANTECEDENT = 10L;
    private static final long FIRST_REQUIRED = 20L;
    private static final long SECOND_REQUIRED = 30L;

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

    @ParameterizedTest
    @CsvSource({",", "-1, 2", ", 0", "3, 2"})
    void con01AndCon02RejectInvalidCountRuleDefinitions(Integer min, Integer max) {
        assertInvalidCountRule(new UserRoleCountEvaluator(), min, max);
        assertInvalidCountRule(new RolePermissionCountEvaluator(), min, max);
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

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidCoOccurrenceDefinitions")
    void con01AndCon02RejectInvalidCoOccurrenceRules(
            String scenario, Integer min, Integer max, Long antecedent, Set<Long> required) {
        for (ConstraintEvaluator evaluator : List.of(new DynamicCoOccurrenceEvaluator(), new UiCoOccurrenceEvaluator())) {
            var rule = coOccurrenceRule(evaluator, min, max, antecedent, required);
            assertThat(assertThrows(BusinessException.class, () -> evaluator.validateDefinition(rule)).errorCode())
                    .isEqualTo(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION);
        }
    }

    private static Stream<Arguments> invalidCoOccurrenceDefinitions() {
        return Stream.of(
                Arguments.of("有多余的下限", 1, null, ANTECEDENT, Set.of(FIRST_REQUIRED)),
                Arguments.of("有多余的上限", null, 1, ANTECEDENT, Set.of(FIRST_REQUIRED)),
                Arguments.of("未指定前提", null, null, null, Set.of(FIRST_REQUIRED)),
                Arguments.of("缺少绑定集合", null, null, ANTECEDENT, null),
                Arguments.of("绑定集合为空", null, null, ANTECEDENT, Set.of()),
                Arguments.of("前提重复出现在绑定集合中", null, null, ANTECEDENT, Set.of(ANTECEDENT)));
    }

    private static void assertSubjects(List<ConstraintViolationDetail> violations, ConstraintRuleSpec rule,
            boolean rejectsBelow, String below, boolean rejectsAbove, String above) {
        var expected = new ArrayList<String>();
        if (rejectsBelow) {
            expected.add(below);
        }
        if (rejectsAbove) {
            expected.add(above);
        }
        assertThat(violations).extracting(ConstraintViolationDetail::subjectRef)
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(violations).allSatisfy(violation -> assertThat(violation.ruleCode()).isEqualTo(rule.code()));
    }

    private static void assertInvalidCountRule(ConstraintEvaluator evaluator, Integer min, Integer max) {
        var rule = countRule(evaluator, min, max);
        assertThat(assertThrows(BusinessException.class, () -> evaluator.validateDefinition(rule)).errorCode())
                .isEqualTo(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION);
    }

    private static ConstraintRuleSpec countRule(ConstraintEvaluator evaluator, Integer min, Integer max) {
        ConstraintKey key = evaluator.supportedKey();
        return new ConstraintRuleSpec(1L, 1L, SYSTEM, "QA_COUNT", "基数测试", null,
                key.dimension(), key.kind(), key.scope(), min, max, true, 0L,
                null, Set.of(), null, Set.of(), null, Set.of(), null, Set.of());
    }

    private static ConstraintRuleSpec coOccurrenceRule(
            ConstraintEvaluator evaluator, Integer min, Integer max, Long antecedent, Set<Long> required) {
        ConstraintKey key = evaluator.supportedKey();
        boolean roleRule = evaluator instanceof DynamicCoOccurrenceEvaluator;
        return new ConstraintRuleSpec(1L, 1L, SYSTEM, "QA_CO_OCCURRENCE", "共现测试", null,
                key.dimension(), key.kind(), key.scope(), min, max, true, 0L,
                null, Set.of(), roleRule ? antecedent : null, roleRule ? required : Set.of(),
                null, Set.of(), roleRule ? null : antecedent, roleRule ? Set.of() : required);
    }
}
