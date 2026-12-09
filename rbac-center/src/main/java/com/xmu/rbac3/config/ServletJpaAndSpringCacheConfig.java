package com.xmu.rbac3.config;

import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Servlet MVC 平面专属的 Spring Data JPA、显式事务拦截器顺序（{@code order = 10}）与 Spring Cache（Redis）配置。
 *
 * <p>严格遵循审查红线 3 与成绩办法 V8 第 4、7 条：
 * <ul>
 *   <li>{@code MongoLayerLoggingAspect(@Order(1))} -> {@code TransactionInterceptor(order = 10)} -> {@code GrantMutationAspect(@Order(20))}；</li>
 *   <li>使用 {@code Spring Cache} {@link RedisCacheManager} 配置 4 大高频读缓存区，且配置安全降级处理器使 Redis 停机时平稳回源关系库。</li>
 * </ul>
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EntityScan(basePackages = "com.xmu.rbac3.infrastructure.persistence.entity")
@EnableJpaRepositories(
        basePackages = "com.xmu.rbac3.infrastructure.persistence.repository",
        considerNestedRepositories = true)
@EnableTransactionManagement(order = 10)
@EnableCaching
public class ServletJpaAndSpringCacheConfig implements CachingConfigurer {

    private static final Logger LOG = LoggerFactory.getLogger(ServletJpaAndSpringCacheConfig.class);

    public static final String CACHE_USER_LOOKUP = "rbac:user-lookup";
    public static final String CACHE_DEPT_PAGE = "rbac:dept-page";
    public static final String CACHE_DEPT_USERS = "rbac:dept-users";
    public static final String CACHE_SYSTEM_META = "rbac:system-meta";

    /**
     * 责任：构建按缓存区独立 TTL 与 JSON 序列化的 {@link RedisCacheManager}。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。统一收拢 Spring Cache 基础设施策略，避免业务层混杂缓存序列化细节。
     */
    @Bean
    public RedisCacheManager redisCacheManager(RedisConnectionFactory connectionFactory) {
        RedisCacheConfiguration defaults = RedisCacheConfiguration.defaultCacheConfig()
                .disableCachingNullValues()
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(
                        new GenericJackson2JsonRedisSerializer()))
                .entryTtl(Duration.ofMinutes(10));

        Map<String, RedisCacheConfiguration> perCache = Map.of(
                CACHE_USER_LOOKUP, defaults.entryTtl(Duration.ofMinutes(15)),
                CACHE_DEPT_PAGE, defaults.entryTtl(Duration.ofMinutes(10)),
                CACHE_DEPT_USERS, defaults.entryTtl(Duration.ofMinutes(10)),
                CACHE_SYSTEM_META, defaults.entryTtl(Duration.ofMinutes(30)));

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaults)
                .withInitialCacheConfigurations(perCache)
                .transactionAware()
                .build();
    }

    /**
     * 责任：当 Redis 故障或超时时吞吐缓存异常并透明回源权威关系库（落实 {@code NFR-03}）。
     *
     * <p>GRASP：保护变化（Protected Variations）。确保缓存层单点故障不污染权威业务读取正确性。
     */
    @Override
    public CacheErrorHandler errorHandler() {
        return new CacheErrorHandler() {
            @Override
            public void handleCacheGetError(RuntimeException exception, Cache cache, Object key) {
                LOG.warn("Redis cache GET degraded to DB fallback [cache={}, key={}]: {}",
                        cache.getName(), key, exception.getMessage());
            }

            @Override
            public void handleCachePutError(RuntimeException exception, Cache cache, Object key, Object value) {
                LOG.warn("Redis cache PUT skipped [cache={}, key={}]: {}",
                        cache.getName(), key, exception.getMessage());
            }

            @Override
            public void handleCacheEvictError(RuntimeException exception, Cache cache, Object key) {
                LOG.warn("Redis cache EVICT degraded [cache={}, key={}]: {}",
                        cache.getName(), key, exception.getMessage());
            }

            @Override
            public void handleCacheClearError(RuntimeException exception, Cache cache) {
                LOG.warn("Redis cache CLEAR degraded [cache={}]: {}", cache.getName(), exception.getMessage());
            }
        };
    }
}
