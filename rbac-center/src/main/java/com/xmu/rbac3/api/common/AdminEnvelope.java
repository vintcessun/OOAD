package com.xmu.rbac3.api.common;

import org.slf4j.MDC;

/**
 * 权限中心内部管理端 {@code /api/v1/*} 标准成功响应信封。
 *
 * @param data    业务数据负载
 * @param traceId 请求全链路追踪号
 * @param <T>     业务数据类型
 */
public record AdminEnvelope<T>(T data, String traceId) {

    /**
     * 将业务返回值与当前请求 MDC 中的 {@code traceId} 封装为管理端统一响应信封。
     *
     * <p>职责：自动附加请求全链路追踪号，供前端与 MongoDB 运维日志双向排障关联。
     * <p>GRASP：信息专家（Information Expert）。在 HTTP 传输边界读取当前请求线程追踪上下文并组装标准协议信封。
     *
     * @param data 业务数据负载
     * @param <T>  业务数据类型
     * @return 携带 {@code traceId} 的响应信封
     */
    public static <T> AdminEnvelope<T> of(T data) {
        return new AdminEnvelope<>(data, MDC.get("traceId"));
    }
}
