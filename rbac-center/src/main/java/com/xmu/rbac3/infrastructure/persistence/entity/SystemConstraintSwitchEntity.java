package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.util.Objects;

/** 对应 {@code sys_system_constraint_switch} 表（每系统 6 条 RBAC2 约束开关）。 */
@Entity
@Table(name = "sys_system_constraint_switch")
public class SystemConstraintSwitchEntity {

    @Embeddable
    public static class IdKey implements Serializable {
        @Column(name = "system_id", nullable = false)
        private Long systemId;

        @Column(name = "category", nullable = false, length = 40)
        private String category;

        /** 供 JPA 反射实例化 {@code IdKey} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
        public IdKey() {}

        /** 使用给定主键或关联列字段构造 {@code IdKey} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
        public IdKey(Long systemId, String category) {
            this.systemId = systemId;
            this.category = category;
        }

        /** 读取持久化属性 {@code systemId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getSystemId() { return systemId; }
        /** 设置持久化属性 {@code systemId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setSystemId(Long systemId) { this.systemId = systemId; }
        /** 读取持久化属性 {@code category}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public String getCategory() { return category; }
        /** 设置持久化属性 {@code category}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setCategory(String category) { this.category = category; }

        /** 按联合主键全部组成字段比较值相等性（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof IdKey that)) return false;
            return Objects.equals(systemId, that.systemId) && Objects.equals(category, that.category);
        }

        /** 按联合主键全部组成字段计算哈希值（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public int hashCode() {
            return Objects.hash(systemId, category);
        }
    }

    @EmbeddedId
    private IdKey id;

    @Column(nullable = false)
    private boolean enabled;

    @Version
    @Column(nullable = false)
    private long version;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public IdKey getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(IdKey id) { this.id = id; }
    /** 读取持久化属性 {@code enabled}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public boolean isEnabled() { return enabled; }
    /** 设置持久化属性 {@code enabled}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
}
