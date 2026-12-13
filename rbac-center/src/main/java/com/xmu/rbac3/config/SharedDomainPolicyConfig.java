package com.xmu.rbac3.config;

import com.xmu.rbac3.api.common.HttpErrorStatusMapper;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluator;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.shared.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.shared.constraint.RolePermissionConstraintEvaluators;
import com.xmu.rbac3.service.shared.constraint.UserRoleConstraintEvaluators;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import com.xmu.rbac3.service.shared.policy.OperableSuperAdminPolicy;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.SessionAuthorizationPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import java.util.List;
import java.util.function.ToIntFunction;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 跨三套后端范式与双运行时平面共享的纯领域策略、RBAC2 多态评估引擎与错误状态解析函数集中装配配置。
 *
 * <p>设计意图：使 {@code service.shared..} 包保持 100% 纯 JDK 代码（零 Spring 注解），
 * 同时支持外部测试或扩展模块继续向容器注入第 12 种自定义 {@link ConstraintEvaluator}（开闭原则 OCP）。
 */
@Configuration
public class SharedDomainPolicyConfig {

    /**
     * 构造共享纯领域策略装配器。
     */
    public SharedDomainPolicyConfig() {
    }

    /** 注册内置评估器 1/11：单角色持有人数基数评估器。 */
    @Bean
    public ConstraintEvaluator roleHolderCountEvaluator() {
        return new UserRoleConstraintEvaluators.RoleHolderCountEvaluator();
    }

    /** 注册内置评估器 2/11：单用户有效角色数基数评估器。 */
    @Bean
    public ConstraintEvaluator userRoleCountEvaluator() {
        return new UserRoleConstraintEvaluators.UserRoleCountEvaluator();
    }

    /** 注册内置评估器 3/11：单会话激活直接角色数动态基数评估器。 */
    @Bean
    public ConstraintEvaluator sessionRoleCountEvaluator() {
        return new UserRoleConstraintEvaluators.SessionRoleCountEvaluator();
    }

    /** 注册内置评估器 4/11：静态职责分离（SSD）评估器。 */
    @Bean
    public ConstraintEvaluator ssdMutualExclusionEvaluator() {
        return new UserRoleConstraintEvaluators.SsdMutualExclusionEvaluator();
    }

    /** 注册内置评估器 5/11：动态职责分离（DSD）评估器。 */
    @Bean
    public ConstraintEvaluator dsdMutualExclusionEvaluator() {
        return new UserRoleConstraintEvaluators.DsdMutualExclusionEvaluator();
    }

    /** 注册内置评估器 6/11：静态角色共现（STATIC_CO）评估器。 */
    @Bean
    public ConstraintEvaluator staticCoOccurrenceEvaluator() {
        return new UserRoleConstraintEvaluators.StaticCoOccurrenceEvaluator();
    }

    /** 注册内置评估器 7/11：动态会话角色共现（DYNAMIC_CO）评估器。 */
    @Bean
    public ConstraintEvaluator dynamicCoOccurrenceEvaluator() {
        return new UserRoleConstraintEvaluators.DynamicCoOccurrenceEvaluator();
    }

    /** 注册内置评估器 8/11：单角色系统有效权限数基数评估器。 */
    @Bean
    public ConstraintEvaluator rolePermissionCountEvaluator() {
        return new RolePermissionConstraintEvaluators.RolePermissionCountEvaluator();
    }

    /** 注册内置评估器 9/11：指定权限授予角色数基数评估器。 */
    @Bean
    public ConstraintEvaluator permissionRoleCountEvaluator() {
        return new RolePermissionConstraintEvaluators.PermissionRoleCountEvaluator();
    }

    /** 注册内置评估器 10/11：角色-权限互斥（UI_MUTUAL_EXCLUSION）评估器。 */
    @Bean
    public ConstraintEvaluator uiMutualExclusionEvaluator() {
        return new RolePermissionConstraintEvaluators.UiMutualExclusionEvaluator();
    }

    /** 注册内置评估器 11/11：角色-权限共现（UI_CO_OCCURRENCE）评估器。 */
    @Bean
    public ConstraintEvaluator uiCoOccurrenceEvaluator() {
        return new RolePermissionConstraintEvaluators.UiCoOccurrenceEvaluator();
    }

    /**
     * 收集容器中全部内置与扩展 {@link ConstraintEvaluator} 构建多态约束评估引擎。
     *
     * <p>GRASP：多态（Polymorphism）与保护变化（Protected Variations）。
     *
     * @param evaluators 容器发现的全部约束评估策略
     * @return 多态约束评估注册表（实现 {@link ConstraintRuleEngine}）
     */
    @Bean
    public ConstraintEvaluatorRegistry constraintRuleEngine(List<ConstraintEvaluator> evaluators) {
        return new ConstraintEvaluatorRegistry(evaluators);
    }

    /**
     * 注册操作者根部门资格、内置角色保护与授权委派上界纯领域策略。
     *
     * @return 授权委派上界纯领域策略
     */
    @Bean
    public OperatorPrivilegeCeilingPolicy operatorPrivilegeCeilingPolicy() {
        return new OperatorPrivilegeCeilingPolicy();
    }

    /**
     * 注册全局静态用户-角色约束与多系统角色-权限约束纯领域合规策略。
     *
     * @param constraintRuleEngine 约束评估引擎契约
     * @return 静态约束合规裁决策略
     */
    @Bean
    public StaticConstraintCompliancePolicy staticConstraintCompliancePolicy(
            ConstraintRuleEngine constraintRuleEngine) {
        return new StaticConstraintCompliancePolicy(constraintRuleEngine);
    }

    /**
     * 注册根部门可操作超级管理员底线保护纯领域策略。
     *
     * @param constraintRuleEngine 约束评估引擎契约
     * @return 超管底线纯领域策略
     */
    @Bean
    public OperableSuperAdminPolicy operableSuperAdminPolicy(
            ConstraintRuleEngine constraintRuleEngine) {
        return new OperableSuperAdminPolicy(constraintRuleEngine);
    }

    /**
     * 注册单会话动态约束评估与有效权限推导纯领域策略（供 MVC 与 WebFlux 双平面复用）。
     *
     * @param constraintRuleEngine 约束评估引擎契约
     * @return 会话授权推导纯领域策略
     */
    @Bean
    public SessionAuthorizationPolicy sessionAuthorizationPolicy(
            ConstraintRuleEngine constraintRuleEngine) {
        return new SessionAuthorizationPolicy(constraintRuleEngine);
    }

    /**
     * 注册无状态鉴权模拟检查与五步决策路径解释纯领域策略（供三套 MVC 范式与 FullPower WebFlux 平面共同复用）。
     *
     * @param constraintRuleEngine 约束评估引擎契约
     * @return 鉴权模拟与决策路径解释纯领域策略
     */
    @Bean
    public AuthorizationSimulationPolicy authorizationSimulationPolicy(
            ConstraintRuleEngine constraintRuleEngine) {
        return new AuthorizationSimulationPolicy(constraintRuleEngine);
    }

    /**
     * 向基础设施安全过滤器与 MongoDB 运行日志切面提供业务错误码到 HTTP 状态码的函数式解析器，避免基础设施包反向导入 {@code api} 包。
     *
     * @return 错误码到 HTTP 状态码的纯函数
     */
    @Bean
    public ToIntFunction<BusinessErrorCode> businessErrorHttpStatusResolver() {
        return HttpErrorStatusMapper::toHttpStatusCode;
    }
}
