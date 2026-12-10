package com.xmu.rbac3.service.shared.model;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.Locale;

/**
 * 纯领域全局角色启停状态枚举（消除领域图模型内的字符串状态比较）。
 */
public enum RoleStatus {
    ENABLED,
    DISABLED;

    /**
     * 判断角色是否处于参与有效继承传导与会话激活的 {@link #ENABLED} 启用态。
     *
     * @return 启用态返回 {@code true}
     */
    public boolean isEnabled() {
        return this == ENABLED;
    }

    /**
     * 将持久化列值安全解析为强类型 {@link RoleStatus} 枚举。
     *
     * @param raw 数据库角色状态列字符串
     * @return 对应的角色状态枚举
     */
    public static RoleStatus fromPersistence(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "角色状态字段缺失");
        }
        try {
            return RoleStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "非法持久化角色状态: " + raw);
        }
    }
}
