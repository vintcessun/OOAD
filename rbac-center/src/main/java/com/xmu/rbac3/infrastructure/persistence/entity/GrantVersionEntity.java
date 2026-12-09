package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 对应 {@code sys_grant_version} 表（固定 id=1，仅全局图与超管缩权协调使用）。 */
@Entity
@Table(name = "sys_grant_version")
public class GrantVersionEntity {
    @Id
    private Short id;

    @Column(nullable = false)
    private long version;

    public GrantVersionEntity() {}

    public GrantVersionEntity(Short id, long version) {
        this.id = id;
        this.version = version;
    }

    public Short getId() { return id; }
    public void setId(Short id) { this.id = id; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
}
