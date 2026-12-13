package com.xmu.rbac3.service.ddd.domain;

/**
 * DDD 专属领域窄仓储接口：加载版本一致且经三表 HMAC 验签的 {@link AuthorizationSimulationAggregate}（零 {@code *UseCase} 耦合）。
 */
public interface DddAuthorizationSimulationRepository {

    /**
     * 加载指定业务系统与被模拟用户的一致性鉴权模拟聚合（并发变更时最多重试 3 次，失败返回 {@code 503}）。
     *
     * @param systemCode 目标业务系统唯一编码
     * @param userId     被查用户主键 ID
     * @param sessionId  可选参考会话主键 ID
     * @return 一致性鉴权模拟领域聚合
     */
    AuthorizationSimulationAggregate loadConsistentAggregate(String systemCode, long userId, Long sessionId);
}
