package com.xmu.rbac3.service.fullpower.domain;

import java.util.Objects;

/**
 * 面向满血角色、满血角色继承图与满血约束规则对象按职责收拢的无请求态协作依赖集合（可安全 {@code reattach}）。
 *
 * <p>设计整改说明（落实审查项 P2 #8）：彻底移除 {@code CurrentOperatorProvider} 线程上下文隐式依赖，
 * 当前操作者 {@code OperatorContext} 一律由外层方法参数显式传入，使满血领域方法完全显式、纯单测无隐式线程依赖。
 */
public record FullPowerRoleCollaborators(
        FullPowerRolePersistencePort persistencePort,
        FullPowerComplianceGateway complianceGateway
) {
    /**
     * 校验满血角色与约束领域对象的两项无状态协作端口均非空。
     */
    public FullPowerRoleCollaborators {
        Objects.requireNonNull(persistencePort, "persistencePort required");
        Objects.requireNonNull(complianceGateway, "complianceGateway required");
    }
}
