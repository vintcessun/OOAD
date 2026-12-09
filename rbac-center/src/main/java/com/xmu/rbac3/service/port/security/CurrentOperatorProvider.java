package com.xmu.rbac3.service.port.security;

/**
 * 当前已认证操作者上下文读取端口（Provider Port）。
 *
 * <p>在 Servlet MVC 链路中从 {@code SecurityContextHolder} 提取已验签的 {@link OperatorContext}；
 * FullPower 领域对象通过本接口在行为执行瞬间动态获取调用者身份，绝不在 Redis 缓存对象中固化单次请求身份。
 */
public interface CurrentOperatorProvider {

    /**
     * 责任：获取当前请求已认证的操作者上下文；未认证时抛出 {@code 401 UNAUTHENTICATED}。
     *
     * <p>GRASP：间接（Indirection）。隔离业务/领域层与 Spring Security {@code SecurityContextHolder} 静态耦合。
     */
    OperatorContext requireCurrentOperator();

    /**
     * 责任：若当前存在已认证操作者则返回，匿名公开请求（如登录）返回 {@code null}。
     *
     * <p>GRASP：间接（Indirection）。供审计与日志切面安全读取可选身份。
     */
    OperatorContext currentOperatorOrNull();
}
