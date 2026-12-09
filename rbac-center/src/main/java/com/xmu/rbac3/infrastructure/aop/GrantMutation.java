package com.xmu.rbac3.infrastructure.aop;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式授权变更收尾注解（落实审查红线 3：消除各写方法末尾重复手写审计、缓存清理与最后超管检查）。
 *
 * <p>{@code checkLastAdmin = true} 仅允许标注在缩权、删边、停用、启用冲突约束等可能使最后一位有效 {@code SUPER_ADMIN}
 * 丧失可操作资格的方法上；新建、加继承边等扩权操作固定为 {@code false}。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface GrantMutation {

    String eventType();

    String objectType() default "RBAC_GRANT";

    boolean checkLastAdmin() default false;
}
