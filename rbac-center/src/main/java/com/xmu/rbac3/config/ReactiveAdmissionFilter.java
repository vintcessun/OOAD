package com.xmu.rbac3.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/** 在认证和运行日志外层限制 WebFlux 在途请求，准入自身不排队。 */
final class ReactiveAdmissionFilter implements WebFilter {

    private final Semaphore permits;
    private final Counter accepted;
    private final Counter rejected;
    private final Function<ServerWebExchange, Mono<Void>> reject;

    /** 装配固定数量的名额和不带身份标签的聚合指标。 */
    ReactiveAdmissionFilter(int limit, MeterRegistry meters, Function<ServerWebExchange, Mono<Void>> reject) {
        if (limit < 1) {
            throw new IllegalArgumentException("app.reactive.admission.max-inflight must be positive");
        }
        this.permits = new Semaphore(limit);
        this.accepted = meters.counter("rbac.reactive.admission.accepted");
        this.rejected = meters.counter("rbac.reactive.admission.rejected");
        this.reject = reject;
        Gauge.builder("rbac.reactive.admission.inflight", permits, p -> limit - p.availablePermits()).register(meters);
        Gauge.builder("rbac.reactive.admission.limit", permits, p -> limit).register(meters);
    }

    /** 订阅时申请名额，并用内层 defer 将同步异常纳入同一归还路径。 */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return Mono.defer(() -> {
            if (exchange.getRequest().getPath().pathWithinApplication().value().startsWith("/actuator/")) {
                return chain.filter(exchange);
            }
            if (!permits.tryAcquire()) {
                rejected.increment();
                return reject.apply(exchange);
            }
            accepted.increment();
            return Mono.defer(() -> chain.filter(exchange)).doFinally(signal -> permits.release());
        });
    }
}
