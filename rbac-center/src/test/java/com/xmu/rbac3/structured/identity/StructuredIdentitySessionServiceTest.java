package com.xmu.rbac3.structured.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.LoginCommand;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class StructuredIdentitySessionServiceTest {

    private final SystemJpaRepository systems = mock(SystemJpaRepository.class);
    private final UserJpaRepository users = mock(UserJpaRepository.class);
    private final SessionJpaRepository sessions = mock(SessionJpaRepository.class);
    private final SessionActiveRoleJpaRepository activeRoles = mock(SessionActiveRoleJpaRepository.class);
    private final RbacSnapshotPersistenceLoader snapshots = mock(RbacSnapshotPersistenceLoader.class);
    private final LoginAttemptPersistenceSupport attempts = mock(LoginAttemptPersistenceSupport.class);
    private final PasswordCryptoPort passwords = mock(PasswordCryptoPort.class);
    private final JwtTokenPort tokens = mock(JwtTokenPort.class);
    private final CurrentOperatorProvider operators = mock(CurrentOperatorProvider.class);
    private final StructuredIdentitySessionService service = new StructuredIdentitySessionService(
            systems, users, sessions, activeRoles, mock(TokenRevocationJpaRepository.class),
            mock(HmacIntegrityPersistenceSupport.class), snapshots, mock(SessionAuthzSnapshotPort.class),
            attempts, mock(ConstraintRuleEngine.class), passwords, tokens, operators, mock(MutationAuditRecorder.class));

    private static Stream<Arguments> invalidAudiences() {
        return Stream.of(
                Arguments.of(null, null),
                Arguments.of(null, List.of()),
                Arguments.of(null, Arrays.asList((String) null)),
                Arguments.of(null, List.of(" ")),
                Arguments.of(" ", List.of("first", "second")),
                Arguments.of("first", List.of("first", "second")),
                Arguments.of("first", List.of("second")));
    }

    @ParameterizedTest
    @MethodSource("invalidAudiences")
    void rejectsAmbiguousOrMissingTargetSystem(String code, List<String> codes) {
        expectError(BusinessErrorCode.INVALID_ARGUMENT,
                () -> StructuredIdentitySessionService.resolveSingleTargetSystemCode(code, codes));
    }

    @Test
    void trimsSingleTargetFromEitherSupportedInput() {
        assertThat(StructuredIdentitySessionService.resolveSingleTargetSystemCode(" center ", null)).isEqualTo("center");
        assertThat(StructuredIdentitySessionService.resolveSingleTargetSystemCode(null, List.of(" center ")))
                .isEqualTo("center");
        assertThat(StructuredIdentitySessionService.resolveSingleTargetSystemCode("center", List.of(" center ")))
                .isEqualTo("center");
    }

    @Test
    void appliesBothCharacterAndUtf8LengthBoundariesToOrdinaryPasswordInputs() {
        for (String acceptable : List.of("a".repeat(8), "a".repeat(64), "课".repeat(24))) {
            assertThatCode(() -> StructuredIdentitySessionService.validateNewPasswordPolicy(acceptable))
                    .doesNotThrowAnyException();
        }
        for (String rejected : List.of("a".repeat(7), "a".repeat(65), "课".repeat(24) + "a")) {
            expectError(BusinessErrorCode.INVALID_ARGUMENT,
                    () -> StructuredIdentitySessionService.validateNewPasswordPolicy(rejected));
        }
    }

    @Test
    void checksSystemBeforeLookingUpTheAccountAndDoesNotIssueTokensOnFailure() {
        var command = new LoginCommand(" qa-user ", "fixture-password", null, "center", null);
        expectError(BusinessErrorCode.INVALID_ARGUMENT, () -> service.login(null));
        expectError(BusinessErrorCode.SYSTEM_NOT_FOUND, () -> service.login(command));
        SystemEntity system = new SystemEntity();
        system.setStatus("DISABLED");
        when(systems.findByCode("center")).thenReturn(Optional.of(system));
        expectError(BusinessErrorCode.FORBIDDEN, () -> service.login(command));
        verifyNoInteractions(users, passwords, tokens, sessions);
    }

    @Test
    void refusesInactiveAndLockedAccountsBeforeCheckingPassword() {
        SystemEntity system = new SystemEntity();
        system.setStatus("ENABLED");
        when(systems.findByCode("center")).thenReturn(Optional.of(system));
        UserEntity user = new UserEntity();
        user.setId(7L);
        user.setSubject("qa-subject");
        user.setStatus("DISABLED");
        when(users.findByUsername("qa-user")).thenReturn(Optional.of(user));
        var command = new LoginCommand(" qa-user ", "fixture-password", null, "center", null);

        expectError(BusinessErrorCode.UNAUTHENTICATED, () -> service.login(command));
        user.setStatus("ACTIVE");
        user.setLockedUntil(Instant.now().plusSeconds(600));
        expectError(BusinessErrorCode.ACCOUNT_LOCKED, () -> service.login(command));
        verifyNoInteractions(passwords, tokens, sessions);
    }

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
