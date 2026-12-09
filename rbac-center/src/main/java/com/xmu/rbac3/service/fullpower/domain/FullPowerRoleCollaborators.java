package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import java.util.Objects;

/**
 * 面向满血角色、满血角色继承图与满血约束规则对象按职责收拢的协作依赖集合（不含请求态数据，可安全 {@code reattach}）。
 */
public record FullPowerRoleCollaborators(
        FullPowerRolePersistencePort persistencePort,
        FullPowerComplianceGateway complianceGateway,
        CurrentOperatorProvider operatorProvider
) {
    /**
     * 校验满血角色与约束领域对象的三项核心协作端口均非空。
     */
    public FullPowerRoleCollaborators {
        Objects.requireNonNull(persistencePort, "persistencePort required");
        Objects.requireNonNull(complianceGateway, "complianceGateway required");
        Objects.requireNonNull(operatorProvider, "operatorProvider required");
    }
}
