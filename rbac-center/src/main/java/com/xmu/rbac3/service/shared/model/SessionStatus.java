package com.xmu.rbac3.service.shared.model;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.Locale;

/**
 * 纯领域用户会话生命周期状态枚举（消除领域聚合内的字符串状态比较）。
 */
public enum SessionStatus {
    ACTIVE,
    REVOKED;

    /**
     * 判断当前会话是否处于未撤销的 {@link #ACTIVE} 活跃态。
     *
     * @return 活跃态返回 {@code true}
     */
    public boolean isActive() {
        return this == ACTIVE;
    }

    /**
     * 将持久化列值安全解析为强类型 {@link SessionStatus} 枚举。
     *
     * @param raw 数据库会话状态列字符串
     * @return 对应的会话状态枚举
     */
    public static SessionStatus fromPersistence(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "会话状态字段缺失");
        }
        try {
            return SessionStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "非法持久化会话状态: " + raw);
        }
    }
}
