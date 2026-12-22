package com.xmu.rbac3.ses01;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.structured.StructuredIdentitySessionService;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ReplaceSessionActiveRolesCommand;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class Ses01StructuredRoleChangeWhiteBoxTest {

    private final SystemJpaRepository systems = mock(SystemJpaRepository.class);
    private final SessionJpaRepository sessions = mock(SessionJpaRepository.class);
    private final SessionActiveRoleJpaRepository activeRoles = mock(SessionActiveRoleJpaRepository.class);
    private final RbacSnapshotPersistenceLoader snapshots = mock(RbacSnapshotPersistenceLoader.class);
    private final PasswordCryptoPort passwords = mock(PasswordCryptoPort.class);
    private final JwtTokenPort tokens = mock(JwtTokenPort.class);
    private final CurrentOperatorProvider operators = mock(CurrentOperatorProvider.class);
    private final StructuredIdentitySessionService service = new StructuredIdentitySessionService(
            systems, mock(UserJpaRepository.class), sessions, activeRoles, mock(TokenRevocationJpaRepository.class),
            mock(HmacIntegrityPersistenceSupport.class), snapshots, mock(SessionAuthzSnapshotPort.class),
            mock(LoginAttemptPersistenceSupport.class), mock(ConstraintRuleEngine.class), passwords, tokens, operators, mock(MutationAuditRecorder.class));

    @Test
    void validatesRoleChangeVersionAndSessionStateBeforeLoadingRolesOrWriting() {
        when(operators.requireCurrentOperator()).thenReturn(new OperatorContext(
                7, "qa-subject", "qa-user", "QA User", 1, "/1/", 17, "center",
                1, 4, false, Set.of(), Set.of(), List.of(), Map.of()));
        expectError(BusinessErrorCode.INVALID_ARGUMENT,
                () -> service.replaceSessionActiveRoles(new ReplaceSessionActiveRolesCommand(List.of(), -1)));
        var request = new ReplaceSessionActiveRolesCommand(List.of(2L), 4);
        expectError(BusinessErrorCode.UNAUTHENTICATED, () -> service.replaceSessionActiveRoles(request));

        SessionEntity session = new SessionEntity();
        session.setStatus("ACTIVE");
        session.setExpiresAt(Instant.now().minusSeconds(600));
        session.setVersion(5L);
        session.setSystemId(3L);
        when(sessions.findByIdForUpdate(17L)).thenReturn(Optional.of(session));
        expectError(BusinessErrorCode.UNAUTHENTICATED, () -> service.replaceSessionActiveRoles(request));

        session.setExpiresAt(Instant.now().plusSeconds(600));
        expectError(BusinessErrorCode.VERSION_CONFLICT, () -> service.replaceSessionActiveRoles(request));
        session.setVersion(4L);
        expectError(BusinessErrorCode.SYSTEM_NOT_FOUND, () -> service.replaceSessionActiveRoles(request));
        SystemEntity system = new SystemEntity();
        system.setStatus("DISABLED");
        when(systems.findById(3L)).thenReturn(Optional.of(system));
        expectError(BusinessErrorCode.FORBIDDEN, () -> service.replaceSessionActiveRoles(request));
        verifyNoInteractions(activeRoles, snapshots, tokens);
    }

    private static void expectError(BusinessErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(
                BusinessException.class, ex -> assertThat(ex.errorCode()).isEqualTo(code));
    }
}
