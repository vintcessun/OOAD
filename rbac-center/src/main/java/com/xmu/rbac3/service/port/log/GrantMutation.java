package com.xmu.rbac3.service.port.log;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式写事务本地审计收尾契约注解（位于 {@code service.port.log} 契约层，消除业务层向 {@code infrastructure.aop} 的反向依赖）。
 *
 * <p>专职声明当前写用例需在同事务提交前落盘 {@code sys_audit_log}，不含任何布尔流程控制开关；
 * 涉及缩权、删继承边或启用冲突约束而需要守护最后一位有效 {@code SUPER_ADMIN} 的写用例，应显式叠加 {@link PreserveOperableSuperAdmin}。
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
