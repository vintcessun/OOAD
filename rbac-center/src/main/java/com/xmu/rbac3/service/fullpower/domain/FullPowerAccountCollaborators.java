package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import java.util.Objects;

/**
 * 专供满血用户账号对象（{@link FullPowerUserAccount}）挂载的高内聚窄协作者集合（不作为业务字段序列化）。
 *
 * <p>设计收敛说明（落实审查项 P2 #7）：账号对象收敛为专职负责账号状态准入、5 次失败锁定与口令世代演进，
 * 不再跨聚合持有 {@code JwtTokenPort} 或动态会话约束引擎，消除满血账号对象的跨边界膨胀。
 */
public record FullPowerAccountCollaborators(
        FullPowerAccountPersistencePort persistencePort,
        PasswordCryptoPort passwordCryptoPort
) {
    /**
     * 校验满血账号对象所需的两项核心协作端口均非空。
     */
    public FullPowerAccountCollaborators {
        Objects.requireNonNull(persistencePort, "persistencePort must not be null");
        Objects.requireNonNull(passwordCryptoPort, "passwordCryptoPort must not be null");
    }
}
