package com.xmu.rbac3.infrastructure.aop;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式“守护最后一位根部门可正常激活登录的超级管理员”底线校验注解（消除审查项 C04）。
 *
 * <p>仅标注在缩权、移除继承边、替换角色授权、新建/启用约束或切换系统约束开关等可能导致有效 {@code SUPER_ADMIN}
 * 丧失可操作资格的写方法上；在当前本地写事务提交前由 {@link OperableSuperAdminAspect} 强制核验。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface PreserveOperableSuperAdmin {
}
