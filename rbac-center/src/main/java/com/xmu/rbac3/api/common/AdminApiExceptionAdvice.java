package com.xmu.rbac3.api.common;

import com.xmu.rbac3.api.authz.AuthorizationSimulationController;
import com.xmu.rbac3.api.constraint.ConstraintRuleController;
import com.xmu.rbac3.api.governance.DepartmentUserGovernanceController;
import com.xmu.rbac3.api.governance.RoleConstraintGovernanceController;
import com.xmu.rbac3.api.governance.SessionProfileController;
import com.xmu.rbac3.api.governance.SystemResourceGovernanceController;
import com.xmu.rbac3.api.log.SystemAndAuditLogController;
import com.xmu.rbac3.api.role.RoleHierarchyGrantController;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.LinkedHashMap;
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
 * 权限中心内部管理端（{@code /api/v1/*} 控制器组）专属异常处理器。
 *
 * <p>通过 {@code assignableTypes} 精确绑定管理端控制器集合，统一输出 {@code {"error": {...}, "traceId": "..."}} 信封报文，
 * 消除按 {@code requestURI.startsWith("/api/v1/")} 字符串嗅探切分双协议的耦合。
 */
@RestControllerAdvice(assignableTypes = {
    RoleHierarchyGrantController.class,
    ConstraintRuleController.class,
    SystemAndAuditLogController.class,
    AuthorizationSimulationController.class,
    SessionProfileController.class,
    SystemResourceGovernanceController.class,
    DepartmentUserGovernanceController.class,
    RoleConstraintGovernanceController.class
})
@Order(1)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AdminApiExceptionAdvice {

    private static final Logger log = LoggerFactory.getLogger(AdminApiExceptionAdvice.class);

    /**
     * 构造管理端专属 REST 异常转换增强器。
     *
     * <p>职责：初始化无状态管理端协议异常翻译器。
     * <p>GRASP：保护变化（Protected Variations）。将领域业务异常与框架绑定异常统一翻译为管理端信封协议。
     */
    public AdminApiExceptionAdvice() {
    }

    /**
     * 将三范式抛出的统一业务异常 {@link BusinessException} 翻译为管理端带 {@code traceId} 与 {@code details} 的错误信封。
     *
     * @param ex 捕获的业务异常
     * @return 标准管理端错误响应
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Map<String, Object>> handleBusinessException(BusinessException ex) {
        HttpStatus status = HttpErrorStatusMapper.toHttpStatus(ex.errorCode());
        return buildAdminError(status, ex.errorCode().name(), ex.getMessage(), ex.details());
    }

    /**
     * 将 ORM 乐观锁并发冲突异常统一转换为 {@code 409 VERSION_CONFLICT} 管理端错误信封。
     *
     * @param ex ORM 乐观锁失败异常
     * @return 409 版本冲突响应
     */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<Map<String, Object>> handleOptimisticLock(ObjectOptimisticLockingFailureException ex) {
        return buildAdminError(
                HttpStatus.CONFLICT, BusinessErrorCode.VERSION_CONFLICT.name(), "数据已被其他请求并发更新，请刷新重试", Map.of());
    }

    /**
     * 处理缺失必填 HTTP 请求头异常（如缺失 {@code If-Match} 返回 {@code 412 PRECONDITION_FAILED}，其余返回 {@code 400}）。
     *
     * @param ex 缺失请求头异常
     * @return 412 或 400 错误响应
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String, Object>> handleMissingHeader(MissingRequestHeaderException ex) {
        if ("If-Match".equalsIgnoreCase(ex.getHeaderName())) {
            return buildAdminError(
                    HttpStatus.PRECONDITION_FAILED, BusinessErrorCode.PRECONDITION_FAILED.name(), "缺少 If-Match 请求头", Map.of());
        }
        return buildAdminError(HttpStatus.BAD_REQUEST, BusinessErrorCode.INVALID_ARGUMENT.name(), ex.getMessage(), Map.of());
    }

    /**
     * 将 Bean Validation（{@code @Valid}）字段校验失败异常转换为 {@code 400 INVALID_ARGUMENT} 管理端错误信封。
     *
     * @param ex 参数校验失败异常
     * @return 400 参数非法错误响应
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .findFirst()
                .orElse("请求参数校验不通过");
        return buildAdminError(HttpStatus.BAD_REQUEST, BusinessErrorCode.INVALID_ARGUMENT.name(), msg, Map.of());
    }

    /**
     * 将 JSON 反序列化或强类型枚举绑定失败异常（如非法约束状态枚举值）统一转换为 {@code 400 INVALID_ARGUMENT} 管理端错误信封。
     *
     * @param ex 请求体反序列化失败异常
     * @return 400 参数格式非法响应
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadableBody(HttpMessageNotReadableException ex) {
        return buildAdminError(
                HttpStatus.BAD_REQUEST, BusinessErrorCode.INVALID_ARGUMENT.name(), "请求体 JSON 格式或枚举取值不合法", Map.of());
    }

    /**
     * 将关系数据库连接重置、连接池获取超时或底层驱动不可用异常映射为 {@code 503 AUTHORIZATION_STATE_UNAVAILABLE}，
     * 并在服务端记录底层驱动异常类型与 {@code SQLSTATE}。
     *
     * <p>职责：在管理端协议边界收敛数据库资源瞬态/非瞬态断连故障，防止向客户端直接暴露 {@code 500} 与底层 SQL。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param ex Spring 数据访问或事务开启异常
     * @return 503 授权状态不可用错误信封
     */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<Map<String, Object>> handleDataResourceFailure(RuntimeException ex) {
        if (!DataResourceExceptionDiagnostics.isDataResourceFailure(ex)) {
            throw ex;
        }
        BusinessErrorCode code = DataResourceExceptionDiagnostics.logAndResolveErrorCode(
                log, "servlet-mvc", MDC.get("traceId"), ex);
        return buildAdminError(
                HttpErrorStatusMapper.toHttpStatus(code),
                code.name(),
                DataResourceExceptionDiagnostics.CLIENT_UNAVAILABLE_MESSAGE,
                Map.of());
    }

    /**
     * 拼装管理端 {@code {"error": {"code", "message", "status", "details"}, "traceId": "..."}} 标准错误响应体。
     *
     * @param status  HTTP 状态枚举
     * @param code    业务错误码字符串
     * @param message 中文错误描述
     * @param details 可选的结构化诊断详情
     * @return 管理端错误响应实体
     */
    private static ResponseEntity<Map<String, Object>> buildAdminError(
            HttpStatus status, String code, String message, Map<String, Object> details) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("message", message);
        err.put("status", status.value());
        if (details != null && !details.isEmpty()) {
            err.put("details", details);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", err);
        body.put("traceId", MDC.get("traceId"));
        return ResponseEntity.status(status).body(body);
    }
}
