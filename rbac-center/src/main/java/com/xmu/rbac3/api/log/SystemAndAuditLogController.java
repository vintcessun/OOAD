package com.xmu.rbac3.api.log;

import com.xmu.rbac3.api.common.ApiResponsesAndExceptionAdvice.AdminEnvelope;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.SystemLogPage;
import com.xmu.rbac3.service.port.log.OperationalLogPort.SystemLogQuery;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 链路二共享 MVC 管理端控制器：基于 Spring Data MongoDB 的分层运行日志与安全完整性日志分页检索（{@code LOG-01}、{@code NFR-06}）。
 */
@RestController
@RequestMapping("/api/v1/system-logs")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SystemAndAuditLogController {

    private final OperationalLogPort operationalLogPort;

    /**
     * 责任：注入统一的 MongoDB 运行与安全日志检索端口。
     *
     * <p>GRASP：控制器与低耦合（Controller &amp; Low Coupling）。通过公共端口屏蔽底层 MongoDB 文档映射细节。
     */
    public SystemAndAuditLogController(OperationalLogPort operationalLogPort) {
        this.operationalLogPort = operationalLogPort;
    }

    /**
     * 责任：按日志类别（{@code OPERATION} / {@code SECURITY}）、{@code traceId}、系统编码、状态与耗时阈值分页检索 MongoDB 日志。
     *
     * <p>GRASP：控制器（Controller）。在入口执行枚举与时间参数解析快检后委托 {@link OperationalLogPort#querySystemLogs}。
     */
    @GetMapping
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
}
