package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;

/** 对应 {@code sys_constraint_role_member} 表。 */
@Entity
@Table(name = "sys_constraint_role_member")
public class ConstraintRoleMemberEntity {

    @Embeddable
    public static class MemberKey implements Serializable {
        @Column(name = "constraint_id", nullable = false)
        private Long constraintId;

        @Column(name = "role_id", nullable = false)
        private Long roleId;

        /** 供 JPA 反射实例化 {@code MemberKey} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
        public MemberKey() {}

        /** 使用给定主键或关联列字段构造 {@code MemberKey} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
        public MemberKey(Long constraintId, Long roleId) {
            this.constraintId = constraintId;
            this.roleId = roleId;
        }

        /** 读取持久化属性 {@code constraintId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getConstraintId() { return constraintId; }
        /** 设置持久化属性 {@code constraintId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setConstraintId(Long constraintId) { this.constraintId = constraintId; }
        /** 读取持久化属性 {@code roleId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getRoleId() { return roleId; }
        /** 设置持久化属性 {@code roleId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setRoleId(Long roleId) { this.roleId = roleId; }

        /** 按联合主键全部组成字段比较值相等性（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MemberKey that)) return false;
            return Objects.equals(constraintId, that.constraintId) && Objects.equals(roleId, that.roleId);
        }

        /** 按联合主键全部组成字段计算哈希值（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public int hashCode() {
            return Objects.hash(constraintId, roleId);
        }
    }

    @EmbeddedId
    private MemberKey id;

    @Column(name = "member_role", nullable = false, length = 16)
    private String memberRole;

    /** 供 JPA 反射实例化 {@code ConstraintRoleMemberEntity} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
    public ConstraintRoleMemberEntity() {}

    /** 使用给定主键或关联列字段构造 {@code ConstraintRoleMemberEntity} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
    public ConstraintRoleMemberEntity(Long constraintId, Long roleId, String memberRole) {
        this.id = new MemberKey(constraintId, roleId);
        this.memberRole = memberRole;
    }

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public MemberKey getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(MemberKey id) { this.id = id; }
    /** 读取持久化属性 {@code memberRole}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getMemberRole() { return memberRole; }
    /** 设置持久化属性 {@code memberRole}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMemberRole(String memberRole) { this.memberRole = memberRole; }
}
