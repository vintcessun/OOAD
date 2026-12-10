package com.xmu.rbac3.service.port.security;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * 会话一致性授权快照解析与跨系统委派上界计算端口（解耦持久化原始数据读取与动态会话策略推导）。
 */
public interface SessionAuthzSnapshotPort {

    /**
     * 读取或权威推导指定会话在目标受众系统的一致性授权快照（优先命中作用域版本化缓存，未命中则加载验签输入并经领域策略计算回填）。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众系统唯一编码
     * @return 当前会话的一致性授权快照
     */
    CachedSessionAuthzSnapshot loadOrComputeSessionSnapshot(long sessionId, String expectedSystemCode);

    /**
     * 计算指定会话有效角色闭包在全部启用业务系统所覆盖的有效 UI 资源上界映射（{@code systemCode -> Set<uiResourceId>}）。
     *
     * @param sessionEffectiveRoleIds 当前会话有效角色闭包 ID 集合
     * @return 各系统的最大可委派 UI 资源 ID 上界映射
     */
    Map<String, Set<Long>> computeCeilingUiIdsAcrossSystems(Collection<Long> sessionEffectiveRoleIds);
}
