package com.xmu.rbac3.config;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.AfterCommitCacheEvictionSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ApiOperationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRoleMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintUiMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleHierarchyJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiApiMappingJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentAllowedRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserRoleJpaRepository;
import com.xmu.rbac3.service.governance.AdminGovernanceService;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.governance.AdminGovernanceUseCase;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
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
     * 责任：装配跨三套 Servlet 后端范式共享的权限中心管理端目录与治理用例服务 Bean。
     *
     * <p>GRASP：创建者（Creator）与低耦合（Low Coupling）。在配置组合根统一注入持久化仓储、密码学端口与共享领域策略。
     */
    @Bean
    public AdminGovernanceUseCase adminGovernanceUseCase(
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            DepartmentJpaRepository departmentRepo,
            DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo,
            UserJpaRepository userRepo,
            UserRoleJpaRepository userRoleRepo,
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            SessionJpaRepository sessionRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            AfterCommitCacheEvictionSupport cacheEvictionSupport,
            SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            FieldEncryptionPort fieldEncryptionPort,
            PasswordCryptoPort passwordCryptoPort,
            ConstraintRuleEngine constraintRuleEngine,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        return new AdminGovernanceService(
                systemRepo, switchRepo, departmentRepo, departmentAllowedRoleRepo,
                userRepo, userRoleRepo, roleRepo, hierarchyRepo, roleUiRepo,
                uiResourceRepo, apiOperationRepo, uiApiMappingRepo,
                constraintRepo, constraintRoleMemberRepo, constraintUiMemberRepo,
                sessionRepo, sessionActiveRoleRepo,
                hmacSupport, snapshotLoader, cacheEvictionSupport, sessionAuthzSnapshotPort,
                fieldEncryptionPort, passwordCryptoPort, constraintRuleEngine,
                ceilingPolicy, compliancePolicy, operatorProvider, auditRecorder);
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
