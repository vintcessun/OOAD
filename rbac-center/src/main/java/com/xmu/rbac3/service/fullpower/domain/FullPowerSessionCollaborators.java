package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import java.util.Objects;

/**
 * 专供满血用户会话对象（{@link FullPowerUserSession}）在需要持久化或令牌解析时挂载的窄协作者集合（仅依赖纯契约接口）。
 */
public record FullPowerSessionCollaborators(
        FullPowerSessionPersistencePort persistencePort,
        JwtTokenPort jwtTokenPort,
        ConstraintRuleEngine constraintRuleEngine
) {
    /**
     * 校验满血会话对象所需的三项窄协作契约端口均非空。
     */
    public FullPowerSessionCollaborators {
        Objects.requireNonNull(persistencePort, "persistencePort must not be null");
        Objects.requireNonNull(jwtTokenPort, "jwtTokenPort must not be null");
        Objects.requireNonNull(constraintRuleEngine, "constraintRuleEngine must not be null");
    }
}
