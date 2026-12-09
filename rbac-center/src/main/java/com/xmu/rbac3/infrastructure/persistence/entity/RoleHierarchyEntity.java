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

        public EdgeKey() {}

        public EdgeKey(Long seniorRoleId, Long juniorRoleId) {
            this.seniorRoleId = seniorRoleId;
            this.juniorRoleId = juniorRoleId;
        }

        public Long getSeniorRoleId() { return seniorRoleId; }
        public void setSeniorRoleId(Long seniorRoleId) { this.seniorRoleId = seniorRoleId; }
        public Long getJuniorRoleId() { return juniorRoleId; }
        public void setJuniorRoleId(Long juniorRoleId) { this.juniorRoleId = juniorRoleId; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof EdgeKey that)) return false;
            return Objects.equals(seniorRoleId, that.seniorRoleId) && Objects.equals(juniorRoleId, that.juniorRoleId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(seniorRoleId, juniorRoleId);
        }
    }

    @EmbeddedId
    private EdgeKey id;

    public RoleHierarchyEntity() {}

    public RoleHierarchyEntity(Long seniorRoleId, Long juniorRoleId) {
        this.id = new EdgeKey(seniorRoleId, juniorRoleId);
    }

    public EdgeKey getId() { return id; }
    public void setId(EdgeKey id) { this.id = id; }
}
