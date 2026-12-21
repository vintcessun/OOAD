package com.xmu.rbac3.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.xmu.rbac3.api.common.HttpErrorStatusMapper;
import com.xmu.rbac3.config.BackendStrategyValidator;
import com.xmu.rbac3.infrastructure.cache.ScopedAuthzSnapshotCacheAdapter;
import com.xmu.rbac3.infrastructure.crypto.HmacRowIntegrityAdapter;
import com.xmu.rbac3.infrastructure.crypto.Rs256JwtTokenAdapter;
import com.xmu.rbac3.infrastructure.integration.CourseIntegrationProxyFilter;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.AfterCommitCacheEvictionSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.service.ddd.domain.DddAuthorizationSimulationRepository;
import com.xmu.rbac3.service.ddd.domain.DddConstraintRuleRepository;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository;
import com.xmu.rbac3.service.ddd.domain.DddRoleHierarchyRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserAccountRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository;
import com.xmu.rbac3.service.fullpower.application.FullPowerAuthorizationCatalogService;
import com.xmu.rbac3.service.fullpower.application.FullPowerIdentityCatalogService;
import com.xmu.rbac3.service.fullpower.application.FullPowerRoleCatalogService;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAuthorizationSimulationPort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerComplianceGateway;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSimulatedSubject;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.authz.AuthorizationSimulationUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort;
import com.xmu.rbac3.service.governance.port.RoleConstraintGovernancePersistencePort;
import com.xmu.rbac3.service.governance.port.SessionProfilePersistencePort;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.DepartmentUserGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.RoleConstraintGovernanceUseCase;
import com.xmu.rbac3.service.port.governance.SessionProfileUseCase;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase;
import com.xmu.rbac3.service.port.log.AuditLogPort;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import com.xmu.rbac3.service.shared.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.shared.constraint.RolePermissionConstraintEvaluators;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import com.xmu.rbac3.service.shared.policy.OperableSuperAdminPolicy;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.SessionAuthorizationPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Method;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.Query;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;

/**
 * 架构边界、契约纯净度与安全红线自动化门禁测试：
 * <ol>
 *   <li>共享 {@code api} 层绝不直接访问 {@code infrastructure} 或任何具体范式包；</li>
 *   <li>{@code structured}、{@code ddd}、{@code fullpower} 三套实现彼此零跨范式引用；</li>
 *   <li>{@code service.port..} 保持 100% 纯契约（零 Spring 组件注解、零 HTTP 协议耦合），{@code service.shared..} 保持 100% 纯 JDK 实现；</li>
 *   <li>{@code service.ddd..}、{@code service.fullpower..}、{@code service.port..}、{@code service.shared..} 对 {@code infrastructure..} / {@code config..} / {@code api..} 零反向依赖；</li>
 *   <li>{@code service.ddd.domain..} 与 {@code service.fullpower.domain..} 保持纯 JDK 且对任何 {@code *UseCase} 及其嵌套 DTO 零耦合；</li>
 *   <li>持久化层（{@code infrastructure.persistence..}）严禁耦合约束评估引擎、业务策略或会话缓存适配器实现；</li>
 *   <li>RS256 JWT 适配器在生产默认模式（{@code allowEphemeralKey=false}）缺失持久密钥时启动期快速失败，并支持多公钥 {@code kid} 平滑轮换验签。</li>
 * </ol>
 */
class Rbac3ArchitectureRedlineTest {

    private static JavaClasses productionClasses;
    private static JavaClasses allClasses;

    @BeforeAll
    static void importClasses() {
        productionClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.xmu.rbac3");
        allClasses = new ClassFileImporter()
                .importPackages("com.xmu.rbac3");
    }

    @Test
    void sharedApiLayer_mustNotDependOnInfrastructureOrConcreteParadigms() {
        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.api..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "com.xmu.rbac3.infrastructure..",
                        "com.xmu.rbac3.service.structured..",
                        "com.xmu.rbac3.service.ddd..",
                        "com.xmu.rbac3.service.fullpower..")
                .check(productionClasses);
    }

    @Test
    void threeBackendParadigms_mustBeMutuallyIsolated() {
        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.service.structured..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "com.xmu.rbac3.service.ddd..",
                        "com.xmu.rbac3.service.fullpower..",
                        "com.xmu.rbac3.infrastructure.persistence.adapter.ddd..",
                        "com.xmu.rbac3.infrastructure.persistence.adapter.fullpower..")
                .check(productionClasses);

        noClasses()
                .that().resideInAnyPackage(
                        "com.xmu.rbac3.service.ddd..",
                        "com.xmu.rbac3.infrastructure.persistence.adapter.ddd..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "com.xmu.rbac3.service.structured..",
                        "com.xmu.rbac3.service.fullpower..",
                        "com.xmu.rbac3.infrastructure.persistence.adapter.fullpower..")
                .check(productionClasses);

        noClasses()
                .that().resideInAnyPackage(
                        "com.xmu.rbac3.service.fullpower..",
                        "com.xmu.rbac3.infrastructure.persistence.adapter.fullpower..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "com.xmu.rbac3.service.structured..",
                        "com.xmu.rbac3.service.ddd..",
                        "com.xmu.rbac3.infrastructure.persistence.adapter.ddd..")
                .check(productionClasses);
    }

    @Test
    void portPackage_mustBePureTransportAgnosticContracts_andSharedPackageMustBePureJdk() {
        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.service.port..")
                .should().beAnnotatedWith(Component.class)
                .orShould().beAnnotatedWith(Service.class)
                .orShould().beAnnotatedWith(Repository.class)
                .orShould().beAnnotatedWith(Configuration.class)
                .check(productionClasses);

        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.service.port..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "jakarta..",
                        "com.xmu.rbac3.api..",
                        "com.xmu.rbac3.config..",
                        "com.xmu.rbac3.infrastructure..",
                        "com.xmu.rbac3.service.shared..",
                        "com.xmu.rbac3.service.structured..",
                        "com.xmu.rbac3.service.ddd..",
                        "com.xmu.rbac3.service.fullpower..")
                .check(productionClasses);

        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.service.shared..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "jakarta..",
                        "reactor..",
                        "com.xmu.rbac3.api..",
                        "com.xmu.rbac3.config..",
                        "com.xmu.rbac3.infrastructure..",
                        "com.xmu.rbac3.service.structured..",
                        "com.xmu.rbac3.service.ddd..",
                        "com.xmu.rbac3.service.fullpower..")
                .check(productionClasses);
    }

    @Test
    void dddAndFullPower_mustHaveZeroReverseDependenciesOnInfrastructureConfigOrApi_andDomainsMustNotTouchUseCaseDtos() {
        noClasses()
                .that().resideInAnyPackage(
                        "com.xmu.rbac3.service.ddd..",
                        "com.xmu.rbac3.service.fullpower..",
                        "com.xmu.rbac3.service.governance..",
                        "com.xmu.rbac3.service.port..",
                        "com.xmu.rbac3.service.shared..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "com.xmu.rbac3.infrastructure..",
                        "com.xmu.rbac3.config..",
                        "com.xmu.rbac3.api..")
                .check(productionClasses);

        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.service.governance..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "com.xmu.rbac3.service.structured..",
                        "com.xmu.rbac3.service.ddd..",
                        "com.xmu.rbac3.service.fullpower..")
                .check(productionClasses);

        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.service.fullpower..")
                .should().dependOnClassesThat()
                .resideInAPackage("org.springframework.security..")
                .check(productionClasses);

        noClasses()
                .that().resideInAnyPackage(
                        "com.xmu.rbac3.service.ddd.domain..",
                        "com.xmu.rbac3.service.fullpower.domain..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "jakarta.persistence..",
                        "jakarta.servlet..",
                        "reactor..")
                .orShould().dependOnClassesThat()
                .haveNameMatching(".*UseCase(\\$.*)?")
                .check(productionClasses);
    }

    @Test
    void entityManagerAndJpqlQueries_mustStayInsidePersistenceInfrastructureOnly() {
        noClasses()
                .that().resideOutsideOfPackage("com.xmu.rbac3.infrastructure.persistence..")
                .should().dependOnClassesThat().areAssignableTo(EntityManager.class)
                .orShould().dependOnClassesThat().areAssignableTo(Query.class)
                .check(productionClasses);
    }

    @Test
    void persistenceLayer_mustNotDependOnConstraintEnginePoliciesOrCacheAdapter_andServicesMustNotTouchAopInternals() {
        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.infrastructure.persistence..")
                .should().dependOnClassesThat().areAssignableTo(ConstraintRuleEngine.class)
                .orShould().dependOnClassesThat().areAssignableTo(ConstraintEvaluatorRegistry.class)
                .orShould().dependOnClassesThat().areAssignableTo(StaticConstraintCompliancePolicy.class)
                .orShould().dependOnClassesThat().areAssignableTo(OperableSuperAdminPolicy.class)
                .orShould().dependOnClassesThat().areAssignableTo(OperatorPrivilegeCeilingPolicy.class)
                .orShould().dependOnClassesThat().areAssignableTo(SessionAuthorizationPolicy.class)
                .orShould().dependOnClassesThat().areAssignableTo(AuthorizationSimulationPolicy.class)
                .orShould().dependOnClassesThat().areAssignableTo(ScopedAuthzSnapshotCacheAdapter.class)
                .check(productionClasses);

        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.service..")
                .should().dependOnClassesThat()
                .haveSimpleNameEndingWith("Aspect")
                .orShould().dependOnClassesThat()
                .haveSimpleName("TransactionScopedMutationAuditRecorder")
                .check(productionClasses);
    }

    @Test
    void zeroControlCoupling_acrossPublicUseCasesInternalPortsCatalogsAnnotationsAndCacheHelper() {
        Set<String> targetStateDataMethods = Set.of("updateSystemSwitch", "toggleSystemSwitch");
        List<Class<?>> checkedContracts = List.of(
                RoleHierarchyGrantUseCase.class,
                ConstraintManagementUseCase.class,
                IdentitySessionUseCase.class,
                ExternalDirectoryUseCase.class,
                AuthorizationSimulationUseCase.class,
                SessionProfileUseCase.class,
                SystemResourceGovernanceUseCase.class,
                DepartmentUserGovernanceUseCase.class,
                RoleConstraintGovernanceUseCase.class,
                SessionProfilePersistencePort.class,
                SystemResourcePersistencePort.class,
                DepartmentUserPersistencePort.class,
                RoleConstraintGovernancePersistencePort.class,
                DddRoleHierarchyRepository.class,
                DddConstraintRuleRepository.class,
                DddUserAccountRepository.class,
                DddUserSessionRepository.class,
                DddExternalDirectoryRepository.class,
                DddAuthorizationSimulationRepository.class,
                FullPowerRolePersistencePort.class,
                FullPowerAccountPersistencePort.class,
                FullPowerSessionPersistencePort.class,
                FullPowerDirectoryQueryPort.class,
                FullPowerAuthorizationSimulationPort.class,
                FullPowerIdentityCatalogService.class,
                FullPowerRoleCatalogService.class,
                FullPowerAuthorizationCatalogService.class,
                FullPowerComplianceGateway.class,
                OperatorPrivilegeCeilingPolicy.class,
                AuditLogPort.class,
                GrantMutation.class,
                PreserveOperableSuperAdmin.class);

        for (Class<?> contract : checkedContracts) {
            for (Method method : contract.getDeclaredMethods()) {
                if (method.isSynthetic()) {
                    continue;
                }
                assertThat(method.getReturnType() == boolean.class && contract.isAnnotation())
                        .withFailMessage("Control-coupling boolean attribute on annotation %s#%s",
                                contract.getSimpleName(), method.getName())
                        .isFalse();
                if (targetStateDataMethods.contains(method.getName())) {
                    continue;
                }
                for (Class<?> paramType : method.getParameterTypes()) {
                    assertThat(paramType)
                            .withFailMessage("Control-coupling boolean parameter on %s#%s",
                                    contract.getSimpleName(), method.getName())
                            .isNotIn(boolean.class, Boolean.class);
                }
            }
        }

        AfterCommitCacheEvictionSupport cacheHelper = new AfterCommitCacheEvictionSupport(new ConcurrentMapCacheManager("demo"));
        assertThatThrownBy(() -> cacheHelper.evictCacheEntryAfterCommit("demo", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void classNames_mustReflectBusinessConcepts_noChain1Chain2OrUnsupportedPlaceholderAdapters() {
        for (JavaClass clazz : allClasses) {
            assertThat(clazz.getSimpleName())
                    .withFailMessage("Artificial task-batch naming forbidden: %s", clazz.getFullName())
                    .doesNotContain("Chain1")
                    .doesNotContain("Chain2");
        }
        for (JavaClass prodClass : productionClasses) {
            assertThat(prodClass.getSimpleName())
                    .withFailMessage("LSP-violating placeholder guard/stub forbidden in production: %s", prodClass.getFullName())
                    .doesNotContain("ReadOnlyReactivePersistenceGuard")
                    .doesNotContain("UnsupportedPasswordPort")
                    .doesNotContain("UnsupportedJwtPort");
        }
    }

    @Test
    void backendStrategyValidator_rejectsInvalidStrategyAndNonFullPowerReactiveMode() {
        MockEnvironment invalidEnv = new MockEnvironment()
                .withProperty("app.backend-strategy", "anemic-mvp")
                .withProperty("spring.main.web-application-type", "servlet");
        assertThatThrownBy(() -> new BackendStrategyValidator(invalidEnv).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class);

        MockEnvironment structuredReactiveEnv = new MockEnvironment()
                .withProperty("app.backend-strategy", "structured")
                .withProperty("spring.main.web-application-type", "reactive");
        assertThatThrownBy(() -> new BackendStrategyValidator(structuredReactiveEnv).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void rs256JwtTokenAdapter_enforcesProductionFailFast_supportsPemKeyRotationJwks_andThumbprintsEphemeralKid() throws Exception {
        // 1. 生产默认 allowEphemeralKey=false 且未配置持久 PEM 密钥时，启动期必须立即失败
        assertThatThrownBy(() -> new Rs256JwtTokenAdapter(
                        "https://identity.rbac3.xmu.edu.cn", "rbac3-prod-v1", 7200L, false, "", "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allow-ephemeral-key is false");

        // 2. 配置持久 PEM 密钥对 + previous-public-keys 轮换历史公钥时，支持按 kid 平滑双钥验签与多公钥 JWKS 发布
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair v1Pair = kpg.generateKeyPair();
        KeyPair v2Pair = kpg.generateKeyPair();
        KeyPair unknownPair = kpg.generateKeyPair();

        String v1PrivB64 = Base64.getEncoder().encodeToString(v1Pair.getPrivate().getEncoded());
        String v1PubPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(v1Pair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
        String v2PrivPem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getEncoder().encodeToString(v2Pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";
        String v2PubB64 = Base64.getEncoder().encodeToString(v2Pair.getPublic().getEncoded());

        Rs256JwtTokenAdapter oldSigner = new Rs256JwtTokenAdapter(
                "https://identity.rbac3.xmu.edu.cn", "rbac3-rs256-v1", 7200L, false, v1PrivB64, v1PubPem, "");
        Rs256JwtTokenAdapter rotatedVerifier = new Rs256JwtTokenAdapter(
                "https://identity.rbac3.xmu.edu.cn", "rbac3-rs256-v2", 7200L, false, v2PrivPem, v2PubB64,
                "rbac3-rs256-v1=" + v1PubPem);
        Rs256JwtTokenAdapter rogueSigner = new Rs256JwtTokenAdapter(
                "https://identity.rbac3.xmu.edu.cn",
                "rbac3-rs256-rogue",
                7200L,
                false,
                Base64.getEncoder().encodeToString(unknownPair.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(unknownPair.getPublic().getEncoded()),
                "");

        IssuedAccessToken oldToken = oldSigner.issueToken("sso-user-1", 10L, "rbac-center", 0L);
        IssuedAccessToken newToken = rotatedVerifier.issueToken("sso-user-2", 11L, "course-project-management", 3L);
        IssuedAccessToken rogueToken = rogueSigner.issueToken("sso-rogue", 99L, "rbac-center", 0L);

        VerifiedJwtClaims verifiedOld = rotatedVerifier.parseAndVerify(oldToken.accessToken());
        VerifiedJwtClaims verifiedNew = rotatedVerifier.parseAndVerify(newToken.accessToken());
        assertThat(verifiedOld.subject()).isEqualTo("sso-user-1");
        assertThat(verifiedNew.subject()).isEqualTo("sso-user-2");
        assertThat(verifiedNew.tokenVersion()).isEqualTo(3L);

        List<Map<String, Object>> jwksKeys = (List<Map<String, Object>>) rotatedVerifier.publicJwks().get("keys");
        assertThat(jwksKeys).hasSize(2);
        assertThat(jwksKeys).extracting(m -> m.get("kid"))
                .containsExactly("rbac3-rs256-v2", "rbac3-rs256-v1");

        assertThatThrownBy(() -> rotatedVerifier.parseAndVerify(rogueToken.accessToken()))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(BusinessErrorCode.TOKEN_SIGNATURE_INVALID);

        // 3. 显式开启 allowEphemeralKey=true 时，自动在 kid 尾部绑定 SHA-256 公钥指纹，防止不同实例固定 kid 碰撞
        Rs256JwtTokenAdapter demoA = new Rs256JwtTokenAdapter(
                "https://identity.rbac3.xmu.edu.cn", "rbac3-demo", 7200L, true, "", "", "");
        Rs256JwtTokenAdapter demoB = new Rs256JwtTokenAdapter(
                "https://identity.rbac3.xmu.edu.cn", "rbac3-demo", 7200L, true, "", "", "");
        assertThat(demoA.activeKid()).matches("rbac3-demo-ephemeral-[0-9a-f]{8}");
        assertThat(demoB.activeKid()).matches("rbac3-demo-ephemeral-[0-9a-f]{8}");
        assertThat(demoA.activeKid()).isNotEqualTo(demoB.activeKid());
    }

    @Test
    void pureFunctionalConstraintEvaluation_handlesSingleDirectRoleInheritingDualDsdRoles_andFullPowerSimulatedSubjectStripsTransient() throws Exception {
        // 验证 functional-design-notes.adoc 第五节答辩推演用例：
        // 会话最多直接激活 1 个角色，且提交(20)与审核(30)最多同时生效 1 个；
        // 当角色 A(10) 同时继承提交(20)与审核(30)时，只激活 A(10)：直接激活数为 1 通过基数，展开闭包命中 2 个互斥角色触发 DSD 失败；
        // 当角色 A(10) 只继承提交(20)时，命中数降为 1，两条规则全部通过。
        ConstraintEvaluatorRegistry registry = new ConstraintEvaluatorRegistry(List.of(
                new UserRoleConstraintEvaluators.SessionRoleCountEvaluator(),
                new UserRoleConstraintEvaluators.DsdMutualExclusionEvaluator(),
                new RolePermissionConstraintEvaluators.UiCoOccurrenceEvaluator()));
        List<ConstraintRuleSpec> rules = List.of(
                new ConstraintRuleSpec(
                        1L, 1L, "cpm", "SESSION_MAX_1", "单会话最多激活1个直接角色", null,
                        ConstraintDimension.USER_ROLE, ConstraintKind.CARDINALITY, "SESSION_ROLE_COUNT",
                        null, 1, true, 0L, null, Set.of(), null, Set.of(), null, Set.of(), null, Set.of()),
                new ConstraintRuleSpec(
                        2L, 1L, "cpm", "DSD_SUBMIT_AUDIT", "提交与审核动态互斥", null,
                        ConstraintDimension.USER_ROLE, ConstraintKind.MUTUAL_EXCLUSION, "DSD",
                        null, 1, true, 0L, null, Set.of(20L, 30L), null, Set.of(), null, Set.of(), null, Set.of()));
        Set<String> switches = Set.of("USER_ROLE_CARDINALITY", "USER_ROLE_MUTUAL_EXCLUSION");

        ConstraintEvaluationContext inheritsBothCtx = new ConstraintEvaluationContext(
                "cpm", Set.of(10L, 20L, 30L), Map.of(), Map.of(), Map.of(), Set.of(10L), Set.of(10L, 20L, 30L));
        List<ConstraintViolationDetail> violationsWhenInheritsBoth =
                registry.evaluateRules(switches, rules, EnforcementPhase.DYNAMIC_SESSION, inheritsBothCtx);
        assertThat(violationsWhenInheritsBoth).hasSize(1);
        assertThat(violationsWhenInheritsBoth.get(0).ruleCode()).isEqualTo("DSD_SUBMIT_AUDIT");

        ConstraintEvaluationContext inheritsSubmitOnlyCtx = new ConstraintEvaluationContext(
                "cpm", Set.of(10L, 20L, 30L), Map.of(), Map.of(), Map.of(), Set.of(10L), Set.of(10L, 20L));
        assertThat(registry.evaluateRules(switches, rules, EnforcementPhase.DYNAMIC_SESSION, inheritsSubmitOnlyCtx)).isEmpty();

        // 验证新增满血对象 FullPowerSimulatedSubject 序列化自动剥离 transient 窄协作者并支持 reattachCollaborators
        AuthorizationSimulationPolicy simPolicy = new AuthorizationSimulationPolicy(registry);
        FullPowerAuthorizationCatalogService simCatalog =
                new FullPowerAuthorizationCatalogService((sys, uid, sid) -> null, simPolicy);
        FullPowerSimulatedSubject attached = simCatalog.openSimulatedSubject("cpm", 2L);
        assertThat(attached.hasCollaboratorsAttached()).isTrue();

        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(bos)) {
            oos.writeObject(attached);
        }
        FullPowerSimulatedSubject deserialized;
        try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                new java.io.ByteArrayInputStream(bos.toByteArray()))) {
            deserialized = (FullPowerSimulatedSubject) ois.readObject();
        }
        assertThat(deserialized.hasCollaboratorsAttached()).isFalse();
        simCatalog.reattach(deserialized);
        assertThat(deserialized.hasCollaboratorsAttached()).isTrue();
    }

    @Test
    void courseIntegrationProxyFilter_enforcesOperationAuth_stripsSpoofedServiceKey_andForwardsToUpstream() throws Exception {
        com.sun.net.httpserver.HttpServer upstream = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicReference<String> receivedServiceKey =
                new java.util.concurrent.atomic.AtomicReference<>();
        upstream.createContext("/terms", exchange -> {
            receivedServiceKey.set(exchange.getRequestHeaders().getFirst("X-Audit-Service-Key"));
            String reqId = exchange.getRequestHeaders().getFirst("X-Request-ID");
            if (reqId != null) {
                exchange.getResponseHeaders().add("X-Request-ID", reqId);
            }
            exchange.getResponseHeaders().add("X-Audit-State", "confirmed");
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            byte[] resp = "{\"items\":[{\"id\":1,\"name\":\"2026-Fall\"}]}".getBytes( java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        upstream.start();

        try {
            Rs256JwtTokenAdapter jwt = new Rs256JwtTokenAdapter(
                    "https://identity.rbac3.xmu.edu.cn", "rbac3-proxy-test", 7200L, true, "", "", "");
            HmacRowIntegrityAdapter macPort = new HmacRowIntegrityAdapter(
                    "hmac-v1",
                    "OTg3NjU0MzIxMGZlZGNiYTk4NzY1NDMyMTBmZWRjYmE=",
                    org.mockito.Mockito.mock(com.xmu.rbac3.service.port.log.OperationalLogPort.class),
                    new MockEnvironment());
            HmacIntegrityPersistenceSupport hmacSupport = new HmacIntegrityPersistenceSupport(
                    org.mockito.Mockito.mock(
                            com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserRoleJpaRepository.class),
                    org.mockito.Mockito.mock(
                            com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository.class),
                    org.mockito.Mockito.mock(
                            com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort.class),
                    macPort);
            UserEntity validUser = new UserEntity();
            validUser.setId(2L);
            validUser.setSubject("sso-mock-teacher");
            validUser.setUsername("T1001");
            validUser.setPasswordHash("$2a$10$dummyhash");
            validUser.setNameCiphertext("enc");
            validUser.setNameNonce("nonce");
            validUser.setNameLookupHmac("idx");
            validUser.setPiiKeyVersion("aes-v1");
            validUser.setDepartmentId(1L);
            validUser.setStatus("ACTIVE");
            validUser.setTokenVersion(0L);
            validUser.setUserRoleVersion(0L);
            validUser.setMustChangePassword(false);
            validUser.setFailedLoginCount(0);
            validUser.setCreatedAt(java.time.Instant.parse("2026-12-08T08:00:00Z"));
            hmacSupport.resignUserRow(validUser);

            var tokenRevocationRepo = org.mockito.Mockito.mock(
                    com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository.class);
            var userRepo = org.mockito.Mockito.mock(
                    com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository.class);
            org.mockito.Mockito.when(tokenRevocationRepo.existsByJti(org.mockito.Mockito.anyString())).thenReturn(false);
            org.mockito.Mockito.when(userRepo.findBySubject("sso-mock-teacher"))
                    .thenReturn(java.util.Optional.of(validUser));

            CachedSessionAuthzSnapshot snapshot = new CachedSessionAuthzSnapshot(
                    2L, "sso-mock-teacher", "T1001", "张院长", 100L, "course-project-management",
                    0L, false, List.of(),
                    List.of(10L), List.of(10L), List.of(10L), List.of("teacher"),
                    List.of("LOGIN", "MCO"), List.of("listTerms"));

            CourseIntegrationProxyFilter filter = new CourseIntegrationProxyFilter(
                    "http://127.0.0.1:" + upstream.getAddress().getPort(),
                    jwt,
                    tokenRevocationRepo,
                    userRepo,
                    hmacSupport,
                    new com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort() {
                        @Override
                        public CachedSessionAuthzSnapshot loadOrComputeSessionSnapshot(long sid, String sys) {
                            return snapshot;
                        }

                        @Override
                        public Map<String, Set<Long>> computeCeilingUiIdsAcrossSystems(java.util.Collection<Long> roleIds) {
                            return Map.of();
                        }
                    },
                    new com.fasterxml.jackson.databind.ObjectMapper(),
                    HttpErrorStatusMapper::toHttpStatusCode);

            String cpmJwt = jwt.issueToken("sso-mock-teacher", 100L, "course-project-management", 0L).accessToken();

            // 1. 获准操作 GET /api/terms -> 200 转发至上游，且剥离客户端伪造的 X-Audit-Service-Key
            var allowReq = new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/terms");
            allowReq.addHeader("Authorization", "Bearer " + cpmJwt);
            allowReq.addHeader("X-Request-ID", "req-uuid-1");
            allowReq.addHeader("X-Audit-Service-Key", "spoofed-evil-key");
            var allowResp = new org.springframework.mock.web.MockHttpServletResponse();
            filter.doFilter(allowReq, allowResp, new org.springframework.mock.web.MockFilterChain());
            assertThat(allowResp.getStatus()).isEqualTo(200);
            assertThat(allowResp.getContentAsString()).contains("2026-Fall");
            assertThat(allowResp.getHeader("X-Audit-State")).isEqualTo("confirmed");
            assertThat(receivedServiceKey.get()).isNull();

            // 2. 未授权操作 POST /api/terms (createTerm) -> 403 FORBIDDEN，不转发至课程后端
            var denyReq = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/terms");
            denyReq.addHeader("Authorization", "Bearer " + cpmJwt);
            var denyResp = new org.springframework.mock.web.MockHttpServletResponse();
            filter.doFilter(denyReq, denyResp, new org.springframework.mock.web.MockFilterChain());
            assertThat(denyResp.getStatus()).isEqualTo(403);

            // 3. POST /api/login (courseLogin) 在中心代理路径上禁止暴露 -> 404
            var loginReq = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/login");
            loginReq.addHeader("Authorization", "Bearer " + cpmJwt);
            var loginResp = new org.springframework.mock.web.MockHttpServletResponse();
            filter.doFilter(loginReq, loginResp, new org.springframework.mock.web.MockFilterChain());
            assertThat(loginResp.getStatus()).isEqualTo(404);
        } finally {
            upstream.stop(0);
        }
    }
}
