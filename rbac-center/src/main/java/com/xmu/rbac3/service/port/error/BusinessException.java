package com.xmu.rbac3.service.port.error;

import java.util.Map;

/**
 * 统一业务异常，携带稳定 {@link BusinessErrorCode}、中文可读消息与结构化诊断详情。
 */
public class BusinessException extends RuntimeException {

    private final BusinessErrorCode errorCode;
    private final Map<String, Object> details;

    /**
     * 责任：创建不含附加详情字段的标准业务异常。
     *
     * <p>GRASP：信息专家（Information Expert）。异常自身聚合错误码与业务消息，供 MVC {@code @RestControllerAdvice}
     * 与 WebFlux {@code ErrorWebExceptionHandler} 按统一规则渲染内外双层错误 JSON。
     */
    public BusinessException(BusinessErrorCode errorCode, String message) {
        this(errorCode, message, Map.of());
    }

    /**
     * 责任：创建携带结构化诊断上下文的业务异常。
     *
     * <p>GRASP：信息专家（Information Expert）。在违规发生处即时捕获冲突规则编码、角色 ID 等最小必要上下文，
     * 避免上层异常处理器反向猜测失败原因。
     */
    public BusinessException(BusinessErrorCode errorCode, String message, Map<String, Object> details) {
        super(message);
        this.errorCode = errorCode;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    /**
     * 责任：返回稳定业务错误码。
     *
     * <p>只读访问器，遵循本类边界转换职责。
     */
    public BusinessErrorCode errorCode() {
        return errorCode;
    }

    /**
     * 责任：返回对应 HTTP 状态码。
     *
     * <p>只读委托访问器，遵循本类边界转换职责。
     */
    public int httpStatus() {
        return errorCode.httpStatus();
    }

    /**
     * 责任：返回不可变结构化错误详情。
     *
     * <p>只读访问器，确保外部无法篡改异常上下文。
     */
    public Map<String, Object> details() {
        return details;
    }
}
