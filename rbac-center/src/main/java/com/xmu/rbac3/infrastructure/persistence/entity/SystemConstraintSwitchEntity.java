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

        public IdKey() {}

        public IdKey(Long systemId, String category) {
            this.systemId = systemId;
            this.category = category;
        }

        public Long getSystemId() { return systemId; }
        public void setSystemId(Long systemId) { this.systemId = systemId; }
        public String getCategory() { return category; }
        public void setCategory(String category) { this.category = category; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof IdKey that)) return false;
            return Objects.equals(systemId, that.systemId) && Objects.equals(category, that.category);
        }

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

    public IdKey getId() { return id; }
    public void setId(IdKey id) { this.id = id; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
}
