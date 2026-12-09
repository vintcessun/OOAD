package com.xmu.rbac3.infrastructure.aop;

import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.OperationLogEntry;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 最外层（{@code @Order(1)}，位于 {@code TransactionInterceptor(order=10)} 之外）的全链路脱敏分层日志切面。
 *
 * <p>严格落实成绩办法 V8 第 3、6、7 条与 {@code NFR-06}：在 {@code structured}、{@code ddd}、{@code fullpower} 三套范式下，
 * 自动按 {@code traceId} 采集 {@code API}、{@code SERVICE}、{@code PERSISTENCE} 分层耗时并持久化至 Spring Data MongoDB
 * {@code rbac_operation_logs} 集合，绝不打印入参密码、令牌或返回敏感体。
 */
@Aspect
@Component
@Order(1)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class MongoLayerLoggingAspect {

    private final OperationalLogPort operationalLogPort;
    private final CurrentOperatorProvider operatorProvider;
    private final Environment environment;

    public MongoLayerLoggingAspect(
            OperationalLogPort operationalLogPort,
            CurrentOperatorProvider operatorProvider,
            Environment environment) {
        this.operationalLogPort = operationalLogPort;
        this.operatorProvider = operatorProvider;
        this.environment = environment;
    }

    @Around("within(com.xmu.rbac3.api..*) && !within(com.xmu.rbac3.api.common..*) && !within(com.xmu.rbac3.api.reactive..*)")
    public Object logApiLayer(ProceedingJoinPoint pjp) throws Throwable {
        return traceSpan(pjp, "API");
    }

    @Around("within(com.xmu.rbac3.service.structured..*) "
            + "|| within(com.xmu.rbac3.service.ddd.application..*) "
            + "|| within(com.xmu.rbac3.service.fullpower.application..*)")
    public Object logServiceLayer(ProceedingJoinPoint pjp) throws Throwable {
        return traceSpan(pjp, "SERVICE");
    }

    @Around("within(com.xmu.rbac3.infrastructure.persistence.adapter..*)")
    public Object logPersistenceLayer(ProceedingJoinPoint pjp) throws Throwable {
        return traceSpan(pjp, "PERSISTENCE");
    }

    private Object traceSpan(ProceedingJoinPoint pjp, String layer) throws Throwable {
        boolean createdMdc = false;
        String traceId = MDC.get("traceId");
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            MDC.put("traceId", traceId);
            createdMdc = true;
        }
        long startNs = System.nanoTime();
        String outcome = "OK";
        int httpStatus = 200;
        String errorCode = null;
        String exceptionSimpleName = null;
        try {
            return pjp.proceed();
        } catch (BusinessException bex) {
            httpStatus = bex.httpStatus();
            outcome = httpStatus >= 500 ? "SERVER_ERROR" : "CLIENT_ERROR";
            errorCode = bex.errorCode().name();
            exceptionSimpleName = bex.getClass().getSimpleName();
            throw bex;
        } catch (Throwable ex) {
            httpStatus = 500;
            outcome = "SERVER_ERROR";
            errorCode = "INTERNAL_ERROR";
            exceptionSimpleName = ex.getClass().getSimpleName();
            throw ex;
        } finally {
            long durationMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            OperatorContext actor = operatorProvider.currentOperatorOrNull();
            HttpServletRequest req = currentRequest();
            operationalLogPort.recordOperationLog(new OperationLogEntry(
                    null,
                    traceId,
                    environment.getProperty("app.backend-strategy", "structured"),
                    layer,
                    actor != null ? actor.audienceSystemCode() : "rbac-center",
                    req != null ? req.getMethod() : "INTERNAL",
                    req != null ? req.getRequestURI() : pjp.getSignature().toShortString(),
                    actor != null ? actor.subject() : null,
                    pjp.getSignature().getDeclaringType().getSimpleName(),
                    pjp.getSignature().getName(),
                    durationMs,
                    outcome,
                    httpStatus,
                    errorCode,
                    exceptionSimpleName,
                    Instant.now()));
            if (createdMdc) {
                MDC.remove("traceId");
            }
        }
    }

    private static HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }
}
