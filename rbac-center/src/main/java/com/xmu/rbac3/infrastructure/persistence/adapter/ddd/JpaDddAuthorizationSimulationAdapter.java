package com.xmu.rbac3.infrastructure.persistence.adapter.ddd;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.service.ddd.domain.AuthorizationSimulationAggregate;
import com.xmu.rbac3.service.ddd.domain.DddAuthorizationSimulationRepository;

/**
 * DDD 范式单一职责持久化适配器：实现 {@link DddAuthorizationSimulationRepository}（零约束引擎、零领域策略依赖）。
 */
public class JpaDddAuthorizationSimulationAdapter implements DddAuthorizationSimulationRepository {

    private final RbacSnapshotPersistenceLoader snapshotLoader;

    /**
     * 装配纯粹的关系库数据快照加载器。
     *
     * <p>职责：仅负责将经三表 HMAC 验签的一致性数据快照还原为 DDD 领域聚合 {@link AuthorizationSimulationAggregate}。
     * <p>GRASP：纯虚构（Pure Fabrication）与保护变化（Protected Variations）。
     *
     * @param snapshotLoader 关系库数据快照加载器
     */
    public JpaDddAuthorizationSimulationAdapter(RbacSnapshotPersistenceLoader snapshotLoader) {
        this.snapshotLoader = snapshotLoader;
    }

    /**
     * 读取版本一致快照并组装为 {@link AuthorizationSimulationAggregate}。
     *
     * @param systemCode 目标业务系统唯一编码
     * @param userId     被查用户主键 ID
     * @param sessionId  可选参考会话主键 ID
     * @return 一致性鉴权模拟领域聚合
     */
    @Override
    public AuthorizationSimulationAggregate loadConsistentAggregate(String systemCode, long userId, Long sessionId) {
        return new AuthorizationSimulationAggregate(
                snapshotLoader.loadConsistentSimulationSnapshot(systemCode, userId, sessionId));
    }
}
