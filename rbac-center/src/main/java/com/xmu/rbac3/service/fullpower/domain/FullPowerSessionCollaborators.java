package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import java.util.Objects;

/**
 * 专供满血用户会话对象（{@link FullPowerUserSession}）在需要持久化或令牌解析时挂载的窄协作者集合。
 *
 * <p>设计边界：不携带口令加密端口、账号写端口或组织目录查询端口，确保所有注入项均为会话真实所需的有效协作者。
 */
public record FullPowerSessionCollaborators(
        FullPowerSessionPersistencePort persistencePort,
        JwtTokenPort jwtTokenPort,
        ConstraintEvaluatorRegistry constraintEvaluatorRegistry
) {
    /**
     * 校验满血会话对象所需的三项窄协作端口均非空。
     */
    public FullPowerSessionCollaborators {
        Objects.requireNonNull(persistencePort, "persistencePort must not be null");
        Objects.requireNonNull(jwtTokenPort, "jwtTokenPort must not be null");
        Objects.requireNonNull(constraintEvaluatorRegistry, "constraintEvaluatorRegistry must not be null");
    }
}
