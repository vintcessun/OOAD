package com.xmu.rbac3;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.xmu.rbac3.config.BackendStrategyValidator;
import com.xmu.rbac3.infrastructure.aop.GrantMutation;
import com.xmu.rbac3.infrastructure.aop.PreserveOperableSuperAdmin;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.AfterCommitCacheEvictionSupport;
import com.xmu.rbac3.service.ddd.domain.DddConstraintRuleRepository;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository;
import com.xmu.rbac3.service.ddd.domain.DddRoleHierarchyRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserAccountRepository;
import com.xmu.rbac3.service.ddd.domain.DddUserSessionRepository;
import com.xmu.rbac3.service.fullpower.application.FullPowerIdentityCatalogService;
import com.xmu.rbac3.service.fullpower.application.FullPowerRoleCatalogService;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.policy.OperableSuperAdminPolicy;
import com.xmu.rbac3.service.port.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.port.policy.StaticConstraintCompliancePolicy;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.data.jpa.repository.Query;
import org.springframework.mock.env.MockEnvironment;

/**
 * 架构边界与代码审查红线（ArchUnit + 深度控制耦合/命名/分层自检）自动化门禁测试：
 * <ol>
 *   <li>共享 {@code api} 层绝不直接访问 {@code infrastructure} 或任何具体范式包；</li>
 *   <li>{@code structured}、{@code ddd}、{@code fullpower} 三套实现彼此零跨范式引用；</li>
 *   <li>{@code service.ddd.domain} 保持 100% 纯净领域模型（零 Spring、零 JPA、零 Servlet、零 Reactor 依赖）；</li>
 *   <li>严禁在 {@code infrastructure.persistence} 之外直接注入 {@link EntityManager} 或编写 {@link Query} 查询表达式；</li>
 *   <li>严禁持久化层（{@code infrastructure.persistence..}）依赖业务策略层或抛 {@code PRIVILEGE_CEILING_EXCEEDED} 等策略裁决；</li>
 *   <li>严禁公开 {@code UseCase}、内部领域仓储/端口、Catalog 服务及自定义 AOP 注解引入布尔控制耦合开关，严禁以 {@code null} 暗示清空缓存；</li>
 *   <li>严禁生产与测试类名中出现 {@code Chain1}/{@code Chain2} 等按开发任务分批命名的非业务类名，严禁生产包出现抛 {@link UnsupportedOperationException} 的假桩实现。</li>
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
    void dddDomainModel_mustRemainPureJdkWithoutFrameworkOrOrmLeakage() {
        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.service.ddd.domain..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "jakarta.persistence..",
                        "jakarta.servlet..",
                        "reactor..",
                        "com.xmu.rbac3.infrastructure..",
                        "com.xmu.rbac3.api..")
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
    void persistenceLayer_mustNotPerformBusinessPolicyAdjudication_andBusinessServicesMustNotTouchAopInternals() {
        // 持久化层只允许组装快照数据，严禁反向依赖纯业务策略对象（消除审查项 #1 / H01）
        noClasses()
                .that().resideInAPackage("com.xmu.rbac3.infrastructure.persistence..")
                .should().dependOnClassesThat()
                .areAssignableTo(StaticConstraintCompliancePolicy.class)
                .orShould().dependOnClassesThat().areAssignableTo(OperableSuperAdminPolicy.class)
                .orShould().dependOnClassesThat().areAssignableTo(OperatorPrivilegeCeilingPolicy.class)
                .check(productionClasses);

        // 业务层仅允许使用声明式注解，严禁直接耦合 AOP 切面实现或内部审计槽位实现（消除审查项 H03）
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
        // 1. 公开 UseCase、内部窄端口与 FullPower Catalog 服务方法：除代表客户端目标数据字段的 updateSystemSwitch/toggleSystemSwitch 外，严禁 boolean 控制参数
        Set<String> targetStateDataMethods = Set.of("updateSystemSwitch", "toggleSystemSwitch");
        List<Class<?>> checkedContracts = List.of(
                RoleHierarchyGrantUseCase.class,
                ConstraintManagementUseCase.class,
                IdentitySessionUseCase.class,
                ExternalDirectoryUseCase.class,
                DddRoleHierarchyRepository.class,
                DddConstraintRuleRepository.class,
                DddUserAccountRepository.class,
                DddUserSessionRepository.class,
                DddExternalDirectoryRepository.class,
                FullPowerRolePersistencePort.class,
                FullPowerAccountPersistencePort.class,
                FullPowerSessionPersistencePort.class,
                FullPowerDirectoryQueryPort.class,
                FullPowerIdentityCatalogService.class,
                FullPowerRoleCatalogService.class,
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

        // 2. 缓存淘汰组件严禁以 null 键暗示清空整区（消除审查项 C02）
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
}
