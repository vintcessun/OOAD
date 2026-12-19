package com.xmu.rbac3.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.adapter.governance.JpaDepartmentUserGovernanceAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.governance.JpaRoleConstraintGovernanceAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.governance.JpaSessionProfileGovernanceAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.governance.JpaSystemResourceGovernanceAdapter;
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
import com.xmu.rbac3.service.governance.DepartmentUserGovernanceService;
import com.xmu.rbac3.service.governance.RoleConstraintGovernanceService;
import com.xmu.rbac3.service.governance.SessionProfileService;
import com.xmu.rbac3.service.governance.SystemResourceGovernanceService;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort;
import com.xmu.rbac3.service.governance.port.RoleConstraintGovernancePersistencePort;
import com.xmu.rbac3.service.governance.port.SessionProfilePersistencePort;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.RoleConstraintGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.SessionProfileUseCase;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.cache.RbacCacheNames;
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
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Servlet MVC 平面专属的 Spring Data JPA、显式事务拦截器顺序（{@code order = 10}）、Spring Cache（Redis）
 * 与跨范式共享四组高内聚管理端治理模块组合根配置。
 *
 * <p>严格遵循审查红线 3、8 与 OOAD 成绩计算办法 V7：
 * <ul>
 *   <li>{@code MongoLayerLoggingAspect(@Order(1))} -> {@code TransactionInterceptor(order = 10)} ->
 *       {@code GrantMutationAspect(@Order(20))} -> {@code OperableSuperAdminAspect(@Order(25))}；</li>
 *   <li>使用 {@code Spring Cache} {@link RedisCacheManager} 配置 4 大高频读缓存区，且配置安全降级处理器使 Redis 停机时平稳回源关系库；</li>
 *   <li>将管理端目录与基础治理平面按高内聚拆分为会话档案、系统资源、组织用户与角色约束四对「窄持久化适配器 + 纯服务用例」在组合根集中装配。</li>
 * </ul>
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EntityScan(basePackages = "com.xmu.rbac3.infrastructure.persistence.entity")
@EnableJpaRepositories(
        basePackages = "com.xmu.rbac3.infrastructure.persistence.repository",
        considerNestedRepositories = true)
@EnableTransactionManagement(order = 10)
@EnableCaching(order = 5)
public class ServletJpaAndSpringCacheConfig implements CachingConfigurer {

    private static final Logger LOG = LoggerFactory.getLogger(ServletJpaAndSpringCacheConfig.class);

    /**
     * 构造 Servlet 平面 JPA、Redis 缓存与共享治理模块配置组件。
     *
     * <p>职责：初始化配置组合根实例。
     * <p>GRASP：创建者（Creator）。集中承接基础设施组件与高内聚治理用例的装配职责。
     */
    public ServletJpaAndSpringCacheConfig() {
    }

    /**
     * 责任：构建按缓存区独立 TTL 与 JSON 序列化的 {@link RedisCacheManager}。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。统一收拢 Spring Cache 基础设施策略，复用 {@link RbacCacheNames} 消除重复字符串常量。
     */
    @Bean
    public RedisCacheManager redisCacheManager(RedisConnectionFactory connectionFactory, ObjectMapper objectMapper) {
        RedisCacheConfiguration defaults = RedisCacheConfiguration.defaultCacheConfig()
                .disableCachingNullValues()
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(
                        new GenericJackson2JsonRedisSerializer()))
                .entryTtl(Duration.ofMinutes(10));

        Map<String, RedisCacheConfiguration> perCache = Map.of(
                RbacCacheNames.USER_LOOKUP, directoryCacheConfiguration(defaults, objectMapper, LookupUserResult.class),
                RbacCacheNames.DEPT_PAGE, directoryCacheConfiguration(defaults, objectMapper, DepartmentPageResult.class),
                RbacCacheNames.DEPT_USERS, directoryCacheConfiguration(defaults, objectMapper, DepartmentUserPageResult.class),
                RbacCacheNames.SYSTEM_META, defaults.entryTtl(Duration.ofMinutes(30)));

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaults)
                .withInitialCacheConfigurations(perCache)
                .transactionAware()
                .build();
    }

    /** GRASP 保护变化：目录缓存以明确结果类型还原不可变 record，TTL 与响应式目录统一为十分钟。 */
    private static <T> RedisCacheConfiguration directoryCacheConfiguration(
            RedisCacheConfiguration defaults, ObjectMapper mapper, Class<T> resultType) {
        return defaults.entryTtl(Duration.ofMinutes(10)).serializeValuesWith(
                RedisSerializationContext.SerializationPair.fromSerializer(new Jackson2JsonRedisSerializer<>(mapper, resultType)));
    }

    /**
     * 责任：装配当前登录会话个人档案只读持久化适配器。
     *
     * <p>GRASP：保护变化（Protected Variations）与低耦合（Low Coupling）。只注入会话档案读取所需的窄仓储集合。
     */
    @Bean
    public SessionProfilePersistencePort sessionProfilePersistencePort(
            UserJpaRepository userRepo,
            DepartmentJpaRepository departmentRepo,
            SessionJpaRepository sessionRepo,
            RoleJpaRepository roleRepo,
            SystemJpaRepository systemRepo,
            UiResourceJpaRepository uiResourceRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader) {
        return new JpaSessionProfileGovernanceAdapter(
                userRepo, departmentRepo, sessionRepo, roleRepo, systemRepo, uiResourceRepo, hmacSupport, snapshotLoader);
    }

    /**
     * 责任：装配当前管理端登录会话个人档案与导航树组装用例服务。
     *
     * <p>GRASP：高内聚（High Cohesion）与创建者（Creator）。仅面向窄持久化端口与会话快照契约编程。
     */
    @Bean
    public SessionProfileUseCase sessionProfileUseCase(
            SessionProfilePersistencePort persistencePort,
            SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            CurrentOperatorProvider operatorProvider) {
        return new SessionProfileService(persistencePort, sessionAuthzSnapshotPort, operatorProvider);
    }

    /**
     * 责任：装配业务系统、UI 资源树、受控 API 与资源清单同步持久化适配器。
     *
     * <p>GRASP：保护变化（Protected Variations）。向治理服务隐藏系统资源与清单表的 JPA 实体细节。
     */
    @Bean
    public SystemResourcePersistencePort systemResourcePersistencePort(
            SystemJpaRepository systemRepo,
            SystemConstraintSwitchJpaRepository switchRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            RbacSnapshotPersistenceLoader snapshotLoader,
            AfterCommitCacheEvictionSupport cacheEvictionSupport) {
        return new JpaSystemResourceGovernanceAdapter(
                systemRepo, switchRepo, uiResourceRepo, apiOperationRepo, uiApiMappingRepo,
                roleUiRepo, constraintRepo, constraintUiMemberRepo, snapshotLoader, cacheEvictionSupport);
    }

    /**
     * 责任：装配业务系统登记、单根 UI 权限树、受控 API 映射与资源清单原子同步用例服务。
     *
     * <p>GRASP：高内聚（High Cohesion）与低耦合（Low Coupling）。不依赖组织部门或用户密码学组件。
     */
    @Bean
    public SystemResourceGovernanceUseCase systemResourceGovernanceUseCase(
            SystemResourcePersistencePort persistencePort,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        return new SystemResourceGovernanceService(
                persistencePort, ceilingPolicy, compliancePolicy, operatorProvider, auditRecorder);
    }

    /**
     * 责任：装配组织部门树、数据库下推用户分页检索与细粒度 L2/L3 锁用户角色指派持久化适配器。
     *
     * <p>GRASP：保护变化（Protected Variations）与信息专家（Information Expert）。收拢 SQL 下推查询、盲索引加密与三表 HMAC 重签。
     */
    @Bean
    public DepartmentUserPersistencePort departmentUserPersistencePort(
            DepartmentJpaRepository departmentRepo,
            DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo,
            UserJpaRepository userRepo,
            UserRoleJpaRepository userRoleRepo,
            RoleJpaRepository roleRepo,
            SessionJpaRepository sessionRepo,
            SystemJpaRepository systemRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            FieldEncryptionPort fieldEncryptionPort,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader,
            AfterCommitCacheEvictionSupport cacheEvictionSupport) {
        return new JpaDepartmentUserGovernanceAdapter(
                departmentRepo, departmentAllowedRoleRepo, userRepo, userRoleRepo, roleRepo, sessionRepo,
                systemRepo, uiResourceRepo, apiOperationRepo, uiApiMappingRepo,
                fieldEncryptionPort, hmacSupport, snapshotLoader, cacheEvictionSupport);
    }

    /**
     * 责任：装配组织部门树、角色准入白名单、加密用户档案与细粒度锁用户角色指派用例服务。
     *
     * <p>GRASP：高内聚（High Cohesion）与低耦合（Low Coupling）。实现 {@code L3 -> L2(user) -> L2(role asc)} 死锁免疫细粒度并发控制。
     */
    @Bean
    public DepartmentUserGovernanceUseCase departmentUserGovernanceUseCase(
            DepartmentUserPersistencePort persistencePort,
            PasswordCryptoPort passwordCryptoPort,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        return new DepartmentUserGovernanceService(
                persistencePort, passwordCryptoPort, ceilingPolicy, compliancePolicy, operatorProvider, auditRecorder);
    }

    /**
     * 责任：装配全局角色生命周期、多路径溯源与 RBAC2 约束规则编辑持久化适配器。
     *
     * <p>GRASP：保护变化（Protected Variations）。收拢全局角色六表零引用检查与约束成员关联落库细节。
     */
    @Bean
    public RoleConstraintGovernancePersistencePort roleConstraintGovernancePersistencePort(
            RoleJpaRepository roleRepo,
            RoleHierarchyJpaRepository hierarchyRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            UserRoleJpaRepository userRoleRepo,
            DepartmentAllowedRoleJpaRepository departmentAllowedRoleRepo,
            SessionActiveRoleJpaRepository sessionActiveRoleRepo,
            SystemJpaRepository systemRepo,
            UiResourceJpaRepository uiResourceRepo,
            ApiOperationJpaRepository apiOperationRepo,
            UiApiMappingJpaRepository uiApiMappingRepo,
            ConstraintRuleJpaRepository constraintRepo,
            ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
            ConstraintUiMemberJpaRepository constraintUiMemberRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader) {
        return new JpaRoleConstraintGovernanceAdapter(
                roleRepo, hierarchyRepo, roleUiRepo, userRoleRepo, departmentAllowedRoleRepo, sessionActiveRoleRepo,
                systemRepo, uiResourceRepo, apiOperationRepo, uiApiMappingRepo,
                constraintRepo, constraintRoleMemberRepo, constraintUiMemberRepo, hmacSupport, snapshotLoader);
    }

    /**
     * 责任：装配全局跨系统角色生命周期、断路路径溯源与 RBAC2 约束定义在线编辑用例服务。
     *
     * <p>GRASP：高内聚（High Cohesion）与多态（Polymorphism）。复用多态约束评估引擎与静态合规策略，零基础设施耦合。
     */
    @Bean
    public RoleConstraintGovernanceUseCase roleConstraintGovernanceUseCase(
            RoleConstraintGovernancePersistencePort persistencePort,
            ConstraintRuleEngine constraintRuleEngine,
            OperatorPrivilegeCeilingPolicy ceilingPolicy,
            StaticConstraintCompliancePolicy compliancePolicy,
            CurrentOperatorProvider operatorProvider,
            MutationAuditRecorder auditRecorder) {
        return new RoleConstraintGovernanceService(
                persistencePort, constraintRuleEngine, ceilingPolicy, compliancePolicy, operatorProvider, auditRecorder);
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
