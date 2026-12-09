package com.xmu.rbac3.api.common;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 共享 MVC 统一响应信封与内外双层异常转换器。
 *
 * <ul>
 *   <li>内部管理端 {@code /api/v1/*}：返回 {@code {"data": ..., "traceId": "..."}} 与 {@code {"error": {...}, "traceId": "..."}}；</li>
 *   <li>外部接入端 {@code /auth/*}：返回顶层无包裹 JSON 与 {@code {"code": "...", "message": "..."}}，字节级对齐上游客户端契约。</li>
 * </ul>
 */
@RestControllerAdvice
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ApiResponsesAndExceptionAdvice {

    /**
     * 构造全局 REST 异常转换增强器。
     *
     * <p>职责：初始化无状态 MVC 异常翻译器。
     * <p>GRASP：保护变化（Protected Variations）。将领域业务异常与框架绑定异常统一翻译为稳定的 HTTP JSON 协议报文。
     */
    public ApiResponsesAndExceptionAdvice() {
    }

    /**
     * 权限中心管理端 {@code /api/v1/*} 标准成功响应信封。
     */
    public record AdminEnvelope<T>(T data, String traceId) {

        /**
         * 将业务返回值与当前请求 MDC 中的 {@code traceId} 封装为管理端统一响应信封。
         *
         * <p>职责：自动附加请求全链路追踪号，供前端与运维日志双向排障关联。
         *
         * @param data 业务数据负载
         * @param <T>  业务数据类型
         * @return 携带 {@code traceId} 的响应信封
         */
        public static <T> AdminEnvelope<T> of(T data) {
            return new AdminEnvelope<>(data, MDC.get("traceId"));
        }
    }

    /**
     * 将三范式抛出的统一领域业务异常 {@link BusinessException} 转换为对应的 HTTP 状态码与错误报文。
     *
     * <p>职责：按请求 URI 前缀自动选择管理端 {@code error + traceId} 信封或外部端扁平 {@code {code, message}} 结构。
     * <p>GRASP：多态（Polymorphism）与保护变化（Protected Variations）。隔离业务错误表达与 HTTP 传输序列化格式。
     *
     * @param ex  捕获的业务异常
     * @param req 当前 HTTP 请求
     * @return 标准错误响应实体
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Object> handleBusinessException(BusinessException ex, HttpServletRequest req) {
        return buildErrorResponse(req, ex.httpStatus(), ex.errorCode().name(), ex.getMessage(), ex.details());
    }

    /**
     * 将 ORM 乐观锁并发冲突异常统一转换为 {@code 409 VERSION_CONFLICT} 响应。
     *
     * <p>职责：防止底层 Hibernate/Spring ORM 乐观锁异常泄漏为 500 内部错误。
     * <p>GRASP：保护变化（Protected Variations）。向前端屏蔽底层持久化框架异常类型。
     *
     * @param ex  ORM 乐观锁失败异常
     * @param req 当前 HTTP 请求
     * @return 409 版本冲突错误响应
     */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<Object> handleOptimisticLock(ObjectOptimisticLockingFailureException ex, HttpServletRequest req) {
        return buildErrorResponse(req, 409, BusinessErrorCode.VERSION_CONFLICT.name(), "数据已被其他请求并发更新，请刷新重试", Map.of());
    }

    /**
     * 处理缺失必填 HTTP 请求头异常（如缺失 {@code If-Match} 返回 {@code 412 PRECONDITION_FAILED}，其余返回 {@code 400}）。
     *
     * <p>职责：确保并发受控写接口缺失前置条件头时返回符合 HTTP 规范的 412 状态码。
     *
     * @param ex  缺失请求头异常
     * @param req 当前 HTTP 请求
     * @return 412 或 400 错误响应
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Object> handleMissingHeader(MissingRequestHeaderException ex, HttpServletRequest req) {
        if ("If-Match".equalsIgnoreCase(ex.getHeaderName())) {
            return buildErrorResponse(req, 412, BusinessErrorCode.PRECONDITION_FAILED.name(), "缺少 If-Match 请求头", Map.of());
        }
        return buildErrorResponse(req, 400, BusinessErrorCode.INVALID_ARGUMENT.name(), ex.getMessage(), Map.of());
    }

    /**
     * 将 Bean Validation（{@code @Valid}）请求体参数校验失败异常转换为 {@code 400 INVALID_ARGUMENT} 响应。
     *
     * <p>职责：提取首个违规字段及原因提示，以友好文本返回调用方。
     *
     * @param ex  参数校验失败异常
     * @param req 当前 HTTP 请求
     * @return 400 参数非法错误响应
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Object> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest req) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .findFirst()
                .orElse("请求参数校验不通过");
        return buildErrorResponse(req, 400, BusinessErrorCode.INVALID_ARGUMENT.name(), msg, Map.of());
    }

    /**
     * 按请求路径前缀（管理端 {@code /api/v1/*} 与外部接入端 {@code /auth/*}）构造统一错误响应体。
     *
     * <p>职责：集中收口两套对外错误 JSON 契约拼装逻辑。
     *
     * @param req     当前 HTTP 请求
     * @param status  HTTP 状态码
     * @param code    业务错误码字符串
     * @param message 中文错误描述
     * @param details 可选的规则编码/当前 ETag 等诊断详情
     * @return 拼装完毕的 HTTP 响应实体
     */
    private static ResponseEntity<Object> buildErrorResponse(
            HttpServletRequest req, int status, String code, String message, Map<String, Object> details) {
        String uri = req.getRequestURI();
        if (uri != null && uri.startsWith("/api/v1/")) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("code", code);
            err.put("message", message);
            err.put("status", status);
            if (details != null && !details.isEmpty()) {
                err.put("details", details);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", err);
            body.put("traceId", MDC.get("traceId"));
            return ResponseEntity.status(HttpStatus.valueOf(status)).body(body);
        }
        return ResponseEntity.status(HttpStatus.valueOf(status))
                .body(Map.of("code", code, "message", message));
    }
}
