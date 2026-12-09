package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/** 对应 {@code sys_role_ui_resource} 表（带角色—权限关系 HMAC-SHA256 防篡改签名）。 */
@Entity
@Table(name = "sys_role_ui_resource")
public class RoleUiResourceEntity {

    @Embeddable
    public static class GrantKey implements Serializable {
        @Column(name = "system_id", nullable = false)
        private Long systemId;

        @Column(name = "role_id", nullable = false)
        private Long roleId;

        @Column(name = "ui_resource_id", nullable = false)
        private Long uiResourceId;

        /** 供 JPA 反射实例化 {@code GrantKey} 使用的无参构造器（持久化框架契约，未单独引入 GRASP 原则）。 */
        public GrantKey() {}

        /** 使用给定主键或关联列字段构造 {@code GrantKey} 持久化实例（实体便捷构造器，未单独引入 GRASP 原则）。 */
        public GrantKey(Long systemId, Long roleId, Long uiResourceId) {
            this.systemId = systemId;
            this.roleId = roleId;
            this.uiResourceId = uiResourceId;
        }

        /** 读取持久化属性 {@code systemId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getSystemId() { return systemId; }
        /** 设置持久化属性 {@code systemId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setSystemId(Long systemId) { this.systemId = systemId; }
        /** 读取持久化属性 {@code roleId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getRoleId() { return roleId; }
        /** 设置持久化属性 {@code roleId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setRoleId(Long roleId) { this.roleId = roleId; }
        /** 读取持久化属性 {@code uiResourceId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
        public Long getUiResourceId() { return uiResourceId; }
        /** 设置持久化属性 {@code uiResourceId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
        public void setUiResourceId(Long uiResourceId) { this.uiResourceId = uiResourceId; }

        /** 按联合主键全部组成字段比较值相等性（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GrantKey that)) return false;
            return Objects.equals(systemId, that.systemId)
                    && Objects.equals(roleId, that.roleId)
                    && Objects.equals(uiResourceId, that.uiResourceId);
        }

        /** 按联合主键全部组成字段计算哈希值（JPA 嵌入式主键契约，未单独引入 GRASP 原则）。 */
        @Override
        public int hashCode() {
            return Objects.hash(systemId, roleId, uiResourceId);
        }
    }

    @EmbeddedId
    private GrantKey id;

    @Column(name = "granted_at", nullable = false)
    private Instant grantedAt;

    @Column(name = "integrity_mac", nullable = false, length = 64)
    private String integrityMac;

    @Column(name = "mac_key_version", nullable = false, length = 32)
    private String macKeyVersion;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public GrantKey getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(GrantKey id) { this.id = id; }
    /** 读取持久化属性 {@code grantedAt}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getGrantedAt() { return grantedAt; }
    /** 设置持久化属性 {@code grantedAt}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setGrantedAt(Instant grantedAt) { this.grantedAt = grantedAt; }
    /** 读取持久化属性 {@code integrityMac}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getIntegrityMac() { return integrityMac; }
    /** 设置持久化属性 {@code integrityMac}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setIntegrityMac(String integrityMac) { this.integrityMac = integrityMac; }
    /** 读取持久化属性 {@code macKeyVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getMacKeyVersion() { return macKeyVersion; }
    /** 设置持久化属性 {@code macKeyVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMacKeyVersion(String macKeyVersion) { this.macKeyVersion = macKeyVersion; }
}
