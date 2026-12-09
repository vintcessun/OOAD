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
 *   <li>外部接入端 {@code /auth/*}：返回顶层无包裹 JSON 与 {@code {"code": "...", "message": "..."}}，字节级对齐 {@code course-project-mgt}。</li>
 * </ul>
 */
@RestControllerAdvice
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ApiResponsesAndExceptionAdvice {

    public record AdminEnvelope<T>(T data, String traceId) {
        public static <T> AdminEnvelope<T> of(T data) {
            return new AdminEnvelope<>(data, MDC.get("traceId"));
        }
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Object> handleBusinessException(BusinessException ex, HttpServletRequest req) {
        return buildErrorResponse(req, ex.httpStatus(), ex.errorCode().name(), ex.getMessage(), ex.details());
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<Object> handleOptimisticLock(ObjectOptimisticLockingFailureException ex, HttpServletRequest req) {
        return buildErrorResponse(req, 409, BusinessErrorCode.VERSION_CONFLICT.name(), "数据已被其他请求并发更新，请刷新重试", Map.of());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Object> handleMissingHeader(MissingRequestHeaderException ex, HttpServletRequest req) {
        if ("If-Match".equalsIgnoreCase(ex.getHeaderName())) {
            return buildErrorResponse(req, 412, BusinessErrorCode.PRECONDITION_FAILED.name(), "缺少 If-Match 请求头", Map.of());
        }
        return buildErrorResponse(req, 400, BusinessErrorCode.INVALID_ARGUMENT.name(), ex.getMessage(), Map.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Object> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest req) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .findFirst()
                .orElse("请求参数校验不通过");
        return buildErrorResponse(req, 400, BusinessErrorCode.INVALID_ARGUMENT.name(), msg, Map.of());
    }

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
