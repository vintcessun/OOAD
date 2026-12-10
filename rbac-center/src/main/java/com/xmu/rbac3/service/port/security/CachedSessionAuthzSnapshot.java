package com.xmu.rbac3.service.port.security;

import java.util.List;

/**
 * 可序列化存入作用域版本化缓存的纯数据会话授权快照契约（不含任何框架或基础设施对象引用）。
 *
 * <p>包含已展开的 {@code effectiveRoleIds} 与 {@code effectiveRoleCodes}，使入口过滤链可直接构建操作者委派上界而无需再次全表查询角色字典。
 */
public record CachedSessionAuthzSnapshot(
        long userId,
        String subject,
        String username,
        String decryptedName,
        long sessionId,
        String systemCode,
        long sessionVersion,
        boolean conflict,
        List<String> conflictReasons,
        List<Long> activatableDirectRoleIds,
        List<Long> activeDirectRoleIds,
        List<Long> effectiveRoleIds,
        List<String> effectiveRoleCodes,
        List<String> effectiveUiCodes,
        List<String> effectiveApiOperationIds
) {
    /**
     * 对会话授权快照中的全部列表字段执行不可变防御性拷贝。
     */
    public CachedSessionAuthzSnapshot {
        conflictReasons = conflictReasons == null ? List.of() : List.copyOf(conflictReasons);
        activatableDirectRoleIds = activatableDirectRoleIds == null ? List.of() : List.copyOf(activatableDirectRoleIds);
        activeDirectRoleIds = activeDirectRoleIds == null ? List.of() : List.copyOf(activeDirectRoleIds);
        effectiveRoleIds = effectiveRoleIds == null ? List.of() : List.copyOf(effectiveRoleIds);
        effectiveRoleCodes = effectiveRoleCodes == null ? List.of() : List.copyOf(effectiveRoleCodes);
        effectiveUiCodes = effectiveUiCodes == null ? List.of() : List.copyOf(effectiveUiCodes);
        effectiveApiOperationIds = effectiveApiOperationIds == null ? List.of() : List.copyOf(effectiveApiOperationIds);
    }
}
