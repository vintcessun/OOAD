package com.xmu.rbac3.service.fullpower.reactive;

import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} WebFlux 响应式平面加载或推导满血用户会话对象的只读会话快照端口。
 *
 * <p>设立该窄端口使 {@link FullPowerReactiveQueryService} 完全不依赖 {@code com.xmu.rbac3.infrastructure.security}，
 * 严格保持 {@code service.fullpower..} 对 {@code infrastructure..} 的零反向依赖。
 */
public interface FullPowerReactiveSessionPort {

    /**
     * 非阻塞加载或经纯领域策略推导当前满血用户会话对象（优先命中 Reactive Redis 作用域版本化缓存）。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众业务系统编码
     * @return 单元素满血用户会话领域对象流
     */
    Mono<FullPowerUserSession> loadFullPowerSessionReactive(long sessionId, String expectedSystemCode);
}
