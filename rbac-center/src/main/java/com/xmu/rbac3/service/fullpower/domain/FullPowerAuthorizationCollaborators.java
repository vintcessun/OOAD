package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import java.util.Objects;

/**
 * 注入满血模拟鉴权对象 {@link FullPowerSimulatedSubject} 的窄协作者集合（标记为 {@code transient}，严禁携带线程级 {@code CurrentOperatorProvider}）。
 *
 * @param simulationPort   一致性模拟快照读取窄端口
 * @param simulationPolicy 纯内存五步模拟推导策略
 */
public record FullPowerAuthorizationCollaborators(
        FullPowerAuthorizationSimulationPort simulationPort,
        AuthorizationSimulationPolicy simulationPolicy
) {
    /**
     * 校验满血模拟鉴权窄协作者均非空。
     */
    public FullPowerAuthorizationCollaborators {
        Objects.requireNonNull(simulationPort, "simulationPort must not be null");
        Objects.requireNonNull(simulationPolicy, "simulationPolicy must not be null");
    }
}
