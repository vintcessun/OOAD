package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;

/** 对应 {@code sys_ui_api_mapping} 表。 */
@Entity
@Table(name = "sys_ui_api_mapping")
public class UiApiMappingEntity {

    @Embeddable
    public static class MappingKey implements Serializable {
        @Column(name = "system_id", nullable = false)
        private Long systemId;

        @Column(name = "ui_resource_id", nullable = false)
        private Long uiResourceId;

        @Column(name = "api_operation_id", nullable = false)
        private Long apiOperationId;

        /** 供 JPA 反射实例化 {@code MappingKey} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
        public MappingKey() {}

        /** 使用给定主键或关联列字段构造 {@code MappingKey} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
        public MappingKey(Long systemId, Long uiResourceId, Long apiOperationId) {
            this.systemId = systemId;
            this.uiResourceId = uiResourceId;
            this.apiOperationId = apiOperationId;
        }

        /** 读取持久化属性 {@code systemId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getSystemId() { return systemId; }
        /** 设置持久化属性 {@code systemId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setSystemId(Long systemId) { this.systemId = systemId; }
        /** 读取持久化属性 {@code uiResourceId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getUiResourceId() { return uiResourceId; }
        /** 设置持久化属性 {@code uiResourceId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setUiResourceId(Long uiResourceId) { this.uiResourceId = uiResourceId; }
        /** 读取持久化属性 {@code apiOperationId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getApiOperationId() { return apiOperationId; }
        /** 设置持久化属性 {@code apiOperationId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setApiOperationId(Long apiOperationId) { this.apiOperationId = apiOperationId; }

        /** 按联合主键全部组成字段比较值相等性（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MappingKey that)) return false;
            return Objects.equals(systemId, that.systemId)
                    && Objects.equals(uiResourceId, that.uiResourceId)
                    && Objects.equals(apiOperationId, that.apiOperationId);
        }

        /** 按联合主键全部组成字段计算哈希值（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public int hashCode() {
            return Objects.hash(systemId, uiResourceId, apiOperationId);
        }
    }

    @EmbeddedId
    private MappingKey id;

    /** 供 JPA 反射实例化 {@code UiApiMappingEntity} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
    public UiApiMappingEntity() {}

    /** 使用给定主键或关联列字段构造 {@code UiApiMappingEntity} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
    public UiApiMappingEntity(Long systemId, Long uiResourceId, Long apiOperationId) {
        this.id = new MappingKey(systemId, uiResourceId, apiOperationId);
    }

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public MappingKey getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(MappingKey id) { this.id = id; }
}
