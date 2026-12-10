package com.xmu.rbac3.api.common;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import org.springframework.http.HttpStatus;

/**
 * 将纯领域/应用业务错误码 {@link BusinessErrorCode} 翻译为 HTTP 传输层状态码的单点协议映射器。
 *
 * <p>采用穷尽式 {@code switch} 表达式：任何新增的 {@link BusinessErrorCode} 若未在此配置 HTTP 状态映射将在编译期直接报错，
 * 同时确保领域层与契约层零 HTTP 协议概念污染。
 */
public final class HttpErrorStatusMapper {

    /**
     * 私有构造器，禁止实例化纯静态协议映射工具类。
     */
    private HttpErrorStatusMapper() {
    }

    /**
     * 将业务错误码映射为 Spring {@link HttpStatus} 枚举常量。
     *
     * <p>职责：集中维护业务语义错误到 HTTP 状态码（400/401/403/404/409/412/423/503）的唯一权威映射关系。
     * <p>GRASP：保护变化（Protected Variations）。将 HTTP 协议状态约定隔离在 Web 适配层，使内部三套业务范式对传输协议完全无感。
     *
     * @param errorCode 非空的业务错误码
     * @return 对应的 HTTP 状态枚举
     */
    public static HttpStatus toHttpStatus(BusinessErrorCode errorCode) {
        return switch (errorCode) {
            case INVALID_ARGUMENT,
                    INVALID_CONSTRAINT_DEFINITION,
                    AUDIT_DUPLICATE_CONFLICT -> HttpStatus.BAD_REQUEST;
            case UNAUTHENTICATED,
                    TOKEN_REVOKED,
                    TOKEN_EXPIRED,
                    TOKEN_SIGNATURE_INVALID -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN,
                    PRIVILEGE_CEILING_EXCEEDED,
                    CROSS_SYSTEM_AUDIENCE_MISMATCH,
                    ROLE_NOT_ACTIVATABLE,
                    LOGIN_ROOT_PERMISSION_MISSING,
                    SESSION_ROLE_CONFLICT -> HttpStatus.FORBIDDEN;
            case NOT_FOUND,
                    SYSTEM_NOT_FOUND,
                    ROLE_NOT_FOUND,
                    ROLE_EDGE_NOT_FOUND,
                    CONSTRAINT_NOT_FOUND,
                    USER_NOT_FOUND,
                    DEPARTMENT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT,
                    VERSION_CONFLICT,
                    ROLE_CYCLE,
                    ROLE_EDGE_EXISTS,
                    CONSTRAINT_VIOLATION,
                    CONSTRAINT_EXISTING_VIOLATION,
                    ROLE_PERMISSION_CONSTRAINT_VIOLATION,
                    ROLE_PERMISSION_EXISTING_VIOLATION,
                    CONSTRAINT_ACTIVE_DELETE_FORBIDDEN,
                    SESSION_CONSTRAINT_VIOLATION,
                    PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                    LAST_SUPER_ADMIN,
                    CARDINALITY_VIOLATION -> HttpStatus.CONFLICT;
            case PRECONDITION_FAILED -> HttpStatus.PRECONDITION_FAILED;
            case ACCOUNT_LOCKED -> HttpStatus.LOCKED;
            case AUTHORIZATION_STATE_UNAVAILABLE,
                    DATA_INTEGRITY_UNAVAILABLE,
                    LOG_STORE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }

    /**
     * 将业务错误码映射为标准三位整数 HTTP 状态码。
     *
     * @param errorCode 非空的业务错误码
     * @return 标准 HTTP 状态码整数值
     */
    public static int toHttpStatusCode(BusinessErrorCode errorCode) {
        return toHttpStatus(errorCode).value();
    }
}
