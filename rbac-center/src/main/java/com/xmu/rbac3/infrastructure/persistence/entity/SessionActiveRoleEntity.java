package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;

/** 对应 {@code sys_session_active_role} 表（仅存储当前会话主动激活的直接指派角色）。 */
@Entity
@Table(name = "sys_session_active_role")
public class SessionActiveRoleEntity {

    @Embeddable
    public static class ActiveKey implements Serializable {
        @Column(name = "session_id", nullable = false)
        private Long sessionId;

        @Column(name = "role_id", nullable = false)
        private Long roleId;

        /** 供 JPA 反射实例化 {@code ActiveKey} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
        public ActiveKey() {}

        /** 使用给定主键或关联列字段构造 {@code ActiveKey} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
        public ActiveKey(Long sessionId, Long roleId) {
            this.sessionId = sessionId;
            this.roleId = roleId;
        }

        /** 读取持久化属性 {@code sessionId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getSessionId() { return sessionId; }
        /** 设置持久化属性 {@code sessionId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
        /** 读取持久化属性 {@code roleId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getRoleId() { return roleId; }
        /** 设置持久化属性 {@code roleId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setRoleId(Long roleId) { this.roleId = roleId; }

        /** 按联合主键全部组成字段比较值相等性（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ActiveKey that)) return false;
            return Objects.equals(sessionId, that.sessionId) && Objects.equals(roleId, that.roleId);
        }

        /** 按联合主键全部组成字段计算哈希值（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public int hashCode() {
            return Objects.hash(sessionId, roleId);
        }
    }

    @EmbeddedId
    private ActiveKey id;

    /** 供 JPA 反射实例化 {@code SessionActiveRoleEntity} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
    public SessionActiveRoleEntity() {}

    /** 使用给定主键或关联列字段构造 {@code SessionActiveRoleEntity} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
    public SessionActiveRoleEntity(Long sessionId, Long roleId) {
        this.id = new ActiveKey(sessionId, roleId);
    }

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public ActiveKey getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(ActiveKey id) { this.id = id; }
}
