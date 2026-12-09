package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.Objects;

/** 对应 {@code sys_session_active_role} 表（仅存储当前会话主动激活的直接指派角色）。 */
@Entity
@Table(name = "sys_session_active_role")
public class SessionActiveRoleEntity {

    @Embeddable
    public static class ActiveKey implements Serializable {
        @Column(name = "session_id", nullable = false)
        private Long sessionId;

        @Column(name = "role_id", nullable = false)
        private Long roleId;

        public ActiveKey() {}

        public ActiveKey(Long sessionId, Long roleId) {
            this.sessionId = sessionId;
            this.roleId = roleId;
        }

        public Long getSessionId() { return sessionId; }
        public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
        public Long getRoleId() { return roleId; }
        public void setRoleId(Long roleId) { this.roleId = roleId; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ActiveKey that)) return false;
            return Objects.equals(sessionId, that.sessionId) && Objects.equals(roleId, that.roleId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(sessionId, roleId);
        }
    }

    @EmbeddedId
    private ActiveKey id;

    public SessionActiveRoleEntity() {}

    public SessionActiveRoleEntity(Long sessionId, Long roleId) {
        this.id = new ActiveKey(sessionId, roleId);
    }

    public ActiveKey getId() { return id; }
    public void setId(ActiveKey id) { this.id = id; }
}
