package com.xmu.rbac3.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.api.common.DataResourceExceptionDiagnostics;
import com.xmu.rbac3.infrastructure.crypto.Rs256JwtTokenAdapter;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.infrastructure.mongo.MongoOperationalLogAdapter;
import com.xmu.rbac3.infrastructure.security.ReactiveSessionAuthzResolver;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.R2dbcTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcProperties;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;
import reactor.pool.PoolAcquirePendingLimitException;
import reactor.test.StepVerifier;

class ReactiveReadResourceTest {

    private static final Duration BOUND = Duration.ofSeconds(3);

    /** 同时验证两种协议、健康探针绕过及取消后恢复。 */
    @Test
    void admissionRejectsBeforeWorkAndReleasesPermits() {
        var meters = new SimpleMeterRegistry();
        try {
            var config = new ReactiveFullPowerSecurityConfig(mock(JwtTokenPort.class),
                    mock(ReactiveSessionAuthzResolver.class), mock(MongoOperationalLogAdapter.class),
                    new ObjectMapper(), new ReactiveReadMetrics(null), BOUND, BOUND);
            var filter = config.reactiveAdmissionFilter(1, meters);
            var external = exchange("/auth/me");
            var admin = exchange("/api/v1/authorization/evaluations");
            StepVerifier.create(filter.filter(exchange("/auth/api-permissions"), ignored -> Mono.never()))
                    .then(() -> {
                        assertThat(meters.get("rbac.reactive.admission.inflight").gauge().value()).isEqualTo(1);
                        filter.filter(external, ignored -> Mono.error(new AssertionError("must reject before work"))).block(BOUND);
                        filter.filter(admin, ignored -> Mono.error(new AssertionError("must reject before work"))).block(BOUND);
                        filter.filter(exchange("/actuator/health"), ignored -> Mono.empty()).block(BOUND);
                    })
                    .thenCancel().verify(BOUND);
            assertThat(external.getResponse().getStatusCode().value()).isEqualTo(503);
            assertThat(external.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
            assertThat(external.getResponse().getBodyAsString().block(BOUND)).contains("\"code\":\"OVERLOADED\"");
            assertThat(admin.getResponse().getBodyAsString().block(BOUND))
                    .contains("\"error\":{", "\"status\":503", "\"traceId\"");
            StepVerifier.create(filter.filter(exchange("/auth/me"), ignored -> { throw new IllegalStateException("sync"); }))
                    .expectErrorMessage("sync").verify(BOUND);
            StepVerifier.create(filter.filter(exchange("/auth/me"), ignored -> Mono.error(new IllegalStateException("async"))))
                    .expectErrorMessage("async").verify(BOUND);
            filter.filter(exchange("/auth/me"), ignored -> Mono.empty()).block(BOUND);
            assertThat(meters.get("rbac.reactive.admission.inflight").gauge().value()).isZero();
            assertThat(meters.get("rbac.reactive.admission.accepted").counter().count()).isEqualTo(4);
            assertThat(meters.get("rbac.reactive.admission.rejected").counter().count()).isEqualTo(2);
        } finally {
            meters.close();
        }
    }

    /** 验证实际 Reactor 池的等待队列上限、等待取消以及获取超时后的恢复。 */
    @Test
    void poolRejectsExtraWaitersAndRemovesCancelledAndTimedOutAcquisitions() {
        var settings = new R2dbcProperties.Pool();
        settings.setInitialSize(0);
        settings.setMaxSize(1);
        settings.setMaxAcquireTime(Duration.ofMillis(750));
        var meters = new SimpleMeterRegistry();
        try {
            var pool = ReactiveReadDataConfig.createPool(ConnectionFactories.get("r2dbc:h2:mem:///rbac_lifecycle"),
                    settings, null, new ReactiveReadMetrics(meters));
            try {
                var poolMetrics = pool.getMetrics().orElseThrow();
                assertThat(poolMetrics.getMaxPendingAcquireSize()).isEqualTo(1);
                Connection held = pool.create().block(BOUND);
                try {
                    StepVerifier.create(pool.create())
                            .then(() -> {
                                assertThat(poolMetrics.pendingAcquireSize()).isEqualTo(1);
                                StepVerifier.create(pool.create()).expectErrorSatisfies(error -> {
                                    assertThat(error).isInstanceOf(PoolAcquirePendingLimitException.class);
                                    assertThat(DataResourceExceptionDiagnostics.isDataResourceFailure(error)).isTrue();
                                }).verify(BOUND);
                            }).thenCancel().verify(BOUND);
                    await().atMost(BOUND).until(() -> poolMetrics.pendingAcquireSize() == 0);
                    StepVerifier.create(pool.create()).expectError(R2dbcTimeoutException.class).verify(BOUND);
                    await().atMost(BOUND).until(() -> poolMetrics.pendingAcquireSize() == 0);
                } finally {
                    Mono.from(held.close()).block(BOUND);
                }
                var client = DatabaseClient.create(pool);
                StepVerifier.create(client.inConnection(connection ->
                                Mono.from(connection.createStatement("SELECT 1").execute())
                                        .flatMap(result -> Mono.from(result.map((row, metadata) -> row.get(0, Integer.class))))
                                        .then(Mono.never())))
                        .then(() -> await().atMost(BOUND).until(() -> poolMetrics.acquiredSize() == 1))
                        .thenCancel().verify(BOUND);
                await().atMost(BOUND).until(() -> poolMetrics.acquiredSize() == 0);
                assertThat(client.sql("SELECT 1 AS n").map((row, meta) -> row.get("n", Integer.class))
                        .one().block(BOUND)).isEqualTo(1);
                await().atMost(BOUND).until(() -> meters.get("rbac.reactive.stage")
                        .tags("stage", "connection_lease", "result", "on_complete").timer().count() >= 2);
            } finally {
                pool.disposeLater().block(BOUND);
            }
        } finally {
            meters.close();
        }
    }

    /** Mongo 运行日志等待期间仍持有入口名额，日志超时后取消写入并归还。 */
    @Test
    void operationLogTimeoutEndsTheAdmittedRequest() {
        var meters = new SimpleMeterRegistry();
        AtomicBoolean cancelled = new AtomicBoolean();
        ReactiveMongoTemplate mongo = mock(ReactiveMongoTemplate.class);
        when(mongo.insert(any(MongoOperationalLogAdapter.OperationLogDoc.class)))
                .thenReturn(Mono.<MongoOperationalLogAdapter.OperationLogDoc>never().doOnCancel(() -> cancelled.set(true)));
        var beans = new StaticListableBeanFactory(Map.of("reactiveMongo", mongo));
        var mongoLogs = new MongoOperationalLogAdapter(
                beans.getBeanProvider(MongoTemplate.class), beans.getBeanProvider(ReactiveMongoTemplate.class));
        try {
            var config = new ReactiveFullPowerSecurityConfig(mock(JwtTokenPort.class),
                    mock(ReactiveSessionAuthzResolver.class), mongoLogs, new ObjectMapper(),
                    new ReactiveReadMetrics(meters), BOUND, Duration.ofMillis(100));
            var admission = config.reactiveAdmissionFilter(1, meters);
            var requestLog = config.reactiveMongoOperationLoggingFilter();
            StepVerifier.withVirtualTime(() -> admission.filter(exchange("/auth/me"),
                            request -> requestLog.filter(request, ignored -> Mono.empty())))
                    .expectSubscription()
                    .then(() -> assertThat(meters.get("rbac.reactive.admission.inflight").gauge().value()).isEqualTo(1))
                    .thenAwait(Duration.ofMillis(100)).expectComplete().verify(BOUND);
            assertThat(cancelled).isTrue();
            assertThat(meters.get("rbac.reactive.admission.inflight").gauge().value()).isZero();
        } finally {
            meters.close();
        }
    }

    /** 本地临时签名密钥签发的令牌到期后仍得到既有错误码。 */
    @Test
    void expiredSignedTokenFailsWithTheExistingCode() {
        var jwt = new Rs256JwtTokenAdapter("local-contract", "contract-key", 1, true, "", "", "");
        var token = jwt.issueToken("contract-user", 1, "contract-app", 0);
        await().atMost(BOUND).untilAsserted(() -> assertThatThrownBy(() -> jwt.parseAndVerify(token.accessToken()))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.TOKEN_EXPIRED)));
    }

    /** 构造无网络连接的 WebFlux 交换。 */
    private static MockServerWebExchange exchange(String path) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(path));
    }
}
