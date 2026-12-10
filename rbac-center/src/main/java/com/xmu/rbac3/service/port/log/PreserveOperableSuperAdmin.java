package com.xmu.rbac3.service.port.log;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式“守护最后一位根部门可正常激活登录的超级管理员”底线校验契约注解（位于 {@code service.port.log} 契约层）。
 *
 * <p>仅标注在缩权、移除继承边、替换角色授权、新建/启用约束或切换系统约束开关等可能导致有效 {@code SUPER_ADMIN}
 * 丧失可操作资格的写方法上；在当前本地写事务提交前由基础设施切面统一调用纯业务底线策略核验。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface PreserveOperableSuperAdmin {
}
