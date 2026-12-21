package com.xmu.rbac3.fullpower.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserAccount;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.shared.model.AccountStatus;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FullPowerUserAccountTest {

    private static final Instant LOCK_EXPIRES = Instant.parse("2026-12-21T03:15:00Z");
    private final FullPowerAccountPersistencePort persistence = mock(FullPowerAccountPersistencePort.class);
    private final PasswordCryptoPort passwords = mock(PasswordCryptoPort.class);
    private final FullPowerUserAccount account = new FullPowerUserAccount(42, "fixture-subject", "fixture-user",
            "fixture-hash", AccountStatus.ACTIVE, 1, 5, LOCK_EXPIRES, Set.of(),
            new FullPowerAccountCollaborators(persistence, passwords));

    @Test
    void lockedAccountRecordsRejectionWithoutInvokingThePasswordPort() {
        assertThatThrownBy(() -> account.authenticateForSystem("fixture-password", "example", LOCK_EXPIRES.minusMillis(1)))
                .isInstanceOfSatisfying(BusinessException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo(BusinessErrorCode.ACCOUNT_LOCKED));

        verify(persistence).recordLockedRejectionSecurityLog(42, "fixture-subject", LOCK_EXPIRES, "example");
        verifyNoMoreInteractions(persistence);
        verifyNoInteractions(passwords);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1})
    void atAndAfterExpiryASuccessfulCheckClearsFailures(long millisAfterExpiry) {
        when(passwords.matchesLoginPassword("fixture-password", "fixture-hash")).thenReturn(true);

        account.authenticateForSystem("fixture-password", "example", LOCK_EXPIRES.plusMillis(millisAfterExpiry));

        verify(passwords).matchesLoginPassword("fixture-password", "fixture-hash");
        verify(persistence).clearFailedAttemptsOnLoginSuccess(42, "example");
        verifyNoMoreInteractions(persistence);
    }
}
