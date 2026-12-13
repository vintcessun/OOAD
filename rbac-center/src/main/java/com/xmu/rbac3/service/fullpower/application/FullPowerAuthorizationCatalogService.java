package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerAuthorizationCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAuthorizationSimulationPort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSimulatedSubject;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;

/**
 * {@code fullpower} 满血模型鉴权模拟目录服务（Creator）：构造并挂载窄协作者至 {@link FullPowerSimulatedSubject}。
 */
public class FullPowerAuthorizationCatalogService {

    private final FullPowerAuthorizationCollaborators collaborators;

    /**
     * 装配满血模拟鉴权窄持久化端口与纯领域模拟策略。
     *
     * <p>职责：统一创建并绑定 {@link FullPowerAuthorizationCollaborators}，供薄应用服务获取已装配好的满血模拟对象。
     * <p>GRASP：创建者（Creator）与低耦合（Low Coupling）。
     *
     * @param simulationPort   满血模拟快照读取窄端口
     * @param simulationPolicy 纯领域模拟鉴权策略
     */
    public FullPowerAuthorizationCatalogService(
            FullPowerAuthorizationSimulationPort simulationPort,
            AuthorizationSimulationPolicy simulationPolicy) {
        this.collaborators = new FullPowerAuthorizationCollaborators(simulationPort, simulationPolicy);
    }

    /**
     * 为目标系统与被查用户实例化挂载好窄协作者的满血模拟主体对象。
     *
     * @param systemCode   目标业务系统唯一编码
     * @param targetUserId 被查用户主键 ID
     * @return 已挂载窄协作者的满血模拟主体对象
     */
    public FullPowerSimulatedSubject openSimulatedSubject(String systemCode, long targetUserId) {
        return new FullPowerSimulatedSubject(systemCode, targetUserId, collaborators);
    }

    /**
     * 为从缓存或序列化恢复的 {@link FullPowerSimulatedSubject} 重新挂载窄协作者。
     *
     * @param detached 脱钩的满血模拟主体对象
     * @return 重新挂载协作者后的满血对象
     */
    public FullPowerSimulatedSubject reattach(FullPowerSimulatedSubject detached) {
        return detached.reattachCollaborators(collaborators);
    }
}
