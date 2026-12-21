package com.xmu.rbac3.ddd.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.xmu.rbac3.service.ddd.domain.UserAccountAggregate;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.model.AccountStatus;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

class UserAccountAggregateTest {

    private static final Instant LOCK_EXPIRES = Instant.parse("2026-12-21T03:15:00Z");

    @Test
    void eligibilityChangesExactlyAtTheLockDeadline() {
        var account = account(AccountStatus.ACTIVE);

        assertThatThrownBy(() -> account.assertEligibleForLogin(LOCK_EXPIRES.minusMillis(1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo(BusinessErrorCode.ACCOUNT_LOCKED));
        assertThatCode(() -> account.assertEligibleForLogin(LOCK_EXPIRES)).doesNotThrowAnyException();
        assertThatCode(() -> account.assertEligibleForLogin(LOCK_EXPIRES.plusMillis(1))).doesNotThrowAnyException();
    }

    @Test
    void disabledAccountCannotLogInEvenAfterTheLockDeadline() {
        var account = account(AccountStatus.DISABLED);

        assertThatThrownBy(() -> account.assertEligibleForLogin(LOCK_EXPIRES.plusSeconds(1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo(BusinessErrorCode.UNAUTHENTICATED));
    }

    private static UserAccountAggregate account(AccountStatus status) {
        return new UserAccountAggregate(42, "fixture-subject", "fixture-user", "fixture-hash",
                status, 1, 5, LOCK_EXPIRES, Set.of());
    }
}
