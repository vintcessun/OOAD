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

        public GrantKey() {}

        public GrantKey(Long systemId, Long roleId, Long uiResourceId) {
            this.systemId = systemId;
            this.roleId = roleId;
            this.uiResourceId = uiResourceId;
        }

        public Long getSystemId() { return systemId; }
        public void setSystemId(Long systemId) { this.systemId = systemId; }
        public Long getRoleId() { return roleId; }
        public void setRoleId(Long roleId) { this.roleId = roleId; }
        public Long getUiResourceId() { return uiResourceId; }
        public void setUiResourceId(Long uiResourceId) { this.uiResourceId = uiResourceId; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GrantKey that)) return false;
            return Objects.equals(systemId, that.systemId)
                    && Objects.equals(roleId, that.roleId)
                    && Objects.equals(uiResourceId, that.uiResourceId);
        }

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

    public GrantKey getId() { return id; }
    public void setId(GrantKey id) { this.id = id; }
    public Instant getGrantedAt() { return grantedAt; }
    public void setGrantedAt(Instant grantedAt) { this.grantedAt = grantedAt; }
    public String getIntegrityMac() { return integrityMac; }
    public void setIntegrityMac(String integrityMac) { this.integrityMac = integrityMac; }
    public String getMacKeyVersion() { return macKeyVersion; }
    public void setMacKeyVersion(String macKeyVersion) { this.macKeyVersion = macKeyVersion; }
}
