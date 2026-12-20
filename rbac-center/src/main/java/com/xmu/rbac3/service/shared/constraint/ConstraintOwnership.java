package com.xmu.rbac3.service.shared.constraint;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.Set;

/** 归属只决定配置位置，动态规则仍按会话计算。 */
public final class ConstraintOwnership {
    public static final String GLOBAL = "_global";
    public static final long GLOBAL_ID = 0L;
    private static final Set<String> GLOBAL_SCOPES =
            Set.of("ROLE_HOLDER_COUNT", "USER_ROLE_COUNT", "SSD", "STATIC_CO");

    private ConstraintOwnership() {}

    public static void requireScope(long ownerId, String scope) {
        if ((ownerId == GLOBAL_ID) != GLOBAL_SCOPES.contains(scope)) {
            throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION,
                    scope + (GLOBAL_SCOPES.contains(scope) ? " 仅允许在全局配置" : " 仅允许在具体业务系统配置"));
        }
    }
}
