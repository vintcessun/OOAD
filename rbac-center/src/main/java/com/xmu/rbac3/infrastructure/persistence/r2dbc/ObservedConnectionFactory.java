package com.xmu.rbac3.infrastructure.persistence.r2dbc;

import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.Stage;
import io.r2dbc.pool.ConnectionPoolConfiguration;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Lifecycle;
import io.r2dbc.spi.Wrapped;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.r2dbc.connection.DelegatingConnectionFactory;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.pool.PoolMetricsRecorder;

/** 将租约计时状态放在物理连接上，由池的分配、归还与销毁回调统一处理。 */
public final class ObservedConnectionFactory extends DelegatingConnectionFactory {

    private final ReactiveReadMetrics metrics;

    /** 用物理连接包装器接收池回调，保留原驱动元数据和连接接口。 */
    public ObservedConnectionFactory(ConnectionFactory driver, ReactiveReadMetrics metrics) {
        super(driver);
        this.metrics = metrics;
    }

    /** 每个物理连接只创建一个计时器，避免逐次借用时分配代理。 */
    @Override
    public Mono<? extends Connection> create() {
        return super.create().map(this::observeConnection);
    }

    /** 获取实际 pending 等待及归还前持有时间，避免将连接对象写入额外的全局表。 */
    public static void observePool(ConnectionPoolConfiguration.Builder builder, ReactiveReadMetrics metrics) {
        builder.postAllocate(connection -> Mono.fromRunnable(((Lease) connection)::start))
                .preRelease(connection -> Mono.fromRunnable(((Lease) connection)::release))
                .metricsRecorder(new PendingRecorder(metrics));
    }

    /** 连接包装仅处理租约生命周期，其余操作直接委托给驱动。 */
    private Connection observeConnection(Connection connection) {
        AtomicLong borrowedAt = new AtomicLong();
        Class<?>[] interfaces = connection instanceof Lifecycle
                ? new Class<?>[]{Connection.class, Wrapped.class, Lease.class, Lifecycle.class}
                : new Class<?>[]{Connection.class, Wrapped.class, Lease.class};
        return (Connection) Proxy.newProxyInstance(ObservedConnectionFactory.class.getClassLoader(), interfaces,
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "start" -> { borrowedAt.set(System.nanoTime()); return null; }
                        case "release" -> { finishLease(borrowedAt, SignalType.ON_COMPLETE); return null; }
                        case "close" -> {
                            return Mono.defer(() -> {
                                finishLease(borrowedAt, SignalType.ON_ERROR);
                                return Mono.from(connection.close());
                            });
                        }
                        case "unwrap" -> {
                            if (method.getParameterCount() == 0) {
                                return connection;
                            }
                            return InvocationHandler.invokeDefault(proxy, method, args);
                        }
                        case "equals" -> { return proxy == args[0]; }
                        case "hashCode" -> { return System.identityHashCode(proxy); }
                        default -> {
                            try {
                                return method.invoke(connection, args);
                            } catch (InvocationTargetException error) {
                                throw error.getCause();
                            }
                        }
                    }
                });
    }

    /** 在归还或销毁的首个回调完成单次租约计时。 */
    private void finishLease(AtomicLong borrowedAt, SignalType result) {
        long start = borrowedAt.getAndSet(0);
        if (start != 0) {
            metrics.record(Stage.CONNECTION_LEASE, result, start);
        }
    }

    private interface Lease {
        /** 开始计量当前租约。 */
        void start();
        /** 完成当前租约计量。 */
        void release();
    }

    /** Reactor Pool 的固定回调中仅使用真实等待时间。 */
    private record PendingRecorder(ReactiveReadMetrics metrics) implements PoolMetricsRecorder {
        @Override public void recordPendingSuccessAndLatency(long millis) {
            metrics.recordPoolWait(SignalType.ON_COMPLETE, millis);
        }
        @Override public void recordPendingFailureAndLatency(long millis) {
            metrics.recordPoolWait(SignalType.ON_ERROR, millis);
        }
        @Override public void recordAllocationSuccessAndLatency(long millis) { }
        @Override public void recordAllocationFailureAndLatency(long millis) { }
        @Override public void recordResetLatency(long millis) { }
        @Override public void recordDestroyLatency(long millis) { }
        @Override public void recordRecycled() { }
        @Override public void recordLifetimeDuration(long millis) { }
        @Override public void recordIdleTime(long millis) { }
        @Override public void recordSlowPath() { }
        @Override public void recordFastPath() { }
    }
}
