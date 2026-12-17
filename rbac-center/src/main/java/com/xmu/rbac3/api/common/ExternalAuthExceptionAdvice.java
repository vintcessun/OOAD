package com.xmu.rbac3.api.common;

import com.xmu.rbac3.api.auth.ExternalAuthAndDirectoryController;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 外部业务系统接入端（{@code /auth/*} 控制器）专属异常处理器。
 *
 * <p>通过 {@code assignableTypes = ExternalAuthAndDirectoryController.class} 精确绑定，字节级对齐上游
 * {@code course-project-management} 客户端要求的扁平 {@code {"code": "...", "message": "..."}} 错误报文契约。
 */
@RestControllerAdvice(assignableTypes = ExternalAuthAndDirectoryController.class)
@Order(1)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ExternalAuthExceptionAdvice {

    private static final Logger log = LoggerFactory.getLogger(ExternalAuthExceptionAdvice.class);

    /**
     * 构造外部接入端专属 REST 异常转换增强器。
     *
     * <p>职责：初始化无状态外部协议异常翻译器。
     * <p>GRASP：保护变化（Protected Variations）。确保下游接入系统的扁平错误契约独立于内部管理后台信封演进。
     */
    public ExternalAuthExceptionAdvice() {
    }

    /**
     * 将业务异常 {@link BusinessException} 翻译为外部接入端扁平 {@code {code, message}} JSON 响应。
     *
     * @param ex 捕获的业务异常
     * @return 扁平错误响应实体
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Map<String, String>> handleBusinessException(BusinessException ex) {
        HttpStatus status = HttpErrorStatusMapper.toHttpStatus(ex.errorCode());
        return ResponseEntity.status(status)
                .body(Map.of("code", ex.errorCode().name(), "message", ex.getMessage()));
    }

    /**
     * 将 ORM 乐观锁冲突异常转换为外部接入端 {@code 409 VERSION_CONFLICT} 扁平响应。
     *
     * @param ex ORM 乐观锁失败异常
     * @return 409 扁平错误响应
     */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<Map<String, String>> handleOptimisticLock(ObjectOptimisticLockingFailureException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("code", BusinessErrorCode.VERSION_CONFLICT.name(), "message", "数据已被并发更新，请刷新重试"));
    }

    /**
     * 将缺失请求头异常转换为外部接入端 {@code 400} 或 {@code 401} 扁平响应。
     *
     * @param ex 缺失请求头异常
     * @return 扁平错误响应
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String, String>> handleMissingHeader(MissingRequestHeaderException ex) {
        if ("Authorization".equalsIgnoreCase(ex.getHeaderName())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("code", BusinessErrorCode.UNAUTHENTICATED.name(), "message", "缺少 Authorization 请求头"));
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("code", BusinessErrorCode.INVALID_ARGUMENT.name(), "message", ex.getMessage()));
    }

    /**
     * 将参数绑定校验异常转换为外部接入端 {@code 400 INVALID_ARGUMENT} 扁平响应。
     *
     * @param ex 参数校验失败异常
     * @return 400 扁平错误响应
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .findFirst()
                .orElse("请求参数校验不通过");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("code", BusinessErrorCode.INVALID_ARGUMENT.name(), "message", msg));
    }

    /**
     * 将请求体 JSON 解析异常转换为外部接入端 {@code 400 INVALID_ARGUMENT} 扁平响应。
     *
     * @param ex 请求体反序列化失败异常
     * @return 400 扁平错误响应
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> handleUnreadableBody(HttpMessageNotReadableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("code", BusinessErrorCode.INVALID_ARGUMENT.name(), "message", "请求体 JSON 格式不合法"));
    }

    /**
     * 将数据库连接重置、连接池获取超时或底层驱动不可用异常映射为外部接入端 {@code 503 AUTHORIZATION_STATE_UNAVAILABLE} 扁平响应，
     * 并在服务端记录驱动异常类型与 {@code SQLSTATE}。
     *
     * <p>职责：在外部 {@code /auth/*} 扁平协议边界收敛底层数据资源不可用故障。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param ex Spring 数据访问或事务开启异常
     * @return 503 扁平错误响应
     */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<Map<String, String>> handleDataResourceFailure(RuntimeException ex) {
        if (!DataResourceExceptionDiagnostics.isDataResourceFailure(ex)) {
            throw ex;
        }
        BusinessErrorCode code = DataResourceExceptionDiagnostics.logAndResolveErrorCode(
                log, "servlet-mvc", MDC.get("traceId"), ex);
        return ResponseEntity.status(HttpErrorStatusMapper.toHttpStatus(code))
                .body(Map.of("code", code.name(), "message", DataResourceExceptionDiagnostics.CLIENT_UNAVAILABLE_MESSAGE));
    }
}
