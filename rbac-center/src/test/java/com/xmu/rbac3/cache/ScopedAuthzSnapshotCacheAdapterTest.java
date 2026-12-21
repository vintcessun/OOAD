package com.xmu.rbac3.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class ScopedAuthzSnapshotCacheAdapterTest {

    /** Redis 空、解析失败和连接失败均返回空以触发权威回源，并保留不同指标。 */
    @Test
    @SuppressWarnings("unchecked")
    void cacheReadSeparatesHitMissInvalidAndUnavailable() throws Exception {
        var meters = new SimpleMeterRegistry();
        try {
            var redis = mock(ReactiveStringRedisTemplate.class);
            var values = (ReactiveValueOperations<String, String>) mock(ReactiveValueOperations.class);
            var mapper = mock(ObjectMapper.class);
            var snapshot = mock(CachedSessionAuthzSnapshot.class);
            when(redis.opsForValue()).thenReturn(values);
            when(values.get("hit")).thenReturn(Mono.just("valid"));
            when(values.get("miss")).thenReturn(Mono.empty());
            when(values.get("invalid")).thenReturn(Mono.just("bad"));
            when(values.get("down")).thenReturn(Mono.error(new IllegalStateException("test Redis failure")));
            when(mapper.readValue("valid", CachedSessionAuthzSnapshot.class)).thenReturn(snapshot);
            when(mapper.readValue("bad", CachedSessionAuthzSnapshot.class)).thenThrow(new JsonProcessingException("bad JSON") { });
            var beans = new StaticListableBeanFactory(Map.of("reactiveRedis", redis, "metrics", new ReactiveReadMetrics(meters)));
            var adapter = new ScopedAuthzSnapshotCacheAdapter(beans.getBeanProvider(StringRedisTemplate.class),
                    beans.getBeanProvider(ReactiveStringRedisTemplate.class), mapper, beans.getBeanProvider(ReactiveReadMetrics.class));
            StepVerifier.create(adapter.getReactive("hit")).expectNext(snapshot).verifyComplete();
            StepVerifier.create(adapter.getReactive("miss")).verifyComplete();
            StepVerifier.create(adapter.getReactive("invalid")).verifyComplete();
            StepVerifier.create(adapter.getReactive("down")).verifyComplete();
            for (String result : new String[]{"hit", "miss", "invalid", "unavailable"}) {
                assertThat(meters.get("rbac.reactive.cache").tags("cache", "session_snapshot", "result", result)
                        .counter().count()).isEqualTo(1);
            }
        } finally {
            meters.close();
        }
    }
}
