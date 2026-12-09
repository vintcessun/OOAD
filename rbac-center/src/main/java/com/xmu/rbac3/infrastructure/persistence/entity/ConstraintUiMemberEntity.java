package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;

/** 对应 {@code sys_constraint_ui_member} 表（含同系统复合外键 system_id）。 */
@Entity
@Table(name = "sys_constraint_ui_member")
public class ConstraintUiMemberEntity {

    @Embeddable
    public static class UiMemberKey implements Serializable {
        @Column(name = "constraint_id", nullable = false)
        private Long constraintId;

        @Column(name = "ui_resource_id", nullable = false)
        private Long uiResourceId;

        /** 供 JPA 反射实例化 {@code UiMemberKey} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
        public UiMemberKey() {}

        /** 使用给定主键或关联列字段构造 {@code UiMemberKey} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
        public UiMemberKey(Long constraintId, Long uiResourceId) {
            this.constraintId = constraintId;
            this.uiResourceId = uiResourceId;
        }

        /** 读取持久化属性 {@code constraintId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getConstraintId() { return constraintId; }
        /** 设置持久化属性 {@code constraintId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setConstraintId(Long constraintId) { this.constraintId = constraintId; }
        /** 读取持久化属性 {@code uiResourceId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getUiResourceId() { return uiResourceId; }
        /** 设置持久化属性 {@code uiResourceId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setUiResourceId(Long uiResourceId) { this.uiResourceId = uiResourceId; }

        /** 按联合主键全部组成字段比较值相等性（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof UiMemberKey that)) return false;
            return Objects.equals(constraintId, that.constraintId) && Objects.equals(uiResourceId, that.uiResourceId);
        }

        /** 按联合主键全部组成字段计算哈希值（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public int hashCode() {
            return Objects.hash(constraintId, uiResourceId);
        }
    }

    @EmbeddedId
    private UiMemberKey id;

    @Column(name = "system_id", nullable = false)
    private long systemId;

    @Column(name = "member_role", nullable = false, length = 16)
    private String memberRole;

    /** 供 JPA 反射实例化 {@code ConstraintUiMemberEntity} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
    public ConstraintUiMemberEntity() {}

    /** 使用给定主键或关联列字段构造 {@code ConstraintUiMemberEntity} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
    public ConstraintUiMemberEntity(Long constraintId, long systemId, Long uiResourceId, String memberRole) {
        this.id = new UiMemberKey(constraintId, uiResourceId);
        this.systemId = systemId;
        this.memberRole = memberRole;
    }

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public UiMemberKey getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(UiMemberKey id) { this.id = id; }
    /** 读取持久化属性 {@code systemId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getSystemId() { return systemId; }
    /** 设置持久化属性 {@code systemId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setSystemId(long systemId) { this.systemId = systemId; }
    /** 读取持久化属性 {@code memberRole}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getMemberRole() { return memberRole; }
    /** 设置持久化属性 {@code memberRole}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMemberRole(String memberRole) { this.memberRole = memberRole; }
}
