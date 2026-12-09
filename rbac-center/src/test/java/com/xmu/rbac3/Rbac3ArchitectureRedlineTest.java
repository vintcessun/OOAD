package com.xmu.rbac3;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.xmu.rbac3.config.BackendStrategyValidator;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase;
import com.xmu.rbac3.service.port.constraint.ConstraintManagementUseCase;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.springframework.mock.env.MockEnvironment;

/**
 * 架构边界与代码审查红线（ArchUnit + 策略校验器）自动化门禁测试：
 * <ol>
 *   <li>共享 {@code api} 层绝不直接访问 {@code infrastructure} 或任何具体范式包（{@code structured}/{@code ddd}/{@code fullpower}）；</li>
 *   <li>{@code structured}、{@code ddd}、{@code fullpower} 三套实现彼此零跨范式引用；</li>
 *   <li>{@code service.ddd.domain} 保持 100% 纯净领域模型（零 Spring、零 JPA、零 Servlet、零 Reactor 依赖）；</li>
 *   <li>严禁在 {@code infrastructure.persistence} 之外直接注入 {@link EntityManager} 或编写 {@link Query} 查询表达式；</li>
 *   <li>严禁在公开 {@code UseCase} 业务接口方法上引入 {@code boolean} 标志参数控制耦合（红线 1）；</li>
 *   <li>{@link BackendStrategyValidator} 拒绝未知/空白策略名，且禁止非 {@code fullpower} 范式启动 WebFlux Reactive 平面。</li>
 * </ol>
 */
class Rbac3ArchitectureRedlineTest {

    private static JavaClasses productionClasses;

    @BeforeAll
    static void importProductionClasses() {
        productionClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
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
    void publicUseCaseInterfaces_mustHaveZeroBooleanControlCouplingParameters() {
        List<Class<?>> useCases = List.of(
                RoleHierarchyGrantUseCase.class,
                ConstraintManagementUseCase.class,
                IdentitySessionUseCase.class,
                ExternalDirectoryUseCase.class);
        for (Class<?> useCase : useCases) {
            for (Method method : useCase.getDeclaredMethods()) {
                for (Class<?> paramType : method.getParameterTypes()) {
                    assertThat(paramType)
                            .withFailMessage("Redline 1 violation: boolean parameter on %s#%s", useCase.getSimpleName(), method.getName())
                            .isNotIn(boolean.class, Boolean.class);
                }
            }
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
