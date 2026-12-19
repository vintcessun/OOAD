package com.xmu.rbac3.infrastructure.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.EnumMap;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

/** WebFlux 读链路的固定阶段计量，关闭时直接返回原始发布者。 */
public final class ReactiveReadMetrics {

    public enum Stage {
        REQUEST, RESPONSE, JWT, TOKEN_STATE, SESSION_HEADER, SNAPSHOT_INPUTS, SNAPSHOT_DERIVATION,
        ACTIVE_ROLE_DISPLAY, ACTIVE_ROLE_HINTS, SIMULATION_PRE, SIMULATION_READ, SIMULATION_POST, SIMULATION_POLICY,
        MONGO_OPERATION, REDIS_READ, SQL, CONNECTION_ACQUIRE, CONNECTION_LEASE
    }

    public enum Cache {
        SESSION_SNAPSHOT, DEPARTMENT_PAGE, DEPARTMENT_USERS, USER_LOOKUP
    }

    public enum CacheResult {
        HIT, MISS, INVALID, UNAVAILABLE, WRITE_FAILED
    }

    private final EnumMap<Stage, EnumMap<SignalType, Timer>> timers = new EnumMap<>(Stage.class);
    private final EnumMap<Cache, EnumMap<CacheResult, Counter>> cacheReads = new EnumMap<>(Cache.class);
    private final Counter simulationRetries;
    private final Counter sqlExecutions;

    /** 预注册固定标签，避免在请求中用路径或标识拼装指标。 */
    public ReactiveReadMetrics(MeterRegistry registry) {
        if (registry == null) {
            simulationRetries = null;
            sqlExecutions = null;
            return;
        }
        for (Stage stage : Stage.values()) {
            var byResult = new EnumMap<SignalType, Timer>(SignalType.class);
            for (SignalType result : new SignalType[]{SignalType.ON_COMPLETE, SignalType.ON_ERROR, SignalType.CANCEL}) {
                byResult.put(result, registry.timer("rbac.reactive.stage", "stage", label(stage), "result", label(result)));
            }
            timers.put(stage, byResult);
        }
        for (Cache cache : Cache.values()) {
            var byResult = new EnumMap<CacheResult, Counter>(CacheResult.class);
            for (CacheResult result : CacheResult.values()) {
                byResult.put(result, registry.counter("rbac.reactive.cache", "cache", label(cache), "result", label(result)));
            }
            cacheReads.put(cache, byResult);
        }
        simulationRetries = registry.counter("rbac.reactive.simulation.retries");
        sqlExecutions = registry.counter("rbac.reactive.sql.executed");
    }

    /** 避免在关闭诊断时装配额外的 SQL 或连接代理。 */
    public boolean enabled() {
        return simulationRetries != null;
    }

    /** 在请求订阅时开始计量单值阶段，区分正常、错误和取消。 */
    public <T> Mono<T> observe(Stage stage, Mono<T> source) {
        return enabled() ? Mono.defer(() -> {
            long start = System.nanoTime();
            return source.doFinally(result -> record(stage, result, start));
        }) : source;
    }

    /** 计量多值驱动发布者的终止，避免记录 SQL 或绑定参数。 */
    public <T> Flux<T> observe(Stage stage, Flux<T> source) {
        return enabled() ? Flux.defer(() -> {
            long start = System.nanoTime();
            return source.doFinally(result -> record(stage, result, start));
        }) : source;
    }

    /** 计量当前线程中的验签和策略推导，保留原异常。 */
    public <T> T measure(Stage stage, Supplier<T> work) {
        if (!enabled()) {
            return work.get();
        }
        long start = System.nanoTime();
        SignalType result = SignalType.ON_ERROR;
        try {
            T value = work.get();
            result = SignalType.ON_COMPLETE;
            return value;
        } finally {
            record(stage, result, start);
        }
    }

    /** 完成跨发布者边界的观测，例如连接从取得到归还。 */
    public void record(Stage stage, SignalType result, long startNanos) {
        if (enabled()) {
            timers.get(stage).get(result).record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        }
    }

    /** 使用 Reactor Pool 回调报告的等待时长。 */
    public void recordPoolWait(SignalType result, long millis) {
        timers.get(Stage.CONNECTION_ACQUIRE).get(result).record(millis, TimeUnit.MILLISECONDS);
    }

    /** 记录 Redis 命中或回退原因。 */
    public void cache(Cache cache, CacheResult result) {
        if (enabled()) {
            cacheReads.get(cache).get(result).increment();
        }
    }

    /** 仅在版本不一致且确实发起下一次读取时累计。 */
    public void simulationRetry() {
        if (enabled()) {
            simulationRetries.increment();
        }
    }

    /** 在真正订阅语句执行时计数，与结果如何终止无关。 */
    public void sqlExecution() {
        if (enabled()) {
            sqlExecutions.increment();
        }
    }

    /** 将固定枚举名转换为指标标签。 */
    private static String label(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
