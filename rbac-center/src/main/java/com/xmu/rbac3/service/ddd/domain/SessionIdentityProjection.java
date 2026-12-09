package com.xmu.rbac3.service.ddd.domain;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * DDD 领域认证快照投影值对象（零框架依赖）。
 */
public record SessionIdentityProjection(
        long userId,
        String subject,
        long sessionId,
        String systemCode,
        long sessionVersion,
        boolean conflict,
        List<String> effectiveRoles,
        List<String> effectiveUiPermissions,
        List<String> effectiveApiOperations
) {
    /**
     * 防御性复制会话投影中的角色与权限列表。
     */
    public SessionIdentityProjection {
        effectiveRoles = List.copyOf(effectiveRoles);
        effectiveUiPermissions = List.copyOf(effectiveUiPermissions);
        effectiveApiOperations = List.copyOf(effectiveApiOperations);
    }

    /**
     * 合并当前受众系统有效 UI 短码与映射推导出的后端 API {@code operationId} 并集。
     *
     * <p>职责：为 {@code GET /auth/me} 产出有序去重的统一权限短码列表。
     * <p>GRASP：信息专家（Information Expert）。由同时持有有效 UI 权限和有效 API 操作集合的投影值对象自行产出合并视图。
     *
     * @return 有效 UI 与有效 API 的去重合并列表
     */
    public List<String> mergedPermissions() {
        Set<String> merged = new LinkedHashSet<>(effectiveUiPermissions);
        merged.addAll(effectiveApiOperations);
        return List.copyOf(merged);
    }
}
