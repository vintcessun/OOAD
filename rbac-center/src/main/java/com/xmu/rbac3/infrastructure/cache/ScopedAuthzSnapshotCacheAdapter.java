package com.xmu.rbac3.infrastructure.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.Cache;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.CacheResult;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.Stage;
import com.xmu.rbac3.service.port.security.AuthzSnapshotCachePort;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * 作用域版本化会话鉴权快照 Redis 缓存适配器（实现 {@link AuthzSnapshotCachePort}，消除单一全局 {@code grantVersion} 全库雪崩，落实 {@code NFR-03}）。
 *
 * <p>Key 结构由 {@link AuthzSnapshotCachePort#buildScopedKey} 统一生成：
 * {@code rbac:authz:v2:{systemCode}:{sessionId}:{tokenVersion}:{sessionVersion}:{systemGrantVersion}:{activeClosureDigest}}
 */
@Component
public class ScopedAuthzSnapshotCacheAdapter implements AuthzSnapshotCachePort {

    private static final Logger LOG = LoggerFactory.getLogger(ScopedAuthzSnapshotCacheAdapter.class);
    private static final Duration SNAPSHOT_TTL = Duration.ofMinutes(15);

    private final ObjectProvider<StringRedisTemplate> syncRedisProvider;
    private final ObjectProvider<ReactiveStringRedisTemplate> reactiveRedisProvider;
    private final ObjectMapper objectMapper;
    private final ReactiveReadMetrics reactiveMetrics;

    /**
     * 注入同步与响应式 Redis 模板及 JSON 序列化器。
     *
     * <p>职责：为 MVC（structured/ddd/fullpower）与 WebFlux（fullpower）共享同一套作用域缓存读写与故障降级协议。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param syncRedisProvider     同步 Redis 模板提供方
     * @param reactiveRedisProvider 响应式 Redis 模板提供方
     * @param objectMapper          JSON 序列化器
     */
    public ScopedAuthzSnapshotCacheAdapter(
            ObjectProvider<StringRedisTemplate> syncRedisProvider,
            ObjectProvider<ReactiveStringRedisTemplate> reactiveRedisProvider,
            ObjectMapper objectMapper,
            ObjectProvider<ReactiveReadMetrics> reactiveMetrics) {
        this.syncRedisProvider = syncRedisProvider;
        this.reactiveRedisProvider = reactiveRedisProvider;
        this.objectMapper = objectMapper;
        this.reactiveMetrics = reactiveMetrics.getIfAvailable(() -> new ReactiveReadMetrics(null));
    }

    /**
     * 在 Servlet 链路中读取指定作用域版本的权限快照；Redis 故障时安全返回 {@link Optional#empty()} 触发权威回源。
     *
     * @param scopedKey 作用域缓存键
     * @return 命中的会话授权快照
     */
    @Override
    public Optional<CachedSessionAuthzSnapshot> getSync(String scopedKey) {
        StringRedisTemplate redis = syncRedisProvider.getIfAvailable();
        if (redis == null) {
            return Optional.empty();
        }
        try {
            String raw = redis.opsForValue().get(scopedKey);
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(raw, CachedSessionAuthzSnapshot.class));
        } catch (Exception ex) {
            LOG.warn("Scoped Redis GET degraded to DB fallback key={}: {}", scopedKey, ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 在 Servlet 链路中写入作用域版本权限快照；Redis 故障时仅记告警不影响主请求返回。
     *
     * @param scopedKey 作用域缓存键
     * @param snapshot  不可变会话授权快照
     */
    @Override
    public void putSync(String scopedKey, CachedSessionAuthzSnapshot snapshot) {
        StringRedisTemplate redis = syncRedisProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(snapshot);
            redis.opsForValue().set(scopedKey, json, SNAPSHOT_TTL);
        } catch (Exception ex) {
            LOG.warn("Scoped Redis PUT degraded key={}: {}", scopedKey, ex.getMessage());
        }
    }

    /**
     * 在 FullPower WebFlux 响应式链路中非阻塞读取作用域权限快照，错误时降级为 {@link Mono#empty()}。
     *
     * @param scopedKey 作用域缓存键
     * @return 单元素会话授权快照流
     */
    @Override
    public Mono<CachedSessionAuthzSnapshot> getReactive(String scopedKey) {
        ReactiveStringRedisTemplate redis = reactiveRedisProvider.getIfAvailable();
        if (redis == null) {
            reactiveMetrics.cache(Cache.SESSION_SNAPSHOT, CacheResult.UNAVAILABLE);
            return Mono.empty();
        }
        return reactiveMetrics.observe(Stage.REDIS_READ, redis.opsForValue().get(scopedKey))
                .switchIfEmpty(Mono.fromRunnable(() -> reactiveMetrics.cache(Cache.SESSION_SNAPSHOT, CacheResult.MISS)))
                .flatMap(raw -> {
                    try {
                        var snapshot = objectMapper.readValue(raw, CachedSessionAuthzSnapshot.class);
                        reactiveMetrics.cache(Cache.SESSION_SNAPSHOT, snapshot == null ? CacheResult.INVALID : CacheResult.HIT);
                        return Mono.justOrEmpty(snapshot);
                    } catch (JsonProcessingException ex) {
                        reactiveMetrics.cache(Cache.SESSION_SNAPSHOT, CacheResult.INVALID);
                        return Mono.empty();
                    }
                })
                .onErrorResume(ex -> {
                    reactiveMetrics.cache(Cache.SESSION_SNAPSHOT, CacheResult.UNAVAILABLE);
                    LOG.warn("Reactive Redis GET degraded: {}", ex.getClass().getSimpleName());
                    return Mono.empty();
                });
    }

    /**
     * 在 FullPower WebFlux 响应式链路中非阻塞写入作用域权限快照。
     *
     * @param scopedKey 作用域缓存键
     * @param snapshot  不可变会话授权快照
     * @return 写入完成信号
     */
    @Override
    public Mono<Void> putReactive(String scopedKey, CachedSessionAuthzSnapshot snapshot) {
        ReactiveStringRedisTemplate redis = reactiveRedisProvider.getIfAvailable();
        if (redis == null) {
            return Mono.empty();
        }
        try {
            String json = objectMapper.writeValueAsString(snapshot);
            return redis.opsForValue().set(scopedKey, json, SNAPSHOT_TTL)
                    .onErrorResume(ex -> {
                        LOG.warn("Reactive Redis PUT degraded: {}", ex.getClass().getSimpleName());
                        return Mono.just(false);
                    })
                    .doOnNext(saved -> {
                        if (!saved) {
                            reactiveMetrics.cache(Cache.SESSION_SNAPSHOT, CacheResult.WRITE_FAILED);
                        }
                    })
                    .then();
        } catch (JsonProcessingException ex) {
            reactiveMetrics.cache(Cache.SESSION_SNAPSHOT, CacheResult.WRITE_FAILED);
            return Mono.empty();
        }
    }
}
