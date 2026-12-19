package com.xmu.rbac3.config;

import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.Stage;
import com.xmu.rbac3.infrastructure.persistence.r2dbc.ObservedConnectionFactory;
import io.micrometer.core.instrument.MeterRegistry;
import io.r2dbc.pool.ConnectionPool;
import io.r2dbc.pool.ConnectionPoolConfiguration;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.r2dbc.ConnectionFactoryOptionsBuilderCustomizer;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcConnectionDetails;
import org.springframework.boot.autoconfigure.r2dbc.R2dbcProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.PropertyMapper;
import org.springframework.boot.r2dbc.ConnectionFactoryBuilder;
import org.springframework.boot.r2dbc.ConnectionFactoryDecorator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Flux;

/** 响应式读平面的连接池和可选诊断装配。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
@EnableConfigurationProperties(R2dbcProperties.class)
class ReactiveReadDataConfig {

    /** 未启用诊断时，调用方复用关闭状态的发布者和计量器。 */
    @Bean
    ReactiveReadMetrics reactiveReadMetrics(MeterRegistry registry,
            @Value("${app.reactive.diagnostics.enabled:false}") boolean enabled) {
        return new ReactiveReadMetrics(enabled ? registry : null);
    }

    /** 保留 Boot 的连接选项和池配置，使用 Reactor Pool 的实际 pending 限制。 */
    @Bean(destroyMethod = "dispose")
    @ConditionalOnProperty(name = "spring.r2dbc.pool.enabled", havingValue = "true", matchIfMissing = true)
    ConnectionPool connectionFactory(R2dbcConnectionDetails details, R2dbcProperties properties,
            ObjectProvider<ConnectionFactoryOptionsBuilderCustomizer> customizers,
            ObjectProvider<ConnectionFactoryDecorator> decorators, ReactiveReadMetrics metrics,
            @Value("${app.reactive.r2dbc.max-pending-acquire:}") Integer configuredPending) {
        ConnectionFactoryOptions options = details.getConnectionFactoryOptions();
        if ("pool".equals(options.getValue(ConnectionFactoryOptions.DRIVER))) {
            throw new IllegalArgumentException("Use a driver R2DBC URL with spring.r2dbc.pool.enabled=true");
        }
        ConnectionFactory driver = ConnectionFactoryBuilder.withOptions(options.mutate())
                .configure(builder -> customizers.orderedStream().forEach(customizer -> customizer.customize(builder)))
                .decorators(decorators.orderedStream().toList())
                .build();
        return createPool(driver, properties.getPool(), configuredPending, metrics);
    }

    /** 构造同一生产池供 H2 验证耗尽、超时和取消回收。 */
    static ConnectionPool createPool(ConnectionFactory driver, R2dbcProperties.Pool pool,
            Integer configuredPending, ReactiveReadMetrics metrics) {
        int pending = configuredPending == null ? pool.getMaxSize() : configuredPending;
        Duration acquireTimeout = pool.getMaxAcquireTime() == null ? Duration.ofSeconds(5) : pool.getMaxAcquireTime();
        if (pool.getMaxSize() < 1 || pending < 0 || acquireTimeout.isNegative() || acquireTimeout.isZero()) {
            throw new IllegalArgumentException("Reactive pool requires positive size and acquire timeout and non-negative pending");
        }
        ConnectionFactory allocator = metrics.enabled() ? new ObservedConnectionFactory(driver, metrics) : driver;
        var builder = ConnectionPoolConfiguration.builder(allocator)
                .acquireRetry(0)
                .maxAcquireTime(acquireTimeout)
                .initialSize(pool.getInitialSize())
                .maxSize(pool.getMaxSize())
                .minIdle(pool.getMinIdle());
        PropertyMapper map = PropertyMapper.get().alwaysApplyingWhenNonNull();
        map.from(pool.getMaxIdleTime()).to(builder::maxIdleTime);
        map.from(pool.getMaxLifeTime()).to(builder::maxLifeTime);
        map.from(pool.getMaxCreateConnectionTime()).to(builder::maxCreateConnectionTime);
        map.from(pool.getValidationQuery()).whenHasText().to(builder::validationQuery);
        map.from(pool.getValidationDepth()).to(builder::validationDepth);
        map.from(pool.getMaxValidationTime()).to(builder::maxValidationTime);
        builder.customizer(reactorPool -> reactorPool.maxPendingAcquire(pending));
        if (metrics.enabled()) {
            ObservedConnectionFactory.observePool(builder, metrics);
        }
        return new ConnectionPool(builder.build());
    }

    /** 计数真实语句执行并计量驱动结果发布阶段，完整消费时间另由连接租约覆盖。 */
    @Bean
    @ConditionalOnProperty(name = "app.reactive.diagnostics.enabled", havingValue = "true")
    DatabaseClient databaseClient(ConnectionFactory connectionFactory, ReactiveReadMetrics metrics) {
        return DatabaseClient.builder().connectionFactory(connectionFactory)
                .executeFunction(statement -> metrics.observe(Stage.SQL, Flux.defer(() -> {
                    metrics.sqlExecution();
                    return Flux.from(statement.execute());
                })))
                .build();
    }
}
