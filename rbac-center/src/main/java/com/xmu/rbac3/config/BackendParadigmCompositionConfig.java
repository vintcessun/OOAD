package com.xmu.rbac3.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.adapter.ddd.JpaDddAccountAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.ddd.JpaDddAuthorizationSimulationAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.ddd.JpaDddDirectoryAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.ddd.JpaDddRoleConstraintAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.ddd.JpaDddSessionAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.fullpower.JpaFullPowerAccountAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.fullpower.JpaFullPowerAuthorizationSimulationAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.fullpower.JpaFullPowerDirectoryAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.fullpower.JpaFullPowerRoleConstraintAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.fullpower.JpaFullPowerSessionAdapter;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.LoginAttemptPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.Stage;
import com.xmu.rbac3.infrastructure.persistence.r2dbc.R2dbcFullPowerSnapshotAndDirectoryAdapter;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRoleMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintRuleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.ConstraintUiMemberJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleHierarchyJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionActiveRoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemConstraintSwitchJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.infrastructure.security.ReactiveSessionAuthzResolver;
import com.xmu.rbac3.service.ddd.application.DddAuthorizationSimulationService;
import com.xmu.rbac3.service.ddd.application.DddConstraintManagementService;
import com.xmu.rbac3.service.ddd.application.DddExternalDirectoryService;
import com.xmu.rbac3.service.ddd.application.DddIdentitySessionService;
import com.xmu.rbac3.service.ddd.application.DddRoleHierarchyService;
import com.xmu.rbac3.service.ddd.domain.DddAuthorizationSimulationRepository;
import com.xmu.rbac3.service.ddd.domain.DddConstraintRuleRepository;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository;
import com.xmu.rbac3.service.ddd.domain.DddRoleHierarchyRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserAccountRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository;
import com.xmu.rbac3.service.fullpower.application.FullPowerAuthorizationCatalogService;
import com.xmu.rbac3.service.fullpower.application.FullPowerAuthorizationSimulationService;
import com.xmu.rbac3.service.fullpower.application.FullPowerComplianceService;
import com.xmu.rbac3.service.fullpower.application.FullPowerConstraintManagementService;
import com.xmu.rbac3.service.fullpower.application.FullPowerExternalDirectoryService;
import com.xmu.rbac3.service.fullpower.application.FullPowerIdentityCatalogService;
import com.xmu.rbac3.service.fullpower.application.FullPowerIdentitySessionService;
import com.xmu.rbac3.service.fullpower.application.FullPowerRoleCatalogService;
import com.xmu.rbac3.service.fullpower.application.FullPowerRoleHierarchyService;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAuthorizationSimulationPort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerComplianceGateway;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveQueryService;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveReadPort;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveSessionPort;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.AuthzSnapshotCachePort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.RowIntegrityMacPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.SessionAuthorizationPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.structured.StructuredAuthorizationSimulationService;
import com.xmu.rbac3.service.structured.StructuredConstraintManagementService;
import com.xmu.rbac3.service.structured.StructuredExternalDirectoryService;
import com.xmu.rbac3.service.structured.StructuredIdentitySessionService;
import com.xmu.rbac3.service.structured.StructuredRoleHierarchyGrantService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.r2dbc.core.DatabaseClient;

/**
 * 三套后端设计范式（{@code structured} / {@code ddd} / {@code fullpower}）与双运行时平面（Servlet MVC / WebFlux Reactive）的集中组合根配置。
 *
 * <p>遵循 {@code shared-controller-backends/references/spring-wiring.md} 最佳实践：
 * 将 {@code @ConditionalOnProperty(name = "app.backend-strategy", ...)} 集中收敛在 4 个顶层配置切片上，
 * 使各范式的应用服务与专属适配器彻底摆脱散落的框架条件注解，并保持每一时刻每个入站 {@code UseCase} 接口仅有唯一激活 Bean。
 */
@Configuration
public class BackendParadigmCompositionConfig {

    /**
     * 构造集中范式组合根配置器。
     */
    public BackendParadigmCompositionConfig() {
    }

    /**
     * 切片 1：{@code structured}（结构化事务脚本，默认策略，Servlet MVC 平面）。
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured", matchIfMissing = true)
    public static class StructuredServletBackendConfig {

        /** 构造 Structured 范式装配切片。 */
        public StructuredServletBackendConfig() {
        }

        /** 装配结构化认证与会话用例服务。 */
        @Bean
        public StructuredIdentitySessionService structuredIdentitySessionService(
                SystemJpaRepository systemRepo,
                UserJpaRepository userRepo,
                SessionJpaRepository sessionRepo,
                SessionActiveRoleJpaRepository sessionActiveRoleRepo,
                TokenRevocationJpaRepository tokenRevocationRepo,
                HmacIntegrityPersistenceSupport hmacSupport,
                RbacSnapshotPersistenceLoader snapshotLoader,
                SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
                LoginAttemptPersistenceSupport loginAttemptSupport,
                ConstraintRuleEngine constraintRuleEngine,
                PasswordCryptoPort passwordCryptoPort,
                JwtTokenPort jwtTokenPort,
                CurrentOperatorProvider operatorProvider,
                MutationAuditRecorder auditRecorder) {
            return new StructuredIdentitySessionService(
                    systemRepo, userRepo, sessionRepo, sessionActiveRoleRepo, tokenRevocationRepo,
                    hmacSupport, snapshotLoader, sessionAuthzSnapshotPort, loginAttemptSupport,
                    constraintRuleEngine, passwordCryptoPort, jwtTokenPort, operatorProvider, auditRecorder);
        }

        /** 装配结构化全局角色继承与跨系统赋权用例服务。 */
        @Bean
        public StructuredRoleHierarchyGrantService structuredRoleHierarchyGrantService(
                RoleJpaRepository roleRepo,
                RoleHierarchyJpaRepository hierarchyRepo,
                RoleUiResourceJpaRepository roleUiRepo,
                SystemJpaRepository systemRepo,
                HmacIntegrityPersistenceSupport hmacSupport,
                RbacSnapshotPersistenceLoader snapshotLoader,
                OperatorPrivilegeCeilingPolicy ceilingPolicy,
                StaticConstraintCompliancePolicy compliancePolicy,
                CurrentOperatorProvider operatorProvider,
                MutationAuditRecorder auditRecorder) {
            return new StructuredRoleHierarchyGrantService(
                    roleRepo, hierarchyRepo, roleUiRepo, systemRepo, hmacSupport, snapshotLoader,
                    ceilingPolicy, compliancePolicy, operatorProvider, auditRecorder);
        }

        /** 装配结构化 RBAC2 约束规则与开关管理用例服务。 */
        @Bean
        public StructuredConstraintManagementService structuredConstraintManagementService(
                SystemJpaRepository systemRepo,
                SystemConstraintSwitchJpaRepository switchRepo,
                RoleJpaRepository roleRepo,
                ConstraintRuleJpaRepository constraintRepo,
                ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
                ConstraintUiMemberJpaRepository constraintUiMemberRepo,
                RbacSnapshotPersistenceLoader snapshotLoader,
                ConstraintRuleEngine ruleEngine,
                OperatorPrivilegeCeilingPolicy ceilingPolicy,
                StaticConstraintCompliancePolicy compliancePolicy,
                CurrentOperatorProvider operatorProvider,
                MutationAuditRecorder auditRecorder) {
            return new StructuredConstraintManagementService(
                    systemRepo, switchRepo, roleRepo, constraintRepo,
                    constraintRoleMemberRepo, constraintUiMemberRepo, snapshotLoader,
                    ruleEngine, ceilingPolicy, compliancePolicy, operatorProvider, auditRecorder);
        }

        /** 装配结构化外部组织部门目录与用户身份查询用例服务。 */
        @Bean
        public StructuredExternalDirectoryService structuredExternalDirectoryService(
                DepartmentJpaRepository departmentRepo,
                UserJpaRepository userRepo,
                HmacIntegrityPersistenceSupport hmacSupport) {
            return new StructuredExternalDirectoryService(departmentRepo, userRepo, hmacSupport);
        }

        /** 装配结构化鉴权模拟检查与五步决策路径解释用例服务。 */
        @Bean
        public StructuredAuthorizationSimulationService structuredAuthorizationSimulationService(
                RbacSnapshotPersistenceLoader snapshotLoader,
                AuthorizationSimulationPolicy simulationPolicy,
                CurrentOperatorProvider operatorProvider) {
            return new StructuredAuthorizationSimulationService(snapshotLoader, simulationPolicy, operatorProvider);
        }
    }

    /**
     * 切片 2：{@code ddd}（领域驱动设计，按聚合隔离单一端口适配器，Servlet MVC 平面）。
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
    public static class DddServletBackendConfig {

        /** 构造 DDD 范式装配切片。 */
        public DddServletBackendConfig() {
        }

        /** 装配 DDD 用户账号窄持久化适配器。 */
        @Bean
        public JpaDddAccountAdapter jpaDddAccountAdapter(
                SystemJpaRepository systemRepo,
                UserJpaRepository userRepo,
                SessionJpaRepository sessionRepo,
                SessionActiveRoleJpaRepository sessionActiveRoleRepo,
                HmacIntegrityPersistenceSupport hmacSupport,
                RbacSnapshotPersistenceLoader snapshotLoader,
                LoginAttemptPersistenceSupport loginAttemptSupport) {
            return new JpaDddAccountAdapter(
                    systemRepo, userRepo, sessionRepo, sessionActiveRoleRepo,
                    hmacSupport, snapshotLoader, loginAttemptSupport);
        }

        /** 装配 DDD 用户会话窄持久化适配器。 */
        @Bean
        public JpaDddSessionAdapter jpaDddSessionAdapter(
                SystemJpaRepository systemRepo,
                SessionJpaRepository sessionRepo,
                SessionActiveRoleJpaRepository sessionActiveRoleRepo,
                TokenRevocationJpaRepository tokenRevocationRepo,
                HmacIntegrityPersistenceSupport hmacSupport,
                RbacSnapshotPersistenceLoader snapshotLoader,
                SessionAuthzSnapshotPort sessionSnapshotPort,
                LoginAttemptPersistenceSupport loginAttemptSupport) {
            return new JpaDddSessionAdapter(
                    systemRepo, sessionRepo, sessionActiveRoleRepo, tokenRevocationRepo,
                    hmacSupport, snapshotLoader, sessionSnapshotPort, loginAttemptSupport);
        }

        /** 装配 DDD 外部组织目录窄只读适配器。 */
        @Bean
        public JpaDddDirectoryAdapter jpaDddDirectoryAdapter(
                DepartmentJpaRepository departmentRepo,
                UserJpaRepository userRepo,
                HmacIntegrityPersistenceSupport hmacSupport) {
            return new JpaDddDirectoryAdapter(departmentRepo, userRepo, hmacSupport);
        }

        /** 装配 DDD 角色继承与约束规则持久化适配器。 */
        @Bean
        public JpaDddRoleConstraintAdapter jpaDddRoleConstraintAdapter(
                SystemJpaRepository systemRepo,
                SystemConstraintSwitchJpaRepository switchRepo,
                RoleJpaRepository roleRepo,
                RoleHierarchyJpaRepository hierarchyRepo,
                RoleUiResourceJpaRepository roleUiRepo,
                ConstraintRuleJpaRepository constraintRepo,
                ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
                ConstraintUiMemberJpaRepository constraintUiMemberRepo,
                HmacIntegrityPersistenceSupport hmacSupport,
                RbacSnapshotPersistenceLoader snapshotLoader) {
            return new JpaDddRoleConstraintAdapter(
                    systemRepo, switchRepo, roleRepo, hierarchyRepo, roleUiRepo,
                    constraintRepo, constraintRoleMemberRepo, constraintUiMemberRepo,
                    hmacSupport, snapshotLoader);
        }

        /** 装配 DDD 认证与会话应用服务。 */
        @Bean
        public DddIdentitySessionService dddIdentitySessionService(
                DddUserAccountRepository accountRepository,
                DddUserSessionRepository sessionRepository,
                PasswordCryptoPort passwordCryptoPort,
                JwtTokenPort jwtTokenPort,
                ConstraintRuleEngine constraintRuleEngine,
                CurrentOperatorProvider operatorProvider,
                MutationAuditRecorder auditRecorder) {
            return new DddIdentitySessionService(
                    accountRepository, sessionRepository, passwordCryptoPort, jwtTokenPort,
                    constraintRuleEngine, operatorProvider, auditRecorder);
        }

        /** 装配 DDD 角色继承与跨系统赋权应用服务。 */
        @Bean
        public DddRoleHierarchyService dddRoleHierarchyService(
                DddRoleHierarchyRepository repository,
                OperatorPrivilegeCeilingPolicy ceilingPolicy,
                StaticConstraintCompliancePolicy compliancePolicy,
                CurrentOperatorProvider operatorProvider,
                MutationAuditRecorder auditRecorder) {
            return new DddRoleHierarchyService(
                    repository, ceilingPolicy, compliancePolicy, operatorProvider, auditRecorder);
        }

        /** 装配 DDD 约束规则与开关管理应用服务。 */
        @Bean
        public DddConstraintManagementService dddConstraintManagementService(
                DddConstraintRuleRepository repository,
                ConstraintRuleEngine ruleEngine,
                OperatorPrivilegeCeilingPolicy ceilingPolicy,
                StaticConstraintCompliancePolicy compliancePolicy,
                CurrentOperatorProvider operatorProvider,
                MutationAuditRecorder auditRecorder) {
            return new DddConstraintManagementService(
                    repository, ruleEngine, ceilingPolicy, compliancePolicy, operatorProvider, auditRecorder);
        }

        /** 装配 DDD 外部组织目录只读应用服务。 */
        @Bean
        public DddExternalDirectoryService dddExternalDirectoryService(
                DddExternalDirectoryRepository directoryRepository) {
            return new DddExternalDirectoryService(directoryRepository);
        }

        /** 装配 DDD 鉴权模拟单一职责持久化适配器。 */
        @Bean
        public JpaDddAuthorizationSimulationAdapter jpaDddAuthorizationSimulationAdapter(
                RbacSnapshotPersistenceLoader snapshotLoader) {
            return new JpaDddAuthorizationSimulationAdapter(snapshotLoader);
        }

        /** 装配 DDD 鉴权模拟检查与五步决策路径解释应用服务。 */
        @Bean
        public DddAuthorizationSimulationService dddAuthorizationSimulationService(
                DddAuthorizationSimulationRepository repository,
                AuthorizationSimulationPolicy simulationPolicy,
                CurrentOperatorProvider operatorProvider) {
            return new DddAuthorizationSimulationService(repository, simulationPolicy, operatorProvider);
        }
    }

    /**
     * 切片 3：{@code fullpower}（满血领域对象，按消费者隔离单一端口适配器，Servlet MVC 读写平面）。
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
    public static class FullPowerServletBackendConfig {

        /** 构造 FullPower Servlet 范式装配切片。 */
        public FullPowerServletBackendConfig() {
        }

        /** 装配 FullPower 用户账号窄持久化适配器。 */
        @Bean
        public JpaFullPowerAccountAdapter jpaFullPowerAccountAdapter(
                SystemJpaRepository systemRepo,
                UserJpaRepository userRepo,
                SessionJpaRepository sessionRepo,
                SessionActiveRoleJpaRepository sessionActiveRoleRepo,
                HmacIntegrityPersistenceSupport hmacSupport,
                RbacSnapshotPersistenceLoader snapshotLoader,
                LoginAttemptPersistenceSupport loginAttemptSupport) {
            return new JpaFullPowerAccountAdapter(
                    systemRepo, userRepo, sessionRepo, sessionActiveRoleRepo,
                    hmacSupport, snapshotLoader, loginAttemptSupport);
        }

        /** 装配 FullPower 用户会话窄持久化适配器。 */
        @Bean
        public JpaFullPowerSessionAdapter jpaFullPowerSessionAdapter(
                SystemJpaRepository systemRepo,
                SessionJpaRepository sessionRepo,
                SessionActiveRoleJpaRepository sessionActiveRoleRepo,
                TokenRevocationJpaRepository tokenRevocationRepo,
                HmacIntegrityPersistenceSupport hmacSupport,
                RbacSnapshotPersistenceLoader snapshotLoader,
                SessionAuthzSnapshotPort sessionSnapshotPort,
                LoginAttemptPersistenceSupport loginAttemptSupport) {
            return new JpaFullPowerSessionAdapter(
                    systemRepo, sessionRepo, sessionActiveRoleRepo, tokenRevocationRepo,
                    hmacSupport, snapshotLoader, sessionSnapshotPort, loginAttemptSupport);
        }

        /** 装配 FullPower 外部组织目录窄只读适配器。 */
        @Bean
        public JpaFullPowerDirectoryAdapter jpaFullPowerDirectoryAdapter(
                DepartmentJpaRepository departmentRepo,
                UserJpaRepository userRepo,
                HmacIntegrityPersistenceSupport hmacSupport) {
            return new JpaFullPowerDirectoryAdapter(departmentRepo, userRepo, hmacSupport);
        }

        /** 装配 FullPower 角色与约束持久化适配器。 */
        @Bean
        public JpaFullPowerRoleConstraintAdapter jpaFullPowerRoleConstraintAdapter(
                SystemJpaRepository systemRepo,
                SystemConstraintSwitchJpaRepository switchRepo,
                RoleJpaRepository roleRepo,
                RoleHierarchyJpaRepository hierarchyRepo,
                RoleUiResourceJpaRepository roleUiRepo,
                ConstraintRuleJpaRepository constraintRepo,
                ConstraintRoleMemberJpaRepository constraintRoleMemberRepo,
                ConstraintUiMemberJpaRepository constraintUiMemberRepo,
                HmacIntegrityPersistenceSupport hmacSupport,
                RbacSnapshotPersistenceLoader snapshotLoader) {
            return new JpaFullPowerRoleConstraintAdapter(
                    systemRepo, switchRepo, roleRepo, hierarchyRepo, roleUiRepo,
                    constraintRepo, constraintRoleMemberRepo, constraintUiMemberRepo,
                    hmacSupport, snapshotLoader);
        }

        /** 装配 FullPower 业务合规网关服务。 */
        @Bean
        public FullPowerComplianceService fullPowerComplianceService(
                JpaFullPowerRoleConstraintAdapter persistenceAdapter,
                ConstraintRuleEngine constraintRuleEngine,
                OperatorPrivilegeCeilingPolicy ceilingPolicy,
                StaticConstraintCompliancePolicy compliancePolicy) {
            return new FullPowerComplianceService(
                    persistenceAdapter, constraintRuleEngine, ceilingPolicy, compliancePolicy);
        }

        /** 装配 FullPower 账号与会话目录服务。 */
        @Bean
        public FullPowerIdentityCatalogService fullPowerIdentityCatalogService(
                FullPowerAccountPersistencePort accountPersistencePort,
                FullPowerSessionPersistencePort sessionPersistencePort,
                PasswordCryptoPort passwordCryptoPort,
                JwtTokenPort jwtTokenPort,
                ConstraintRuleEngine constraintRuleEngine) {
            return new FullPowerIdentityCatalogService(
                    accountPersistencePort, sessionPersistencePort,
                    passwordCryptoPort, jwtTokenPort, constraintRuleEngine);
        }

        /** 装配 FullPower 角色与约束目录服务。 */
        @Bean
        public FullPowerRoleCatalogService fullPowerRoleCatalogService(
                JpaFullPowerRoleConstraintAdapter roleConstraintAdapter,
                FullPowerComplianceGateway complianceGateway,
                CurrentOperatorProvider operatorProvider) {
            return new FullPowerRoleCatalogService(
                    roleConstraintAdapter, roleConstraintAdapter, complianceGateway, operatorProvider);
        }

        /** 装配 FullPower 认证与会话超薄用例服务。 */
        @Bean
        public FullPowerIdentitySessionService fullPowerIdentitySessionService(
                FullPowerIdentityCatalogService catalogService,
                ConstraintRuleEngine constraintRuleEngine,
                JwtTokenPort jwtTokenPort,
                CurrentOperatorProvider operatorProvider,
                MutationAuditRecorder auditRecorder) {
            return new FullPowerIdentitySessionService(
                    catalogService, constraintRuleEngine, jwtTokenPort, operatorProvider, auditRecorder);
        }

        /** 装配 FullPower 角色继承与跨系统赋权超薄用例服务。 */
        @Bean
        public FullPowerRoleHierarchyService fullPowerRoleHierarchyService(
                FullPowerRoleCatalogService catalog,
                MutationAuditRecorder auditRecorder) {
            return new FullPowerRoleHierarchyService(catalog, auditRecorder);
        }

        /** 装配 FullPower 约束规则与开关管理超薄用例服务。 */
        @Bean
        public FullPowerConstraintManagementService fullPowerConstraintManagementService(
                FullPowerRoleCatalogService catalog,
                MutationAuditRecorder auditRecorder) {
            return new FullPowerConstraintManagementService(catalog, auditRecorder);
        }

        /** 装配 FullPower 外部组织目录只读用例服务。 */
        @Bean
        public FullPowerExternalDirectoryService fullPowerExternalDirectoryService(
                FullPowerDirectoryQueryPort directoryQueryPort) {
            return new FullPowerExternalDirectoryService(directoryQueryPort);
        }

        /** 装配 FullPower 鉴权模拟单一职责持久化适配器。 */
        @Bean
        public JpaFullPowerAuthorizationSimulationAdapter jpaFullPowerAuthorizationSimulationAdapter(
                RbacSnapshotPersistenceLoader snapshotLoader) {
            return new JpaFullPowerAuthorizationSimulationAdapter(snapshotLoader);
        }

        /** 装配 FullPower 鉴权模拟目录服务。 */
        @Bean
        public FullPowerAuthorizationCatalogService fullPowerAuthorizationCatalogService(
                FullPowerAuthorizationSimulationPort simulationPort,
                AuthorizationSimulationPolicy simulationPolicy) {
            return new FullPowerAuthorizationCatalogService(simulationPort, simulationPolicy);
        }

        /** 装配 FullPower 鉴权模拟检查与五步决策路径解释超薄用例服务。 */
        @Bean
        public FullPowerAuthorizationSimulationService fullPowerAuthorizationSimulationService(
                FullPowerAuthorizationCatalogService catalogService,
                CurrentOperatorProvider operatorProvider) {
            return new FullPowerAuthorizationSimulationService(catalogService, operatorProvider);
        }
    }

    /**
     * 切片 4：{@code fullpower}（Spring WebFlux + R2DBC + Reactive Redis 非阻塞高频只读平面）。
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
    @ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
    public static class FullPowerReactiveBackendConfig {

        /** 构造 FullPower Reactive 范式装配切片。 */
        public FullPowerReactiveBackendConfig() {
        }

        /** 装配纯 R2DBC 数据快照与组织目录只读适配器。 */
        @Bean
        public R2dbcFullPowerSnapshotAndDirectoryAdapter r2dbcFullPowerSnapshotAndDirectoryAdapter(
                DatabaseClient db,
                FieldEncryptionPort fieldEncryptionPort,
                RowIntegrityMacPort rowIntegrityMacPort,
                ObjectProvider<ReactiveStringRedisTemplate> reactiveRedisProvider,
                ObjectMapper objectMapper,
                ReactiveReadMetrics metrics) {
            return new R2dbcFullPowerSnapshotAndDirectoryAdapter(
                    db, fieldEncryptionPort, rowIntegrityMacPort, reactiveRedisProvider, objectMapper, metrics);
        }

        /** 装配响应式作用域缓存与纯领域会话策略协调器。 */
        @Bean
        public ReactiveSessionAuthzResolver reactiveSessionAuthzResolver(
                FullPowerReactiveReadPort reactiveReadPort,
                AuthzSnapshotCachePort snapshotCachePort,
                SessionAuthorizationPolicy sessionAuthorizationPolicy,
                ReactiveReadMetrics metrics) {
            return new ReactiveSessionAuthzResolver(
                    reactiveReadPort, snapshotCachePort, sessionAuthorizationPolicy, metrics);
        }

        /** 装配响应式高频只读查询用例服务（覆盖 NFR-04 全部 9 项高频只读业务接口）。 */
        @Bean
        public FullPowerReactiveQueryService fullPowerReactiveQueryService(
                FullPowerReactiveReadPort reactiveReadPort,
                FullPowerReactiveSessionPort reactiveSessionPort,
                AuthorizationSimulationPolicy simulationPolicy,
                ReactiveReadMetrics metrics) {
            return new FullPowerReactiveQueryService(reactiveReadPort, reactiveSessionPort, simulationPolicy,
                    work -> metrics.measure(Stage.SIMULATION_POLICY, work));
        }
    }
}
