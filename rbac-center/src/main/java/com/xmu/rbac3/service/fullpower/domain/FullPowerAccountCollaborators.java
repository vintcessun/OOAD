package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import java.util.Objects;

/**
 * 专供满血用户账号对象（{@link FullPowerUserAccount}）挂载的窄协作者集合（不作为业务字段序列化）。
 */
public record FullPowerAccountCollaborators(
        FullPowerAccountPersistencePort persistencePort,
        PasswordCryptoPort passwordCryptoPort,
        JwtTokenPort jwtTokenPort,
        ConstraintEvaluatorRegistry constraintEvaluatorRegistry
) {
    /**
     * 校验满血账号对象所需的四项协作端口均非空。
     */
    public FullPowerAccountCollaborators {
        Objects.requireNonNull(persistencePort, "persistencePort must not be null");
        Objects.requireNonNull(passwordCryptoPort, "passwordCryptoPort must not be null");
        Objects.requireNonNull(jwtTokenPort, "jwtTokenPort must not be null");
        Objects.requireNonNull(constraintEvaluatorRegistry, "constraintEvaluatorRegistry must not be null");
    }
}
