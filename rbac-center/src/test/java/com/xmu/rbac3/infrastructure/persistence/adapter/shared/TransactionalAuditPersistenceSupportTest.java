package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.AuditLogViewEntry;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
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
    private final TransactionalAuditPersistenceSupport support = new TransactionalAuditPersistenceSupport(
            audits, users, fields, logs, mock(CurrentOperatorProvider.class), mock(SessionAuthzSnapshotPort.class),
            new ObjectMapper(), mock(PlatformTransactionManager.class));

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
