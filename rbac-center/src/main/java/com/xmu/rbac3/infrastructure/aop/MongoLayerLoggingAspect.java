package com.xmu.rbac3.infrastructure.aop;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.OperationLogEntry;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import java.util.function.ToIntFunction;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 最外层（{@code @Order(1)}，位于 {@code TransactionInterceptor(order = 10)} 之外）的全链路脱敏分层日志切面。
 *
 * <p>在 {@code structured}、{@code ddd}、{@code fullpower} 三套范式下，自动按 {@code traceId} 采集 {@code API}、
 * {@code SERVICE}、{@code PERSISTENCE} 分层耗时并持久化至 Spring Data MongoDB {@code rbac_operation_logs} 集合，
 * 绝不记录入参明文口令、令牌或返回敏感实体。
 */
@Aspect
@Component
@Order(1)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class MongoLayerLoggingAspect {

    private static final Logger log = LoggerFactory.getLogger(MongoLayerLoggingAspect.class);

    private final OperationalLogPort operationalLogPort;
    private final CurrentOperatorProvider operatorProvider;
    private final ToIntFunction<BusinessErrorCode> errorStatusCodeResolver;
    private final Environment environment;

    /**
     * 装配 MongoDB 运行日志端口、当前操作者读取端口、错误状态解析函数与 Spring 运行环境。
     *
     * <p>职责：初始化横切三层的耗时与状态观测切面依赖，通过函数式接口注入状态码映射以避免基础设施层反向耦合 API 层。
     * <p>GRASP：纯虚构（Pure Fabrication）与低耦合（Low Coupling）。
     *
     * @param operationalLogPort      MongoDB 运行日志落盘端口
     * @param operatorProvider        当前操作者上下文提供者
     * @param errorStatusCodeResolver 业务错误码到 HTTP 状态码的解析函数
     * @param environment             Spring 运行环境
     */
    public MongoLayerLoggingAspect(
            OperationalLogPort operationalLogPort,
            CurrentOperatorProvider operatorProvider,
            ToIntFunction<BusinessErrorCode> errorStatusCodeResolver,
            Environment environment) {
        this.operationalLogPort = operationalLogPort;
        this.operatorProvider = operatorProvider;
        this.errorStatusCodeResolver = errorStatusCodeResolver;
        this.environment = environment;
    }

    /**
     * 拦截共享 HTTP API 控制器层方法并记录 {@code API} 层跨度运行日志。
     *
     * @param pjp 目标连接点
     * @return 控制器方法返回值
     * @throws Throwable 控制器抛出的原始异常
     */
    @Around("within(com.xmu.rbac3.api..*) && !within(com.xmu.rbac3.api.common..*) && !within(com.xmu.rbac3.api.reactive..*)")
    public Object logApiLayer(ProceedingJoinPoint pjp) throws Throwable {
        return traceSpan(pjp, "API");
    }

    /**
     * 拦截三种后端范式的业务应用服务层方法并记录 {@code SERVICE} 层跨度运行日志。
     *
     * @param pjp 目标连接点
     * @return 用例服务方法返回值
     * @throws Throwable 业务层抛出的原始异常
     */
    @Around("within(com.xmu.rbac3.service.structured..*) "
            + "|| within(com.xmu.rbac3.service.ddd.application..*) "
            + "|| within(com.xmu.rbac3.service.fullpower.application..*) "
            + "|| within(com.xmu.rbac3.service.governance..*)")
    public Object logServiceLayer(ProceedingJoinPoint pjp) throws Throwable {
        return traceSpan(pjp, "SERVICE");
    }

    /**
     * 拦截持久化适配器层方法并记录 {@code PERSISTENCE} 层跨度运行日志。
     *
     * @param pjp 目标连接点
     * @return 适配器方法返回值
     * @throws Throwable 持久化层抛出的原始异常
     */
    @Around("within(com.xmu.rbac3.infrastructure.persistence.adapter..*)")
    public Object logPersistenceLayer(ProceedingJoinPoint pjp) throws Throwable {
        return traceSpan(pjp, "PERSISTENCE");
    }

    /**
     * 统一记录单层方法调用的起止耗时、结果分类（{@code OK} / {@code CLIENT_ERROR} / {@code SERVER_ERROR}）与异常简名，并写入 MongoDB。
     *
     * <p>职责：在缺失 {@code traceId} 时自动生成并在退出时清理，不读取或序列化任何方法参数对象以从根源杜绝敏感数据进日志。
     *
     * @param pjp   目标连接点
     * @param layer 当前所属架构分层标签
     * @return 目标方法返回值
     * @throws Throwable 目标方法抛出的原始异常
     */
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
            httpStatus = errorStatusCodeResolver.applyAsInt(bex.errorCode());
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
            String classSimpleName = pjp.getSignature().getDeclaringType().getSimpleName();
            String methodName = pjp.getSignature().getName();
            log.info("[layer={}] {}.{} outcome={} status={} durationMs={}",
                    layer, classSimpleName, methodName, outcome, httpStatus, durationMs);
            operationalLogPort.recordOperationLog(new OperationLogEntry(
                    null,
                    traceId,
                    environment.getProperty("app.backend-strategy", "structured"),
                    layer,
                    actor != null ? actor.audienceSystemCode() : "rbac-center",
                    req != null ? req.getMethod() : "INTERNAL",
                    req != null ? req.getRequestURI() : pjp.getSignature().toShortString(),
                    actor != null ? actor.subject() : null,
                    classSimpleName,
                    methodName,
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

    /**
     * 安全获取当前线程绑定的 {@link HttpServletRequest}（后台初始化或非 Web 线程调用时返回 {@code null}）。
     *
     * @return 当前 HTTP 请求或 {@code null}
     */
    private static HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }
}
