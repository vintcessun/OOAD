package com.xmu.rbac3.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;

/** Servlet 同步 Redis 会话缓存降级与目录 record 序列化回归测试。 */
class ServletSnapshotCacheTest {
    /** 同步会话缓存使用真实 JSON 往返，验证 Redis 命中与响应式端采用同一快照契约。 */
    @Test
    @SuppressWarnings("unchecked")
    void synchronousSnapshotUsesRedisAndRecoversFromInvalidValues() throws Exception {
        var redis = mock(StringRedisTemplate.class);
        var values = (ValueOperations<String, String>) mock(ValueOperations.class);
        var mapper = new ObjectMapper();
        var snapshot = new CachedSessionAuthzSnapshot(1L, "subject", "user", "姓名", 10L, "rbac-center", 1L,
                false, List.of(), List.of(1L), List.of(1L), List.of(1L), List.of("role"), List.of("LOGIN"), List.of("UL"));
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("hit")).thenReturn(mapper.writeValueAsString(snapshot));
        when(values.get("invalid")).thenReturn("invalid-json");
        when(values.get("down")).thenThrow(new IllegalStateException("test Redis failure"));
        var beans = new StaticListableBeanFactory(Map.of("redis", redis));
        var adapter = new ScopedAuthzSnapshotCacheAdapter(beans.getBeanProvider(StringRedisTemplate.class),
                beans.getBeanProvider(ReactiveStringRedisTemplate.class), mapper, beans.getBeanProvider(ReactiveReadMetrics.class));
        assertThat(adapter.getSync("hit")).contains(snapshot);
        assertThat(adapter.getSync("miss")).isEmpty();
        assertThat(adapter.getSync("invalid")).isEmpty();
        assertThat(adapter.getSync("down")).isEmpty();
        adapter.putSync("saved", snapshot);
        org.mockito.Mockito.verify(values).set("saved", mapper.writeValueAsString(snapshot), java.time.Duration.ofMinutes(15));
    }

    /** 目录缓存显式指定最终 record 类型，真实序列化往返后恢复嵌套不可变列表。 */
    @Test
    void directoryRecordSerializationRoundTrips() {
        var mapper = new ObjectMapper();
        var page = new ExternalDirectoryUseCase.DepartmentPageResult(1, 20, 1,
                List.of(new ExternalDirectoryUseCase.DepartmentItemResult(1L, "ROOT", "根部门", null, true)));
        var serializer = new Jackson2JsonRedisSerializer<>(mapper, ExternalDirectoryUseCase.DepartmentPageResult.class);
        assertThat(serializer.deserialize(serializer.serialize(page))).isEqualTo(page);
        var users = new ExternalDirectoryUseCase.DepartmentUserPageResult(1, 20, 1,
                List.of(new ExternalDirectoryUseCase.DepartmentUserItemResult("subject", "1001", "姓名", 1L, "根部门")));
        var usersSerializer = new Jackson2JsonRedisSerializer<>(mapper, ExternalDirectoryUseCase.DepartmentUserPageResult.class);
        assertThat(usersSerializer.deserialize(usersSerializer.serialize(users))).isEqualTo(users);
        var lookup = new ExternalDirectoryUseCase.LookupUserResult("subject", "1001", "姓名");
        var lookupSerializer = new Jackson2JsonRedisSerializer<>(mapper, ExternalDirectoryUseCase.LookupUserResult.class);
        assertThat(lookupSerializer.deserialize(lookupSerializer.serialize(lookup))).isEqualTo(lookup);
    }

}
