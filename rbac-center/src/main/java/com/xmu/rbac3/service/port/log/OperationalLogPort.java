package com.xmu.rbac3.service.port.log;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 基于 Spring Data MongoDB 的分层运行日志、安全完整性告警日志与富文档审计检索端口（成绩办法 V8 第 3、6、7 条）。
 */
public interface OperationalLogPort {

    /** 分层运行日志条目（映射 MongoDB 集合 {@code rbac_operation_logs}）。 */
    record OperationLogEntry(
            String id,
            String traceId,
            String backendStrategy,
            String spanLayer,
            String systemCode,
            String httpMethod,
            String pathTemplate,
            String actorSubject,
            String className,
            String methodName,
            long durationMs,
            String outcome,
            int httpStatus,
            String errorCode,
            String exceptionSimpleName,
            Instant occurredAt
    ) {
    }

    /** 安全与完整性事件条目（映射 MongoDB 集合 {@code rbac_security_logs}）。 */
    record SecurityLogEntry(
            String id,
            String traceId,
            String backendStrategy,
            String eventType,
            String severity,
            String systemCode,
            String actorSubject,
            String targetTable,
            String targetKey,
            String detail,
            Instant occurredAt
    ) {
    }

    /** MongoDB 审计投影文档（映射集合 {@code rbac_audit_log_views}）。 */
    record AuditLogViewEntry(
            String requestId,
            long relationalAuditId,
            String sourceSystemCode,
            Long actorId,
            String actorSubject,
            String actorName,
            List<String> actorRoles,
            String eventType,
            String objectType,
            String objectId,
            String termId,
            String courseId,
            String classId,
            String target,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot,
            String result,
            String traceId,
            Instant occurredAt
    ) {
    }

    /** MongoDB 系统日志查询条件。 */
    record SystemLogQuery(
            String logCategory,
            String traceId,
            String systemCode,
            String eventType,
            String outcome,
            Long minDurationMs,
            Instant from,
            Instant to,
            int page,
            int pageSize
    ) {
    }

    /** MongoDB 系统日志统一分页响应。 */
    record SystemLogPage(int page, int pageSize, long total, List<Map<String, Object>> items) {
    }

    /**
     * 记录一条脱敏后的分层方法执行运行日志至 MongoDB {@code rbac_operation_logs} 集合。
     *
     * @param entry 分层运行日志条目
     */
    void recordOperationLog(OperationLogEntry entry);

    /**
     * 记录一条认证锁定、登出撤销或行签名篡改等安全事件日志至 MongoDB {@code rbac_security_logs} 集合。
     *
     * @param entry 安全与完整性日志条目
     */
    void recordSecurityEvent(SecurityLogEntry entry);

    /**
     * 在本地关系库写事务成功提交后，向 MongoDB {@code rbac_audit_log_views} 投影富文档审计读视图。
     *
     * @param entry 审计投影文档条目
     */
    void projectAuditViewAfterCommit(AuditLogViewEntry entry);

    /**
     * 按日志类别、追踪号、系统编码、状态与最小耗时阈值分页检索 MongoDB 运行或安全日志。
     *
     * @param query 日志分页与过滤条件
     * @return 日志分页结果
     */
    SystemLogPage querySystemLogs(SystemLogQuery query);
}
