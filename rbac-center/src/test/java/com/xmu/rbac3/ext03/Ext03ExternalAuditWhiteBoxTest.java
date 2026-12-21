package com.xmu.rbac3.ext03;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.TransactionalAuditPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.AuditLogJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditWriteDisposition;
import com.xmu.rbac3.service.port.log.AuditLogPort.ExternalAuditWriteCommand;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class Ext03ExternalAuditWhiteBoxTest {

    private static final String SOURCE = "course-project-management";
    private static final String EVENT = "COURSE_UPDATED";

    private final AuditLogJpaRepository audits = mock(AuditLogJpaRepository.class);
    private final OperationalLogPort logs = mock(OperationalLogPort.class);
    private final CurrentOperatorProvider operator = mock(CurrentOperatorProvider.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final TransactionalAuditPersistenceSupport support = new TransactionalAuditPersistenceSupport(
            audits, mock(UserJpaRepository.class), mock(FieldEncryptionPort.class), logs, operator,
            mock(SessionAuthzSnapshotPort.class), new ObjectMapper(), transactionManager);

    @BeforeEach
    void createTransactionStatuses() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
    }

    @Test
    void normalizesExternalScopeAndReplaysWithoutASecondProjection() {
        when(operator.requireCurrentOperator()).thenReturn(reviewer());
        when(audits.saveAndFlush(any())).thenAnswer(invocation -> {
            AuditLogEntity saved = invocation.getArgument(0);
            saved.setId(51L);
            when(audits.findByRequestId(saved.getRequestId())).thenReturn(Optional.of(saved));
            return saved;
        });
        var command = new ExternalAuditWriteCommand(" " + "x".repeat(64) + " ", " " + EVENT + " ", " Course ", " 23 ",
                " Course Planning ", Map.of("classId", " cpm-class-105 ", "termId", "old"),
                Map.of("termId", 12, "classId", " "));

        var created = support.writeExternalAuditIdempotent(command);
        var replayed = support.writeExternalAuditIdempotent(command);
        assertThat(created.disposition()).isEqualTo(AuditWriteDisposition.CREATED);
        assertThat(replayed.disposition()).isEqualTo(AuditWriteDisposition.REPLAYED);
        assertThat(replayed.item()).isEqualTo(created.item());
        assertThat(created.item().termId()).isEqualTo("cpm-term-12");
        assertThat(created.item().courseId()).isEqualTo("cpm-course-23");
        assertThat(created.item().classId()).isEqualTo("cpm-class-105");
        verify(audits).saveAndFlush(any());
        verify(logs).projectAuditViewAfterCommit(any());
    }

    @Test
    void ext03RollsBackTheFailedInsertBeforeReadingTheWinnerInANewTransaction() {
        String requestId = "qa-ext03-race";
        var insert = new SimpleTransactionStatus();
        var replay = new SimpleTransactionStatus();
        when(transactionManager.getTransaction(any())).thenReturn(insert, replay);
        when(operator.requireCurrentOperator()).thenReturn(reviewer());
        var winner = new AtomicReference<AuditLogEntity>();
        when(audits.findByRequestId(requestId)).thenAnswer(invocation -> Optional.ofNullable(winner.get()));
        when(audits.saveAndFlush(any())).thenAnswer(invocation -> {
            AuditLogEntity savedByOtherRequest = invocation.getArgument(0);
            savedByOtherRequest.setId(51L);
            winner.set(savedByOtherRequest);
            throw new DataIntegrityViolationException("duplicate requestId from a concurrent insert");
        });

        var result = support.writeExternalAuditIdempotent(externalEntry(requestId));

        assertThat(result.disposition()).isEqualTo(AuditWriteDisposition.REPLAYED);
        assertThat(result.item().id()).isEqualTo(51L);
        var calls = inOrder(transactionManager, audits);
        calls.verify(transactionManager).getTransaction(any());
        calls.verify(audits).findByRequestId(requestId);
        calls.verify(audits).saveAndFlush(any());
        calls.verify(transactionManager).rollback(insert);
        calls.verify(transactionManager).getTransaction(any());
        calls.verify(audits).findByRequestId(requestId);
        calls.verify(transactionManager).commit(replay);
        verifyNoInteractions(logs);
    }

    @Test
    void ext03PreservesTheDatabaseFailureWhenNoCommittedWinnerExists() {
        String requestId = "qa-ext03-no-winner";
        when(operator.requireCurrentOperator()).thenReturn(reviewer());
        when(audits.findByRequestId(requestId)).thenReturn(Optional.empty());
        var rejected = new DataIntegrityViolationException("fixture constraint violation on a different column");
        when(audits.saveAndFlush(any())).thenThrow(rejected);

        assertThatThrownBy(() -> support.writeExternalAuditIdempotent(externalEntry(requestId))).isSameAs(rejected);
        verifyNoInteractions(logs);
    }

    @Test
    void rejectsOverlengthExternalRequestIdBeforeReadingOrWriting() {
        var command = new ExternalAuditWriteCommand("x".repeat(65), EVENT, null, null, "Course Planning", null, null);
        assertThatThrownBy(() -> support.writeExternalAuditIdempotent(command))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT));
        verifyNoInteractions(operator, audits, logs);
    }

    private static OperatorContext reviewer() {
        return new OperatorContext(15, "qa-reviewer", "reviewer", "QA Reviewer", 1, "/1/", 4, SOURCE,
                1, 1, false, Set.of(2L), Set.of(2L), List.of("REVIEWER"), Map.of());
    }

    private static ExternalAuditWriteCommand externalEntry(String requestId) {
        return new ExternalAuditWriteCommand(requestId, EVENT, "course", "23", "Course Planning", null, Map.of("score", 88));
    }
}
