package com.xmu.rbac3.api.log;

import com.xmu.rbac3.api.common.AdminEnvelope;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.AuditLogPort;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditLogPageView;
import com.xmu.rbac3.service.port.log.AuditLogPort.AuditLogSearchQuery;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.SystemLogPage;
import com.xmu.rbac3.service.port.log.OperationalLogPort.SystemLogQuery;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 权限中心管理端共享 MVC 控制器：同时提供基于关系库的权威业务审计查询（{@code AUD-01}，{@code GET /api/v1/audit-logs}）
 * 与基于 Spring Data MongoDB 的分层运行/安全完整性日志查询（{@code LOG-01}、{@code NFR-06}，{@code GET /api/v1/system-logs}）。
 */
@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SystemAndAuditLogController {

    private final OperationalLogPort operationalLogPort;
    private final AuditLogPort auditLogPort;

    /**
     * 责任：注入统一的 MongoDB 运行/安全日志检索端口与关系库权威业务审计检索端口。
     *
     * <p>GRASP：控制器与低耦合（Controller &amp; Low Coupling）。通过公共契约端口屏蔽底层多存储查询与解密细节。
     *
     * @param operationalLogPort MongoDB 运行与安全日志查询端口
     * @param auditLogPort       关系库权威业务审计查询端口
     */
    public SystemAndAuditLogController(OperationalLogPort operationalLogPort, AuditLogPort auditLogPort) {
        this.operationalLogPort = operationalLogPort;
        this.auditLogPort = auditLogPort;
    }

    /**
     * 责任：按日志类别（{@code OPERATION} / {@code SECURITY}）、{@code traceId}、系统编码、状态与耗时阈值分页检索 MongoDB 日志。
     *
     * <p>GRASP：控制器（Controller）。在入口执行枚举与时间参数解析快检后委托 {@link OperationalLogPort#querySystemLogs}。
     */
    @GetMapping("/api/v1/system-logs")
    public AdminEnvelope<SystemLogPage> queryMongoSystemLogs(
            @RequestParam String logCategory,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) String systemCode,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) Long minDurationMs,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        if (!"OPERATION".equalsIgnoreCase(logCategory) && !"SECURITY".equalsIgnoreCase(logCategory)) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "logCategory 必须为 OPERATION 或 SECURITY");
        }
        SystemLogPage result = operationalLogPort.querySystemLogs(new SystemLogQuery(
                logCategory.toUpperCase(),
                traceId,
                systemCode,
                eventType,
                outcome,
                minDurationMs,
                from,
                to,
                page,
                pageSize));
        return AdminEnvelope.of(result);
    }

    /**
     * 责任：供权限中心管理员按来源系统、操作人、目标摘要、事件类型及课程作用域分页检索权威业务审计记录（{@code AUD-01}）。
     *
     * <p>GRASP：控制器（Controller）。将统一管理端信封与底层审计检索端口衔接。
     */
    @GetMapping("/api/v1/audit-logs")
    public AdminEnvelope<AuditLogPageView> queryAdminAuditLogs(
            @RequestParam(required = false) String sourceSystemCode,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) Long actorId,
            @RequestParam(required = false) String target,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String termId,
            @RequestParam(required = false) String courseId,
            @RequestParam(required = false) String classId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        AuditLogPageView pageView = auditLogPort.queryAuditLogs(new AuditLogSearchQuery(
                sourceSystemCode, actor, actorId, target, eventType, termId, courseId, classId,
                from, to, page, pageSize));
        return AdminEnvelope.of(pageView);
    }
}
