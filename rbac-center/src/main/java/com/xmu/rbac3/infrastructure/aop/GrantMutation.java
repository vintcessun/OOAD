package com.xmu.rbac3.infrastructure.aop;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式写事务本地审计收尾注解（落实审查红线 3 与 C04 整改：专职负责同事务写 {@code sys_audit_log}，不含任何布尔流程控制开关）。
 *
 * <p>涉及缩权、删继承边或启用冲突约束而需要守护最后一位有效 {@code SUPER_ADMIN} 的写用例，
 * 应显式叠加独立注解 {@link PreserveOperableSuperAdmin}，不再通过本注解的布尔属性切换切面分支。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface GrantMutation {

    /**
     * 声明本次写操作对应的标准审计事件类型编码（如 {@code ROLE_HIERARCHY_EDGE_ADDED}）。
     *
     * @return 非空的审计事件类型编码
     */
    String eventType();

    /**
     * 声明本次写操作作用的业务对象类型（如 {@code ROLE_HIERARCHY}、{@code ROLE_UI_GRANT}、{@code USER}）。
     *
     * @return 审计目标对象类型标识
     */
    String objectType() default "RBAC_GRANT";
}
