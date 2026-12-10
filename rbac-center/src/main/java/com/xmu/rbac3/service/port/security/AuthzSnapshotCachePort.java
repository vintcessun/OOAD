package com.xmu.rbac3.service.port.security;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import reactor.core.publisher.Mono;

/**
 * 作用域版本化会话授权快照缓存出站端口（供 MVC 同步链路与 FullPower WebFlux 响应式链路共用同一套缓存键协议）。
 */
public interface AuthzSnapshotCachePort {

    /**
     * 根据当前会话激活直接角色的 {@code (roleId -> closureVersion)} 映射构造确定性作用域缓存键。
     *
     * <p>职责：将排序后的闭包版本指纹拼入键名，使无关角色的 {@code closureVersion} 变化绝不波及本会话缓存命中（落实 {@code NFR-03}）。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param systemCode                     受众业务系统编码
     * @param sessionId                      会话主键 ID
     * @param tokenVersion                   用户当前令牌世代号
     * @param sessionVersion                 会话乐观锁版本号
     * @param systemGrantVersion             系统级授权版本号
     * @param activeDirectRoleClosureVersions 已激活直接角色与其闭包版本的映射
     * @return 确定性作用域版本化缓存键
     */
    static String buildScopedKey(
            String systemCode,
            long sessionId,
            long tokenVersion,
            long sessionVersion,
            long systemGrantVersion,
            Map<Long, Long> activeDirectRoleClosureVersions) {
        String digest;
        if (activeDirectRoleClosureVersions == null || activeDirectRoleClosureVersions.isEmpty()) {
            digest = "empty";
        } else {
            digest = new TreeMap<>(activeDirectRoleClosureVersions).entrySet().stream()
                    .map(e -> e.getKey() + "_" + e.getValue())
                    .collect(Collectors.joining("-"));
        }
        return "rbac:authz:v2:" + systemCode
                + ":" + sessionId
                + ":" + tokenVersion
                + ":" + sessionVersion
                + ":" + systemGrantVersion
                + ":" + digest;
    }

    /**
     * 在 Servlet 同步链路中读取指定作用域版本的权限快照，未命中或缓存降级时返回 {@link Optional#empty()}。
     *
     * @param scopedKey 作用域缓存键
     * @return 命中的会话授权快照（可选）
     */
    Optional<CachedSessionAuthzSnapshot> getSync(String scopedKey);

    /**
     * 在 Servlet 同步链路中写入作用域版本权限快照。
     *
     * @param scopedKey 作用域缓存键
     * @param snapshot  不可变会话授权快照
     */
    void putSync(String scopedKey, CachedSessionAuthzSnapshot snapshot);

    /**
     * 在 WebFlux 响应式链路中非阻塞读取作用域版本权限快照，未命中或降级时返回 {@link Mono#empty()}。
     *
     * @param scopedKey 作用域缓存键
     * @return 单元素会话授权快照流
     */
    Mono<CachedSessionAuthzSnapshot> getReactive(String scopedKey);

    /**
     * 在 WebFlux 响应式链路中非阻塞写入作用域版本权限快照。
     *
     * @param scopedKey 作用域缓存键
     * @param snapshot  不可变会话授权快照
     * @return 写入完成信号
     */
    Mono<Void> putReactive(String scopedKey, CachedSessionAuthzSnapshot snapshot);
}
