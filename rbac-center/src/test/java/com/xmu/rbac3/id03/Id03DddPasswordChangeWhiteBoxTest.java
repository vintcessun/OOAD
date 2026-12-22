package com.xmu.rbac3.id03;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.ddd.application.DddIdentitySessionService;
import com.xmu.rbac3.service.ddd.domain.DddUserAccountRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository;
import com.xmu.rbac3.service.ddd.domain.UserAccountAggregate;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ChangePasswordCommand;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.model.AccountStatus;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class Id03DddPasswordChangeWhiteBoxTest {

    private static final String OLD_INPUT = "QaId03Old!42";
    private static final String NEW_INPUT = "QaId03New!42";
    private final UserAccountAggregate account = new UserAccountAggregate(17L, "qa-subject", "qa-user",
            "old-encoded-fixture", AccountStatus.ACTIVE, 7L, 0, null, Set.of());
    private final DddUserAccountRepository accounts = mock(DddUserAccountRepository.class);
    private final PasswordCryptoPort passwords = mock(PasswordCryptoPort.class);
    private final CurrentOperatorProvider operator = mock(CurrentOperatorProvider.class);
    private final MutationAuditRecorder audits = mock(MutationAuditRecorder.class);
    private final DddIdentitySessionService service = new DddIdentitySessionService(accounts,
            mock(DddUserSessionRepository.class), passwords, mock(JwtTokenPort.class), mock(ConstraintRuleEngine.class),
            operator, audits);

    @BeforeEach
    void loadCurrentAccount() {
        when(operator.requireCurrentOperator()).thenReturn(new OperatorContext(
                17L, "qa-subject", "qa-user", "QA User", 1L, "/1/", 2L, "rbac-center",
                7L, 0L, false, Set.of(), Set.of(), List.of(), Map.of()));
        when(accounts.loadVerifiedUserForUpdate(17L)).thenReturn(account);
    }

    @Test
    void checksOldPasswordBeforeIssuingAnyWrite() {
        assertThatThrownBy(() -> service.changeMyPassword(new ChangePasswordCommand(OLD_INPUT, NEW_INPUT)))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.UNAUTHENTICATED));

        assertThat(account.tokenVersion()).isEqualTo(7);
        verify(passwords).matchesLoginPassword(OLD_INPUT, "old-encoded-fixture");
        verify(passwords, never()).hashNewPassword(anyString());
        verify(accounts, never()).saveUpdatedPasswordAndRevokeAllSessions(any());
        verifyNoInteractions(audits);
    }

    @Test
    void savesTheVersionAndRevokesSessionsBeforeReportingTheAudit() {
        when(passwords.matchesLoginPassword(OLD_INPUT, "old-encoded-fixture")).thenReturn(true);
        when(passwords.hashNewPassword(NEW_INPUT)).thenReturn("new-encoded-fixture");
        when(accounts.saveUpdatedPasswordAndRevokeAllSessions(account)).thenAnswer(call -> {
            assertThat(account.passwordHash()).isEqualTo("new-encoded-fixture");
            assertThat(account.tokenVersion()).isEqualTo(8);
            return 2;
        });

        service.changeMyPassword(new ChangePasswordCommand(OLD_INPUT, NEW_INPUT));

        var writes = inOrder(accounts, audits);
        writes.verify(accounts).saveUpdatedPasswordAndRevokeAllSessions(account);
        writes.verify(audits).recordMutation(eq("17"), anyString(), eq(Map.of("tokenVersion", 7L)),
                eq(Map.of("tokenVersion", 8L, "revokedSessions", 2)));
    }
}
