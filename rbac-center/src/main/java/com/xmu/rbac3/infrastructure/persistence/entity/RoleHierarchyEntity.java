package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;

/** 对应 {@code sys_role_hierarchy} 表（无 system_id 的全局跨系统继承 DAG）。 */
@Entity
@Table(name = "sys_role_hierarchy")
public class RoleHierarchyEntity {

    @Embeddable
    public static class EdgeKey implements Serializable {
        @Column(name = "senior_role_id", nullable = false)
        private Long seniorRoleId;

        @Column(name = "junior_role_id", nullable = false)
        private Long juniorRoleId;

        /** 供 JPA 反射实例化 {@code EdgeKey} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
        public EdgeKey() {}

        /** 使用给定主键或关联列字段构造 {@code EdgeKey} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
        public EdgeKey(Long seniorRoleId, Long juniorRoleId) {
            this.seniorRoleId = seniorRoleId;
            this.juniorRoleId = juniorRoleId;
        }

        /** 读取持久化属性 {@code seniorRoleId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getSeniorRoleId() { return seniorRoleId; }
        /** 设置持久化属性 {@code seniorRoleId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setSeniorRoleId(Long seniorRoleId) { this.seniorRoleId = seniorRoleId; }
        /** 读取持久化属性 {@code juniorRoleId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getJuniorRoleId() { return juniorRoleId; }
        /** 设置持久化属性 {@code juniorRoleId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setJuniorRoleId(Long juniorRoleId) { this.juniorRoleId = juniorRoleId; }

        /** 按联合主键全部组成字段比较值相等性（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof EdgeKey that)) return false;
            return Objects.equals(seniorRoleId, that.seniorRoleId) && Objects.equals(juniorRoleId, that.juniorRoleId);
        }

        /** 按联合主键全部组成字段计算哈希值（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public int hashCode() {
            return Objects.hash(seniorRoleId, juniorRoleId);
        }
    }

    @EmbeddedId
    private EdgeKey id;

    /** 供 JPA 反射实例化 {@code RoleHierarchyEntity} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
    public RoleHierarchyEntity() {}

    /** 使用给定主键或关联列字段构造 {@code RoleHierarchyEntity} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
    public RoleHierarchyEntity(Long seniorRoleId, Long juniorRoleId) {
        this.id = new EdgeKey(seniorRoleId, juniorRoleId);
    }

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public EdgeKey getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(EdgeKey id) { this.id = id; }
}
