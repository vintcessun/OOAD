package com.xmu.rbac3.service.shared.model;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.Locale;

/**
 * 纯领域用户账号生命周期状态枚举（消除领域模型内的字符串状态比较）。
 */
public enum AccountStatus {
    ACTIVE,
    DISABLED,
    SUSPENDED,
    DELETED;

    /**
     * 判断当前账号是否处于允许登录与业务操作的 {@link #ACTIVE} 活动态。
     *
     * @return 活动态返回 {@code true}
     */
    public boolean isActive() {
        return this == ACTIVE;
    }

    /**
     * 将持久化列值安全解析为强类型 {@link AccountStatus} 枚举。
     *
     * @param raw 数据库状态列字符串
     * @return 对应的账号状态枚举
     */
    public static AccountStatus fromPersistence(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "用户状态字段缺失");
        }
        try {
            return AccountStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "非法持久化用户状态: " + raw);
        }
    }
}
