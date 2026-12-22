package com.xmu.rbac3.log01;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.infrastructure.mongo.MongoOperationalLogAdapter;
import com.xmu.rbac3.infrastructure.mongo.MongoOperationalLogAdapter.OperationLogDoc;
import com.xmu.rbac3.infrastructure.mongo.MongoOperationalLogAdapter.SecurityLogDoc;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort.OperationLogEntry;
import com.xmu.rbac3.service.port.log.OperationalLogPort.SecurityLogEntry;
import com.xmu.rbac3.service.port.log.OperationalLogPort.SystemLogQuery;
import java.time.Instant;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

@ExtendWith(MockitoExtension.class)
class Log01MongoOperationalLogAdapterWhiteBoxTest {

    private static final Instant FROM = Instant.parse("2026-06-01T08:00:00Z");
    private static final Instant TO = FROM.plusSeconds(60);
    @Mock private ObjectProvider<MongoTemplate> sync;
    @Mock private ObjectProvider<ReactiveMongoTemplate> reactive;
    @Mock private MongoTemplate mongo;

    @Test
    void countsBeforePagingAndPushesTheCombinedOperationFiltersToMongo() {
        when(sync.getIfAvailable()).thenReturn(mongo);
        var predicates = List.of(new Document("traceId", "qa-trace"), new Document("systemCode", "center"),
                new Document("occurredAt", new Document("$gte", FROM).append("$lte", TO)),
                new Document("outcome", "DENIED"), new Document("durationMs", new Document("$gte", 25L)));
        when(mongo.count(any(Query.class), eq(OperationLogDoc.class))).thenAnswer(call -> {
            Query count = call.getArgument(0);
            assertThat(count.getSkip()).isZero();
            assertThat(count.getLimit()).isZero();
            assertThat(count.getQueryObject().getList("$and", Document.class)).containsExactlyInAnyOrderElementsOf(predicates);
            return 21L;
        });
        when(mongo.find(any(Query.class), eq(OperationLogDoc.class))).thenReturn(List.of(new OperationLogDoc(
                "row-1", "qa-trace", "ddd", "APPLICATION", "center", "GET", "/reports", "qa-user",
                "ReportService", "lookup", 30L, "DENIED", 403, "FORBIDDEN", null, FROM)));

        var result = adapter().querySystemLogs(new SystemLogQuery(
                "OPERATION", " qa-trace ", " center ", null, " DENIED ", 25L, FROM, TO, 3, 10));

        assertThat(result.total()).isEqualTo(21);
        assertThat(result.items()).singleElement().satisfies(item -> assertThat(item)
                .containsEntry("traceId", "qa-trace").containsEntry("durationMs", 30L));
        var query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(query.capture(), eq(OperationLogDoc.class));
        assertThat(query.getValue().getSkip()).isEqualTo(20L);
        assertThat(query.getValue().getLimit()).isEqualTo(10);
        assertThat(query.getValue().getSortObject()).isEqualTo(new Document("occurredAt", -1));
        assertThat(query.getValue().getQueryObject().getList("$and", Document.class)).containsExactlyInAnyOrderElementsOf(predicates);
    }

    @Test
    void choosesTheSecurityCollectionAndUsesItsEventTypeFilter() {
        when(sync.getIfAvailable()).thenReturn(mongo);
        when(mongo.find(any(Query.class), eq(SecurityLogDoc.class))).thenReturn(List.of());

        adapter().querySystemLogs(new SystemLogQuery("SECURITY", null, null, " ACCOUNT_LOCKED ",
                "DENIED", 25L, null, null, 1, 20));

        var query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).count(any(Query.class), eq(SecurityLogDoc.class));
        verify(mongo).find(query.capture(), eq(SecurityLogDoc.class));
        assertThat(query.getValue().getQueryObject().getList("$and", Document.class))
                .containsExactly(new Document("eventType", "ACCOUNT_LOCKED"));
    }

    @Test
    void redactsTheCredentialBeforeWritingTheSecurityDocument() {
        when(sync.getIfAvailable()).thenReturn(mongo);
        adapter().recordSecurityEvent(new SecurityLogEntry(null, "qa-trace", "ddd", "LOGIN_REJECTED",
                "WARN", "center", "qa-user", null, null, "Login failed: Bearer fixture-token", FROM));

        var saved = ArgumentCaptor.forClass(SecurityLogDoc.class);
        verify(mongo).insert(saved.capture());
        assertThat(saved.getValue().detail()).isEqualTo("Login failed: Bearer [REDACTED]");
        assertThat(saved.getValue().traceId()).isEqualTo("qa-trace");
    }

    @Test
    void rejectsInvalidQueryParametersBeforeOpeningTheStore() {
        assertThatThrownBy(() -> adapter().querySystemLogs(new SystemLogQuery(
                "OPERATION", null, null, null, null, null, TO, FROM, 1, 10)))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT));
        verifyNoInteractions(sync, mongo);
    }

    @Test
    void translatesReadFailuresAndKeepsLoggingWriteFailuresOutOfTheBusinessCall() {
        when(sync.getIfAvailable()).thenReturn(mongo);
        when(mongo.count(any(Query.class), eq(OperationLogDoc.class))).thenThrow(new IllegalStateException("fixture store unavailable"));
        when(mongo.insert(any(OperationLogDoc.class))).thenThrow(new IllegalStateException("fixture write unavailable"));

        assertThatThrownBy(() -> adapter().querySystemLogs(new SystemLogQuery(
                "OPERATION", null, null, null, null, null, null, null, 1, 10)))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.LOG_STORE_UNAVAILABLE));
        assertThatCode(() -> adapter().recordOperationLog(new OperationLogEntry(null, "qa-trace", "ddd",
                "APPLICATION", "center", "GET", "/reports", "qa-user", "ReportService", "lookup", 5, "SUCCESS",
                200, null, null, FROM))).doesNotThrowAnyException();
        verifyNoInteractions(reactive);
    }

    private MongoOperationalLogAdapter adapter() {
        return new MongoOperationalLogAdapter(sync, reactive);
    }
}
