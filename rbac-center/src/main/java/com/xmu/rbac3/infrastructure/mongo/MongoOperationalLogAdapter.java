package com.xmu.rbac3.infrastructure.mongo;

import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics;
import com.xmu.rbac3.infrastructure.metrics.ReactiveReadMetrics.Stage;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * 基于 Spring Data MongoDB（{@link MongoTemplate} 与 {@link ReactiveMongoTemplate}）的三集合日志中心适配器
 * （成绩办法 V8 第 3、6、7 条：{@code structured} / {@code ddd} / {@code fullpower} 同步实现）。
 */
@Component
public class MongoOperationalLogAdapter implements OperationalLogPort {

    private static final Logger FALLBACK_LOG = LoggerFactory.getLogger(MongoOperationalLogAdapter.class);
    private static final Set<String> FORBIDDEN_SENSITIVE_KEYS = Set.of(
            "password", "oldpassword", "newpassword", "initialpassword", "passwordhash",
            "accesstoken", "token", "secret", "aeskey", "hmackey", "privatekey");

    private final ObjectProvider<MongoTemplate> syncMongoProvider;
    private final ObjectProvider<ReactiveMongoTemplate> reactiveMongoProvider;

    /**
     * 责任：按需注入同步 {@link MongoTemplate}（Servlet 平面）与响应式 {@link ReactiveMongoTemplate}（FullPower WebFlux 平面）。
     *
     * <p>GRASP：保护变化（Protected Variations）。使同一日志端口在 Servlet 与 Reactive 两种容器平面下均原生使用 Spring Data MongoDB。
     */
    public MongoOperationalLogAdapter(
            ObjectProvider<MongoTemplate> syncMongoProvider,
            ObjectProvider<ReactiveMongoTemplate> reactiveMongoProvider) {
        this.syncMongoProvider = syncMongoProvider;
        this.reactiveMongoProvider = reactiveMongoProvider;
    }

    /** 集合一：全链路分层运行日志文档（30 天 TTL 自动过期）。 */
    @Document(collection = "rbac_operation_logs")
    @CompoundIndexes({
        @CompoundIndex(name = "idx_op_trace_time", def = "{'traceId': 1, 'occurredAt': 1}"),
        @CompoundIndex(name = "idx_op_sys_outcome_time", def = "{'systemCode': 1, 'outcome': 1, 'occurredAt': -1}")
    })
    public record OperationLogDoc(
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
            @Indexed(name = "idx_op_ttl", expireAfterSeconds = 2592000) Instant occurredAt
    ) {
    }

    /** 集合二：安全认证与 HMAC 完整性告警日志文档（180 天 TTL 自动过期）。 */
    @Document(collection = "rbac_security_logs")
    @CompoundIndexes({
        @CompoundIndex(name = "idx_sec_event_time", def = "{'eventType': 1, 'occurredAt': -1}"),
        @CompoundIndex(name = "idx_sec_actor_time", def = "{'actorSubject': 1, 'occurredAt': -1}")
    })
    public record SecurityLogDoc(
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
            @Indexed(name = "idx_sec_ttl", expireAfterSeconds = 15552000) Instant occurredAt
    ) {
    }

    /** 集合三：关系库事务提交后投递的富文档审计查询视图。 */
    @Document(collection = "rbac_audit_log_views")
    @CompoundIndexes({
        @CompoundIndex(name = "idx_audit_view_sys_time", def = "{'sourceSystemCode': 1, 'occurredAt': -1}"),
        @CompoundIndex(name = "idx_audit_view_course_time", def = "{'sourceSystemCode': 1, 'courseId': 1, 'occurredAt': -1}")
    })
    public record AuditLogViewDoc(
            String id,
            @Indexed(unique = true, name = "uq_audit_view_req_id") String requestId,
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

    /**
     * 责任：将脱敏后的分层调用日志持久化至 MongoDB {@code rbac_operation_logs}；若在 Reactive 平面则走非阻塞写入。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。集中承接切面与 WebFilter 日志落库，遇瞬时抖动降级到结构化日志而不破坏主业务事务。
     */
    @Override
    public void recordOperationLog(OperationLogEntry entry) {
        OperationLogDoc doc = new OperationLogDoc(
                null,
                entry.traceId(),
                entry.backendStrategy(),
                entry.spanLayer(),
                entry.systemCode(),
                entry.httpMethod(),
                entry.pathTemplate(),
                entry.actorSubject(),
                entry.className(),
                entry.methodName(),
                entry.durationMs(),
                entry.outcome(),
                entry.httpStatus(),
                entry.errorCode(),
                entry.exceptionSimpleName(),
                entry.occurredAt() == null ? Instant.now() : entry.occurredAt());
        MongoTemplate sync = syncMongoProvider.getIfAvailable();
        if (sync != null) {
            try {
                sync.insert(doc);
                return;
            } catch (RuntimeException ex) {
                FALLBACK_LOG.warn("MongoDB operation log fallback traceId={}: {}", doc.traceId(), ex.getMessage());
                return;
            }
        }
        ReactiveMongoTemplate reactive = reactiveMongoProvider.getIfAvailable();
        if (reactive != null) {
            reactive.insert(doc)
                    .doOnError(ex -> FALLBACK_LOG.warn("Reactive MongoDB log fallback: {}", ex.getMessage()))
                    .subscribe();
        }
    }

    /**
     * 责任：在 FullPower WebFlux 响应式过滤链中返回非阻塞 {@link Mono} 以持久化运行日志至 {@code rbac_operation_logs}，由框架统一订阅。
     *
     * <p>GRASP：纯虚构与保护变化（Pure Fabrication &amp; Protected Variations）。遵循 {@code reactor-webflux} 规范，不在请求链中调用 {@code block()} 或手工 {@code subscribe()}。
     */
    public Mono<Void> recordOperationLogReactive(OperationLogEntry entry, Duration timeout, ReactiveReadMetrics metrics) {
        ReactiveMongoTemplate reactive = reactiveMongoProvider.getIfAvailable();
        if (reactive == null) {
            return Mono.empty();
        }
        OperationLogDoc doc = new OperationLogDoc(
                null,
                entry.traceId(),
                entry.backendStrategy(),
                entry.spanLayer(),
                entry.systemCode(),
                entry.httpMethod(),
                entry.pathTemplate(),
                entry.actorSubject(),
                entry.className(),
                entry.methodName(),
                entry.durationMs(),
                entry.outcome(),
                entry.httpStatus(),
                entry.errorCode(),
                entry.exceptionSimpleName(),
                entry.occurredAt() == null ? Instant.now() : entry.occurredAt());
        return metrics.observe(Stage.MONGO_OPERATION, Mono.defer(() -> reactive.insert(doc)).timeout(timeout))
                .onErrorResume(ex -> {
                    FALLBACK_LOG.warn("Reactive MongoDB operation log fallback traceId={}: {}", doc.traceId(), ex.getMessage());
                    return Mono.empty();
                })
                .then();
    }

    /**
     * 责任：将登录锁定、令牌撤销与 HMAC 篡改检测等高危事件写入 MongoDB {@code rbac_security_logs}。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。独立于回滚中的本地关系事务留存安全取证记录。
     */
    @Override
    public void recordSecurityEvent(SecurityLogEntry entry) {
        SecurityLogDoc doc = new SecurityLogDoc(
                null,
                entry.traceId(),
                entry.backendStrategy(),
                entry.eventType(),
                entry.severity(),
                entry.systemCode(),
                entry.actorSubject(),
                entry.targetTable(),
                entry.targetKey(),
                sanitizeText(entry.detail()),
                entry.occurredAt() == null ? Instant.now() : entry.occurredAt());
        MongoTemplate sync = syncMongoProvider.getIfAvailable();
        if (sync != null) {
            try {
                sync.insert(doc);
                return;
            } catch (RuntimeException ex) {
                FALLBACK_LOG.error("CRITICAL security event fallback eventType={}: {}", doc.eventType(), ex.getMessage());
                return;
            }
        }
        ReactiveMongoTemplate reactive = reactiveMongoProvider.getIfAvailable();
        if (reactive != null) {
            reactive.insert(doc)
                    .doOnError(ex -> FALLBACK_LOG.error("Reactive security log fallback: {}", ex.getMessage()))
                    .subscribe();
        }
    }

    /**
     * 责任：在关系库 {@code sys_audit_log} 事务提交成功后，清洗敏感键并投递审计视图文档至 MongoDB {@code rbac_audit_log_views}。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。既保留关系库同事务原子审计底线，又发挥 MongoDB JSON 文档检索能力。
     */
    @Override
    public void projectAuditViewAfterCommit(AuditLogViewEntry entry) {
        AuditLogViewDoc doc = new AuditLogViewDoc(
                entry.requestId(),
                entry.requestId(),
                entry.relationalAuditId(),
                entry.sourceSystemCode(),
                entry.actorId(),
                entry.actorSubject(),
                entry.actorName(),
                entry.actorRoles(),
                entry.eventType(),
                entry.objectType(),
                entry.objectId(),
                entry.termId(),
                entry.courseId(),
                entry.classId(),
                entry.target(),
                sanitizeMap(entry.beforeSnapshot()),
                sanitizeMap(entry.afterSnapshot()),
                entry.result(),
                entry.traceId(),
                entry.occurredAt() == null ? Instant.now() : entry.occurredAt());
        MongoTemplate sync = syncMongoProvider.getIfAvailable();
        if (sync != null) {
            try {
                sync.save(doc);
            } catch (RuntimeException ex) {
                FALLBACK_LOG.warn("MongoDB audit projection fallback requestId={}: {}", doc.requestId(), ex.getMessage());
            }
        }
    }

    /**
     * 责任：按集合类别、{@code traceId}、系统编码、状态、耗时阈值与时间区间从 MongoDB 执行稳定分页查询（{@code LOG-01}）。
     *
     * <p>GRASP：信息专家（Information Expert）。直接将筛选条件编译为 MongoDB {@link Query} 复合索引谓词，禁止全表拉回内存过滤。
     */
    @Override
    public SystemLogPage querySystemLogs(SystemLogQuery query) {
        if (query.page() < 1 || query.pageSize() < 1 || query.pageSize() > 100) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界（page>=1, 1<=pageSize<=100）");
        }
        if (query.from() != null && query.to() != null && query.from().isAfter(query.to())) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "起始时间 from 不能晚于截止时间 to");
        }
        MongoTemplate sync = syncMongoProvider.getIfAvailable();
        if (sync == null) {
            throw new BusinessException(BusinessErrorCode.LOG_STORE_UNAVAILABLE, "MongoDB 日志存储暂不可用");
        }
        try {
            List<Criteria> filters = new ArrayList<>();
            if (query.traceId() != null && !query.traceId().isBlank()) {
                filters.add(Criteria.where("traceId").is(query.traceId().trim()));
            }
            if (query.systemCode() != null && !query.systemCode().isBlank()) {
                filters.add(Criteria.where("systemCode").is(query.systemCode().trim()));
            }
            if (query.from() != null || query.to() != null) {
                Criteria time = Criteria.where("occurredAt");
                if (query.from() != null) {
                    time = time.gte(query.from());
                }
                if (query.to() != null) {
                    time = time.lte(query.to());
                }
                filters.add(time);
            }
            boolean security = "SECURITY".equalsIgnoreCase(query.logCategory());
            if (security) {
                if (query.eventType() != null && !query.eventType().isBlank()) {
                    filters.add(Criteria.where("eventType").is(query.eventType().trim()));
                }
            } else {
                if (query.outcome() != null && !query.outcome().isBlank()) {
                    filters.add(Criteria.where("outcome").is(query.outcome().trim()));
                }
                if (query.minDurationMs() != null && query.minDurationMs() > 0) {
                    filters.add(Criteria.where("durationMs").gte(query.minDurationMs()));
                }
            }
            Query mongoQuery = new Query();
            if (!filters.isEmpty()) {
                mongoQuery.addCriteria(new Criteria().andOperator(filters));
            }
            Class<?> docClass = security ? SecurityLogDoc.class : OperationLogDoc.class;
            long total = sync.count(mongoQuery, docClass);
            mongoQuery.with(Sort.by(Sort.Direction.DESC, "occurredAt"))
                    .with(PageRequest.of(query.page() - 1, query.pageSize()));
            List<Map<String, Object>> items = new ArrayList<>();
            if (security) {
                for (SecurityLogDoc d : sync.find(mongoQuery, SecurityLogDoc.class)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", d.id());
                    m.put("traceId", d.traceId());
                    m.put("backendStrategy", d.backendStrategy());
                    m.put("eventType", d.eventType());
                    m.put("severity", d.severity());
                    m.put("systemCode", d.systemCode());
                    m.put("actorSubject", d.actorSubject());
                    m.put("targetTable", d.targetTable());
                    m.put("targetKey", d.targetKey());
                    m.put("detail", d.detail());
                    m.put("occurredAt", d.occurredAt());
                    items.add(m);
                }
            } else {
                for (OperationLogDoc d : sync.find(mongoQuery, OperationLogDoc.class)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", d.id());
                    m.put("traceId", d.traceId());
                    m.put("backendStrategy", d.backendStrategy());
                    m.put("spanLayer", d.spanLayer());
                    m.put("systemCode", d.systemCode());
                    m.put("httpMethod", d.httpMethod());
                    m.put("pathTemplate", d.pathTemplate());
                    m.put("actorSubject", d.actorSubject());
                    m.put("className", d.className());
                    m.put("methodName", d.methodName());
                    m.put("durationMs", d.durationMs());
                    m.put("outcome", d.outcome());
                    m.put("httpStatus", d.httpStatus());
                    m.put("errorCode", d.errorCode());
                    m.put("exceptionSimpleName", d.exceptionSimpleName());
                    m.put("occurredAt", d.occurredAt());
                    items.add(m);
                }
            }
            return new SystemLogPage(query.page(), query.pageSize(), total, items);
        } catch (RuntimeException ex) {
            throw new BusinessException(BusinessErrorCode.LOG_STORE_UNAVAILABLE, "查询 MongoDB 日志集合失败");
        }
    }

    /**
     * 过滤并脱敏审计前后快照映射中的敏感键名（如口令、令牌、密钥相关字段统一替换为 {@code [REDACTED]}）。
     *
     * @param raw 原始快照映射
     * @return 脱敏后的安全映射副本
     */
    private static Map<String, Object> sanitizeMap(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> cleaned = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String keyNorm = e.getKey() == null ? "" : e.getKey().replaceAll("[_\\-]", "").toLowerCase();
            if (FORBIDDEN_SENSITIVE_KEYS.contains(keyNorm)) {
                cleaned.put(e.getKey(), "[REDACTED]");
            } else {
                cleaned.put(e.getKey(), e.getValue());
            }
        }
        return cleaned;
    }

    private static final Pattern BEARER_PATTERN = Pattern.compile("Bearer\\s+[A-Za-z0-9\\-._~+/]+=*");

    /**
     * 对自由文本描述中可能出现的 {@code Bearer <token>} 凭据串执行正则掩码脱敏。
     *
     * @param detail 原始详情文本
     * @return 脱敏后的安全文本
     */
    private static String sanitizeText(String detail) {
        if (detail == null) {
            return null;
        }
        return BEARER_PATTERN.matcher(detail).replaceAll("Bearer [REDACTED]");
    }
}
