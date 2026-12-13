package com.xmu.rbac3.infrastructure.persistence.adapter.fullpower;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAuthorizationSimulationPort;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;

/**
 * {@code fullpower} 范式单一职责持久化适配器：实现 {@link FullPowerAuthorizationSimulationPort}（零约束引擎、零领域策略依赖）。
 */
public class JpaFullPowerAuthorizationSimulationAdapter implements FullPowerAuthorizationSimulationPort {

    private final RbacSnapshotPersistenceLoader snapshotLoader;

    /**
     * 装配纯粹的关系库数据快照加载器。
     *
     * <p>职责：仅负责向满血模拟对象提供经三表 HMAC 验签且版本一致的数据快照。
     * <p>GRASP：纯虚构（Pure Fabrication）与保护变化（Protected Variations）。
     *
     * @param snapshotLoader 关系库数据快照加载器
     */
    public JpaFullPowerAuthorizationSimulationAdapter(RbacSnapshotPersistenceLoader snapshotLoader) {
        this.snapshotLoader = snapshotLoader;
    }

    /**
     * 读取版本一致且三表验签通过的模拟鉴权快照。
     *
     * @param systemCode 目标业务系统唯一编码
     * @param userId     被查用户主键 ID
     * @param sessionId  可选参考会话主键 ID
     * @return 一致性模拟鉴权输入快照
     */
    @Override
    public AuthorizationSimulationInputSnapshot loadConsistentSimulationSnapshot(
            String systemCode,
            long userId,
            Long sessionId) {
        return snapshotLoader.loadConsistentSimulationSnapshot(systemCode, userId, sessionId);
    }
}
