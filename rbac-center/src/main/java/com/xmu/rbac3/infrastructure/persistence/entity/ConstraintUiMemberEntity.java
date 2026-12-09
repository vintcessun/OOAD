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

        public UiMemberKey() {}

        public UiMemberKey(Long constraintId, Long uiResourceId) {
            this.constraintId = constraintId;
            this.uiResourceId = uiResourceId;
        }

        public Long getConstraintId() { return constraintId; }
        public void setConstraintId(Long constraintId) { this.constraintId = constraintId; }
        public Long getUiResourceId() { return uiResourceId; }
        public void setUiResourceId(Long uiResourceId) { this.uiResourceId = uiResourceId; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof UiMemberKey that)) return false;
            return Objects.equals(constraintId, that.constraintId) && Objects.equals(uiResourceId, that.uiResourceId);
        }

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

    public ConstraintUiMemberEntity() {}

    public ConstraintUiMemberEntity(Long constraintId, long systemId, Long uiResourceId, String memberRole) {
        this.id = new UiMemberKey(constraintId, uiResourceId);
        this.systemId = systemId;
        this.memberRole = memberRole;
    }

    public UiMemberKey getId() { return id; }
    public void setId(UiMemberKey id) { this.id = id; }
    public long getSystemId() { return systemId; }
    public void setSystemId(long systemId) { this.systemId = systemId; }
    public String getMemberRole() { return memberRole; }
    public void setMemberRole(String memberRole) { this.memberRole = memberRole; }
}
