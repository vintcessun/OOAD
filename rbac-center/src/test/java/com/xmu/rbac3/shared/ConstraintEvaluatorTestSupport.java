package com.xmu.rbac3.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluator;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKey;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators.DynamicCoOccurrenceEvaluator;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public abstract class ConstraintEvaluatorTestSupport {
    protected static final String SYSTEM = "test-system";
    protected static final long ANTECEDENT = 10L;
    protected static final long FIRST_REQUIRED = 20L;
    protected static final long SECOND_REQUIRED = 30L;

    protected static void assertSubjects(List<ConstraintViolationDetail> violations, ConstraintRuleSpec rule,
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

    protected static void assertInvalidCountRule(ConstraintEvaluator evaluator, Integer min, Integer max) {
        var rule = countRule(evaluator, min, max);
        assertThat(assertThrows(BusinessException.class, () -> evaluator.validateDefinition(rule)).errorCode())
                .isEqualTo(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION);
    }

    protected static ConstraintRuleSpec countRule(ConstraintEvaluator evaluator, Integer min, Integer max) {
        ConstraintKey key = evaluator.supportedKey();
        return new ConstraintRuleSpec(1L, 1L, SYSTEM, "QA_COUNT", "基数测试", null,
                key.dimension(), key.kind(), key.scope(), min, max, true, 0L,
                null, Set.of(), null, Set.of(), null, Set.of(), null, Set.of());
    }

    protected static ConstraintRuleSpec coOccurrenceRule(
            ConstraintEvaluator evaluator, Integer min, Integer max, Long antecedent, Set<Long> required) {
        ConstraintKey key = evaluator.supportedKey();
        boolean roleRule = evaluator instanceof DynamicCoOccurrenceEvaluator;
        return new ConstraintRuleSpec(1L, 1L, SYSTEM, "QA_CO_OCCURRENCE", "共现测试", null,
                key.dimension(), key.kind(), key.scope(), min, max, true, 0L,
                null, Set.of(), roleRule ? antecedent : null, roleRule ? required : Set.of(),
                null, Set.of(), roleRule ? null : antecedent, roleRule ? Set.of() : required);
    }
}
