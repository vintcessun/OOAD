package com.xmu.rbac3.service.port.error;

/**
 * 三套后端设计范式（structured / ddd / fullpower）与双运行平面（MVC / WebFlux）共用的统一业务错误码。
 */
public enum BusinessErrorCode {
    INVALID_ARGUMENT(400),
    INVALID_CONSTRAINT_DEFINITION(400),
    AUDIT_DUPLICATE_CONFLICT(400),

    UNAUTHENTICATED(401),
    TOKEN_REVOKED(401),
    TOKEN_EXPIRED(401),
    TOKEN_SIGNATURE_INVALID(401),

    FORBIDDEN(403),
    PRIVILEGE_CEILING_EXCEEDED(403),
    CROSS_SYSTEM_AUDIENCE_MISMATCH(403),
    ROLE_NOT_ACTIVATABLE(403),
    LOGIN_ROOT_PERMISSION_MISSING(403),
    SESSION_ROLE_CONFLICT(403),

    NOT_FOUND(404),
    SYSTEM_NOT_FOUND(404),
    ROLE_NOT_FOUND(404),
    ROLE_EDGE_NOT_FOUND(404),
    CONSTRAINT_NOT_FOUND(404),
    USER_NOT_FOUND(404),
    DEPARTMENT_NOT_FOUND(404),

    CONFLICT(409),
    VERSION_CONFLICT(409),
    ROLE_CYCLE(409),
    ROLE_EDGE_EXISTS(409),
    CONSTRAINT_VIOLATION(409),
    CONSTRAINT_EXISTING_VIOLATION(409),
    ROLE_PERMISSION_CONSTRAINT_VIOLATION(409),
    ROLE_PERMISSION_EXISTING_VIOLATION(409),
    CONSTRAINT_ACTIVE_DELETE_FORBIDDEN(409),
    SESSION_CONSTRAINT_VIOLATION(409),
    PROTECTED_CORE_MODIFICATION_FORBIDDEN(409),
    LAST_SUPER_ADMIN(409),
    CARDINALITY_VIOLATION(409),

    PRECONDITION_FAILED(412),
    ACCOUNT_LOCKED(423),

    AUTHORIZATION_STATE_UNAVAILABLE(503),
    DATA_INTEGRITY_UNAVAILABLE(503),
    LOG_STORE_UNAVAILABLE(503);

    private final int httpStatus;

    /**
     * 责任：绑定每个业务错误码对应的标准 HTTP 状态码。
     *
     * <p>本构造器遵循枚举常量初始化职责，确保三范式异常映射在契约层唯一固定。
     */
    BusinessErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    /**
     * 责任：返回该错误码对应的 HTTP 状态码。
     *
     * <p>只读访问器，未单独引入额外 GRASP 职责。
     */
    public int httpStatus() {
        return httpStatus;
    }
}
