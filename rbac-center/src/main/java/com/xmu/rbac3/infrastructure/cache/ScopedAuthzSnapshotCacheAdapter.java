package com.xmu.rbac3.infrastructure.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * 作用域版本化会话鉴权快照 Redis 缓存适配器（消除单一全局 {@code grantVersion} 全库雪崩，落实 {@code NFR-03}）。
 *
 * <p>Key 结构：
 * {@code rbac:authz:v2:{systemCode}:{sessionId}:{tokenVersion}:{sessionVersion}:{systemGrantVersion}:{activeClosureDigest}}
 * <p>当管理员修改角色 {@code R1} 的权限或继承边时，仅递增 {@code R1} 及其启用祖先角色的 {@code closure_version}，
 * 未激活 {@code {R1} U Ancestors(R1)} 的会话（如仅激活 {@code R2} 的在线用户）{@code activeClosureDigest} 完全不变，缓存 100% 保持命中！
 */
@Component
public class ScopedAuthzSnapshotCacheAdapter {

    private static final Logger LOG = LoggerFactory.getLogger(ScopedAuthzSnapshotCacheAdapter.class);
    private static final Duration SNAPSHOT_TTL = Duration.ofMinutes(15);

    private final ObjectProvider<StringRedisTemplate> syncRedisProvider;
    private final ObjectProvider<ReactiveStringRedisTemplate> reactiveRedisProvider;
    private final ObjectMapper objectMapper;

    /** 可序列化进 Redis 的纯数据会话授权快照（不含任何 Spring Bean 引用）。 */
    public record CachedSessionAuthzSnapshot(
            long userId,
            String subject,
            String username,
            String decryptedName,
            long sessionId,
            String systemCode,
            long sessionVersion,
            boolean conflict,
            List<String> conflictReasons,
            List<Long> activatableDirectRoleIds,
            List<Long> activeDirectRoleIds,
            List<String> effectiveRoleCodes,
            List<String> effectiveUiCodes,
            List<String> effectiveApiOperationIds
    ) {
    }

    /**
     * 责任：注入同步与响应式 Redis 模板及 JSON 序列化器。
     *
     * <p>GRASP：保护变化（Protected Variations）。为 MVC（structured/ddd/fullpower）与 WebFlux（fullpower）共享同一套作用域缓存协议。
     */
    public ScopedAuthzSnapshotCacheAdapter(
            ObjectProvider<StringRedisTemplate> syncRedisProvider,
            ObjectProvider<ReactiveStringRedisTemplate> reactiveRedisProvider,
            ObjectMapper objectMapper) {
        this.syncRedisProvider = syncRedisProvider;
        this.reactiveRedisProvider = reactiveRedisProvider;
        this.objectMapper = objectMapper;
    }

    /**
     * 责任：根据当前会话激活直接角色的 {@code (roleId -> closureVersion)} 映射构造确定性作用域缓存键。
     *
     * <p>GRASP：信息专家（Information Expert）。将排序摘要拼入键中，使无关角色的 {@code closureVersion} 变化绝不影响本会话缓存键。
     */
    public static String buildScopedKey(
            String systemCode,
            long sessionId,
            long tokenVersion,
            long sessionVersion,
            long systemGrantVersion,
            Map<Long, Long> activeDirectRoleClosureVersions) {
        String digest;
        if (activeDirectRoleClosureVersions == null || activeDirectRoleClosureVersions.isEmpty()) {
            digest = "empty";
        } else {
            digest = new TreeMap<>(activeDirectRoleClosureVersions).entrySet().stream()
                    .map(e -> e.getKey() + "_" + e.getValue())
                    .collect(Collectors.joining("-"));
        }
        return "rbac:authz:v2:" + systemCode
                + ":" + sessionId
                + ":" + tokenVersion
                + ":" + sessionVersion
                + ":" + systemGrantVersion
                + ":" + digest;
    }

    /**
     * 责任：在 Servlet 链路中读取指定作用域版本的权限快照；Redis 故障时安全返回 {@link Optional#empty()} 触发回源。
     */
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
     * 责任：在 Servlet 链路中写入作用域版本权限快照；Redis 故障时仅记告警不影响主请求返回。
     */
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
     * 责任：在 FullPower WebFlux 响应式链路中非阻塞读取作用域权限快照，错误时降级为 {@link Mono#empty()}。
     */
    public Mono<CachedSessionAuthzSnapshot> getReactive(String scopedKey) {
        ReactiveStringRedisTemplate redis = reactiveRedisProvider.getIfAvailable();
        if (redis == null) {
            return Mono.empty();
        }
        return redis.opsForValue().get(scopedKey)
                .flatMap(raw -> {
                    try {
                        return Mono.just(objectMapper.readValue(raw, CachedSessionAuthzSnapshot.class));
                    } catch (JsonProcessingException ex) {
                        return Mono.empty();
                    }
                })
                .onErrorResume(ex -> {
                    LOG.warn("Reactive Redis GET degraded key={}: {}", scopedKey, ex.getMessage());
                    return Mono.empty();
                });
    }

    /**
     * 责任：在 FullPower WebFlux 响应式链路中非阻塞写入作用域权限快照。
     */
    public Mono<Void> putReactive(String scopedKey, CachedSessionAuthzSnapshot snapshot) {
        ReactiveStringRedisTemplate redis = reactiveRedisProvider.getIfAvailable();
        if (redis == null) {
            return Mono.empty();
        }
        try {
            String json = objectMapper.writeValueAsString(snapshot);
            return redis.opsForValue().set(scopedKey, json, SNAPSHOT_TTL)
                    .onErrorResume(ex -> {
                        LOG.warn("Reactive Redis PUT degraded key={}: {}", scopedKey, ex.getMessage());
                        return Mono.just(false);
                    })
                    .then();
        } catch (JsonProcessingException ex) {
            return Mono.empty();
        }
    }
}
