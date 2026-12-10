package com.xmu.rbac3.service.port.error;

import java.util.Map;

/**
 * 统一业务异常，携带稳定 {@link BusinessErrorCode}、中文可读消息与结构化诊断详情（零 HTTP 状态码耦合）。
 */
public class BusinessException extends RuntimeException {

    private final BusinessErrorCode errorCode;
    private final Map<String, Object> details;

    /**
     * 创建不含附加详情字段的标准业务异常。
     *
     * <p>职责：封装稳定业务错误码与面向用户的中文消息。
     * <p>GRASP：信息专家（Information Expert）。异常自身聚合领域错误码与业务消息，供上层传输协议适配器按各自协议规范渲染响应。
     *
     * @param errorCode 业务错误码
     * @param message   中文错误消息
     */
    public BusinessException(BusinessErrorCode errorCode, String message) {
        this(errorCode, message, Map.of());
    }

    /**
     * 创建携带结构化诊断上下文的业务异常。
     *
     * <p>职责：在违规发生处即时捕获冲突规则编码、角色 ID 或当前版本标签等最小必要上下文。
     * <p>GRASP：信息专家（Information Expert）。避免外层协议转换器反向猜测业务失败原因。
     *
     * @param errorCode 业务错误码
     * @param message   中文错误消息
     * @param details   不可变结构化详情映射
     */
    public BusinessException(BusinessErrorCode errorCode, String message, Map<String, Object> details) {
        super(message);
        this.errorCode = errorCode;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    /**
     * 返回稳定业务错误码（只读访问器，遵循本类边界转换职责）。
     *
     * @return 业务错误码
     */
    public BusinessErrorCode errorCode() {
        return errorCode;
    }

    /**
     * 返回不可变结构化错误详情（只读访问器，确保外部无法篡改异常上下文）。
     *
     * @return 不可变错误详情映射
     */
    public Map<String, Object> details() {
        return details;
    }
}
