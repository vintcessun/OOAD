package com.xmu.rbac3.service.shared.constraint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluator;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.constraint.RolePermissionConstraintEvaluators.RolePermissionCountEvaluator;
import com.xmu.rbac3.service.shared.constraint.RolePermissionConstraintEvaluators.UiCoOccurrenceEvaluator;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators.DynamicCoOccurrenceEvaluator;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators.UserRoleCountEvaluator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import com.xmu.rbac3.shared.ConstraintEvaluatorTestSupport;

class ConstraintEvaluatorBoundaryTest extends ConstraintEvaluatorTestSupport {

    @ParameterizedTest
    @CsvSource({",", "-1, 2", ", 0", "3, 2"})
    void con01AndCon02RejectInvalidCountRuleDefinitions(Integer min, Integer max) {
        assertInvalidCountRule(new UserRoleCountEvaluator(), min, max);
        assertInvalidCountRule(new RolePermissionCountEvaluator(), min, max);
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
}
