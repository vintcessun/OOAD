package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.AuditLogJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditLogItemView;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditLogSearchQuery;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditWriteDisposition;
import com.xmu.rbac3.service.port.log.AuditLogPort.ExternalAuditWriteCommand;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.AuditLogViewEntry;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class TransactionalAuditPersistenceSupportTest {

    private static final Instant AT = Instant.parse("2026-01-12T09:00:00Z");
    private static final String SOURCE = "course-project-management";
    private static final String EVENT = "COURSE_UPDATED";

    private final AuditLogJpaRepository audits = mock(AuditLogJpaRepository.class);
    private final UserJpaRepository users = mock(UserJpaRepository.class);
    private final FieldEncryptionPort fields = mock(FieldEncryptionPort.class);
    private final OperationalLogPort logs = mock(OperationalLogPort.class);
    private final CurrentOperatorProvider operator = mock(CurrentOperatorProvider.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final TransactionalAuditPersistenceSupport support = new TransactionalAuditPersistenceSupport(
            audits, users, fields, logs, operator, mock(SessionAuthzSnapshotPort.class), new ObjectMapper(), transactionManager);

    @BeforeEach
    void createTransactionStatuses() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
    }

    @ParameterizedTest
    @CsvSource({"0,20", "1,0", "1,101"})
    void rejectsInvalidPaginationBeforeReading(int page, int size) {
        assertThatThrownBy(() -> support.queryAuditLogs(search(page, size, AT, AT)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT));
        verifyNoInteractions(audits, users);
    }

    @Test
    void rejectsReversedDatesBeforeReading() {
        assertThatThrownBy(() -> support.queryAuditLogs(search(1, 20, AT.plusSeconds(1), AT)))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT));
        verifyNoInteractions(audits);
    }

    @Test
    void combinesFiltersAndPaginatesEqualTimestampsInDescendingIdOrder() {
        UserEntity deleted = new UserEntity();
        deleted.setStatus("DELETED");
        when(users.findById(15L)).thenReturn(Optional.of(deleted));
        when(fields.decryptAuditActorName("qa-20", "fixture-ciphertext", "fixture-nonce", "fixture-key")).thenReturn("QA Reviewer");

        AuditLogEntity olderId = row(10, item -> item.setActorSubject("qa-reviewer"));
        AuditLogEntity newerId = row(20, item -> {
            item.setObjectId("course-planning");
            item.setTarget(null);
            item.setActorSubject(null);
            item.setActorNameCiphertext("fixture-ciphertext");
            item.setActorNameNonce("fixture-nonce");
            item.setPiiKeyVersion("fixture-key");
            item.setBeforeJson("invalid-json");
            item.setActorRolesJson("invalid-json");
        });
        when(audits.findAll()).thenAnswer(invocation -> new ArrayList<>(List.of(
                olderId, newerId,
                row(21, item -> item.setSourceSystemCode("other")),
                row(22, item -> item.setActorId(99L)),
                row(23, item -> item.setEventType("OTHER")),
                row(24, item -> item.setTermId("other")),
                row(25, item -> item.setCourseId("other")),
                row(26, item -> item.setClassId("other")),
                row(27, item -> item.setOccurredAt(AT.minusSeconds(1))),
                row(28, item -> item.setOccurredAt(AT.plusSeconds(1))),
                row(29, item -> item.setTarget("Another activity")),
                row(30, item -> item.setActorSubject("someone")))));

        var first = support.queryAuditLogs(search(1, 1, AT, AT));
        assertThat(first.total()).isEqualTo(2);
        assertThat(first.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(20L);
            assertThat(item.before()).isNull();
            assertThat(item.actor().name()).isEqualTo("QA Reviewer");
            assertThat(item.actor().roles()).isEmpty();
            assertThat(item.actor().deleted()).isTrue();
        });
        assertThat(support.queryAuditLogs(search(2, 1, AT, AT)).items())
                .extracting(AuditLogItemView::id).containsExactly(10L);
        assertThat(support.queryAuditLogs(search(3, 1, AT, AT)).items()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void projectsLocalAuditOnlyOnSuccessfulCommit(boolean committed) {
        when(audits.save(any())).thenAnswer(invocation -> {
            AuditLogEntity saved = invocation.getArgument(0);
            saved.setId(51L);
            return saved;
        });
        TransactionSynchronizationManager.initSynchronization();
        try {
            support.writeLocalSuccessAuditInCurrentTx(EVENT, "course", "23", null, null, Map.of("name", "Pilot"));
            verify(audits).save(any());
            verifyNoInteractions(logs);
            List<TransactionSynchronization> callbacks = TransactionSynchronizationManager.getSynchronizations();
            assertThat(callbacks).hasSize(1);
            if (committed) {
                callbacks.forEach(TransactionSynchronization::afterCommit);
                ArgumentCaptor<AuditLogViewEntry> event = ArgumentCaptor.forClass(AuditLogViewEntry.class);
                verify(logs).projectAuditViewAfterCommit(event.capture());
                assertThat(event.getValue().sourceSystemCode()).isEqualTo("rbac-center");
                assertThat(event.getValue().target()).isEqualTo(EVENT);
                assertThat(event.getValue().beforeSnapshot()).isNull();
                assertThat(event.getValue().afterSnapshot()).containsEntry("name", "Pilot");
            } else {
                callbacks.forEach(callback -> callback.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
                verifyNoInteractions(logs);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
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

    private static AuditLogSearchQuery search(int page, int size, Instant from, Instant to) {
        return new AuditLogSearchQuery(SOURCE, " REVIEWER ", 15L, " PLANNING ", " course_updated ",
                " cpm-term-12 ", " cpm-course-23 ", " cpm-class-105 ", from, to, page, size);
    }

    private static AuditLogEntity row(long id, Consumer<AuditLogEntity> edit) {
        AuditLogEntity row = new AuditLogEntity();
        row.setId(id);
        row.setRequestId("qa-" + id);
        row.setSourceSystemCode(SOURCE);
        row.setActorId(15L);
        row.setActorSubject("qa-reviewer");
        row.setActorRolesJson("[\"REVIEWER\"]");
        row.setEventType(EVENT);
        row.setTarget("Course Planning");
        row.setTermId("cpm-term-12");
        row.setCourseId("cpm-course-23");
        row.setClassId("cpm-class-105");
        row.setOccurredAt(AT);
        edit.accept(row);
        return row;
    }
}
