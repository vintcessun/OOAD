package com.xmu.rbac3.infrastructure.aop;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 当前写事务内供 {@code GrantMutationAspect} 采集目标业务标识与脱敏前后值摘要的线程内上下文。
 */
public final class GrantMutationContext {

    private static final ThreadLocal<MutationAuditPayload> HOLDER = new ThreadLocal<>();

    public record MutationAuditPayload(
            String objectId,
            String targetSummary,
            Map<String, Object> beforeSnapshot,
            Map<String, Object> afterSnapshot
    ) {
    }

    private GrantMutationContext() {}

    /**
     * 责任：在当前写事务业务流程中登记即将落入同事务 {@code sys_audit_log} 的审计目标与前后快照。
     */
    public static void record(
            String objectId,
            String targetSummary,
            Map<String, Object> before,
            Map<String, Object> after) {
        HOLDER.set(new MutationAuditPayload(
                objectId,
                targetSummary,
                before == null ? Map.of() : new LinkedHashMap<>(before),
                after == null ? Map.of() : new LinkedHashMap<>(after)));
    }

    public static MutationAuditPayload consume() {
        MutationAuditPayload payload = HOLDER.get();
        HOLDER.remove();
        return payload;
    }

    public static void clear() {
        HOLDER.remove();
    }
}
