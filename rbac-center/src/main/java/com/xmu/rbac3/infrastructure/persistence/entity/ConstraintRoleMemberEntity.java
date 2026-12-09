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

        public MemberKey() {}

        public MemberKey(Long constraintId, Long roleId) {
            this.constraintId = constraintId;
            this.roleId = roleId;
        }

        public Long getConstraintId() { return constraintId; }
        public void setConstraintId(Long constraintId) { this.constraintId = constraintId; }
        public Long getRoleId() { return roleId; }
        public void setRoleId(Long roleId) { this.roleId = roleId; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MemberKey that)) return false;
            return Objects.equals(constraintId, that.constraintId) && Objects.equals(roleId, that.roleId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(constraintId, roleId);
        }
    }

    @EmbeddedId
    private MemberKey id;

    @Column(name = "member_role", nullable = false, length = 16)
    private String memberRole;

    public ConstraintRoleMemberEntity() {}

    public ConstraintRoleMemberEntity(Long constraintId, Long roleId, String memberRole) {
        this.id = new MemberKey(constraintId, roleId);
        this.memberRole = memberRole;
    }

    public MemberKey getId() { return id; }
    public void setId(MemberKey id) { this.id = id; }
    public String getMemberRole() { return memberRole; }
    public void setMemberRole(String memberRole) { this.memberRole = memberRole; }
}
