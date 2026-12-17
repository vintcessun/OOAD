package com.xmu.rbac3.service.fullpower.reactive;

import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.security.OperatorContext;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} WebFlux 响应式平面加载或推导满血用户会话对象的只读会话快照端口。
 *
 * <p>设立该窄端口使 {@link FullPowerReactiveQueryService} 完全不依赖 {@code com.xmu.rbac3.infrastructure.security}
 * 及 {@code org.springframework.security.core.context.ReactiveSecurityContextHolder}，
 * 严格保持 {@code service.fullpower..} 对安全框架与基础设施层的零反向依赖。
 */
public interface FullPowerReactiveSessionPort {

    /**
     * 非阻塞获取当前响应式请求已认证并缓存的满血用户会话对象（同一请求内直接复用认证阶段装载的会话快照，零重复查库/查缓存）。
     *
     * @return 当前请求关联的单元素满血用户会话领域对象流
     */
    Mono<FullPowerUserSession> currentAuthenticatedSessionReactive();

    /**
     * 非阻塞提取当前响应式请求已认证的操作者上下文，未登录时发出 {@code UNAUTHENTICATED} 异常信号。
     *
     * @return 当前已认证操作者上下文单元素流
     */
    Mono<OperatorContext> requireCurrentOperatorReactive();

    /**
     * 非阻塞加载或经纯领域策略推导指定会话主键的满血用户会话对象（优先命中 Reactive Redis 作用域版本化缓存）。
     *
     * @param sessionId          会话主键 ID
     * @param expectedSystemCode 令牌受众业务系统编码
     * @return 单元素满血用户会话领域对象流
     */
    Mono<FullPowerUserSession> loadFullPowerSessionReactive(long sessionId, String expectedSystemCode);
}
