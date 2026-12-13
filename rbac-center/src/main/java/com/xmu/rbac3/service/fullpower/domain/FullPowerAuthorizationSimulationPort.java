package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;

/**
 * {@code fullpower} 满血模型专属窄端口：为模拟鉴权对象提供版本一致且经三表 HMAC 验签的快照读取能力（零 {@code *UseCase} DTO 依赖）。
 */
public interface FullPowerAuthorizationSimulationPort {

    /**
     * 读取指定系统与被查用户的一致性模拟鉴权快照（并发变更最多重试 3 次，失败返回 {@code 503}）。
     *
     * @param systemCode 目标业务系统唯一编码
     * @param userId     被查用户主键 ID
     * @param sessionId  可选参考会话主键 ID
     * @return 一致性模拟鉴权输入快照
     */
    AuthorizationSimulationInputSnapshot loadConsistentSimulationSnapshot(
            String systemCode,
            long userId,
            Long sessionId);
}
