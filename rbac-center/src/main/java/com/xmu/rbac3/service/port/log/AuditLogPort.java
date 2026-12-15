package com.xmu.rbac3.service.port.log;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * 关系库权威业务审计（{@code sys_audit_log}）外部幂等写入、内部检索与课程管理中心（{@code course-project-management}）对接端口。
 *
 * <p>设计边界：属于 {@code service.port.log} 100% 纯传输无关契约，零 Spring/Jakarta 依赖、零 {@code boolean} 控制耦合。
 */
public interface AuditLogPort {

    /**
     * 外部幂等写入处置分类：首次创建（{@code CREATED -> 201}）与相同幂等键同载荷安全重放（{@code REPLAYED -> 200}）。
     */
    enum AuditWriteDisposition {
        CREATED,
        REPLAYED
    }

    /**
     * 外部接入业务系统（如 {@code course-project-management}）幂等写入审计命令。
     */
    record ExternalAuditWriteCommand(
            String requestId,
            String type,
            String objectType,
            String objectId,
            String target,
            Map<String, Object> before,
            Map<String, Object> after
    ) {
    }

    /**
     * 审计日志操作人摘要视图（字节级对齐 {@code course-project-management} {@code IdentityAuditActorResponse}）。
     */
    record AuditActorView(
            Long id,
            String name,
            List<String> roles,
            boolean deleted
    ) {
    }

    /**
     * 单条审计日志返回视图（字节级对齐 {@code course-project-management} {@code IdentityAuditLogResponse}）。
     */
    record AuditLogItemView(
            Long id,
            OffsetDateTime at,
            AuditActorView actor,
            String type,
            String target,
            Map<String, Object> before,
            Map<String, Object> after,
            String termId,
            String courseId,
            String classId
    ) {
    }

    /**
     * 外部幂等审计写入结果载体，同时携带写入处置分类与标准审计视图。
     */
    record ExternalAuditWriteOutcome(
            AuditWriteDisposition disposition,
            AuditLogItemView item
    ) {
    }

    /**
     * 审计日志分页查询条件（同时支持外部 {@code GET /auth/audit-logs} 与内部 {@code GET /api/v1/audit-logs}）。
     */
    record AuditLogSearchQuery(
            String sourceSystemCode,
            String actor,
            Long actorId,
            String target,
            String eventType,
            String termId,
            String courseId,
            String classId,
            Instant from,
            Instant to,
            int page,
            int pageSize
    ) {
    }

    /**
     * 审计日志分页返回载体（字节级对齐 {@code IdentityAuditLogPageResponse}）。
     */
    record AuditLogPageView(
            int page,
            int pageSize,
            long total,
            List<AuditLogItemView> items
    ) {
    }

    /**
     * 幂等写入一条外部业务系统审计事件至 {@code sys_audit_log}，并在事务提交后异步投影至 MongoDB {@code rbac_audit_log_views}。
     *
     * @param command 外部幂等审计写入命令
     * @return 包含首次写入/幂等重放标记与完整审计项的结果
     */
    ExternalAuditWriteOutcome writeExternalAuditIdempotent(ExternalAuditWriteCommand command);

    /**
     * 按来源系统、操作人、目标摘要、事件类型、学期/课程/班级作用域与起止时间分页查询权威审计日志。
     *
     * @param query 审计日志分页过滤参数
     * @return 分页审计日志列表（操作人姓名经 AES-256-GCM 解密并附带实时逻辑删除状态）
     */
    AuditLogPageView queryAuditLogs(AuditLogSearchQuery query);

    /**
     * 查询当前认证会话在受众系统下的标准 Spring Security 权限标识快照（{@code ROLE_<roleCode>} + 有效 UI 短码 + 有效 API {@code operationId}）。
     *
     * @return 当前认证会话在受众系统的权限码列表
     */
    List<String> resolveCurrentIntegrationAuthorities();
}
