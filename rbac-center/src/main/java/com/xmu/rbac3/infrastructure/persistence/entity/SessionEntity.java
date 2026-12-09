package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/** 对应 {@code sys_session} 表。 */
@Entity
@Table(name = "sys_session")
public class SessionEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private long userId;

    @Column(name = "system_id", nullable = false)
    private long systemId;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Version
    @Column(nullable = false)
    private long version;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(Long id) { this.id = id; }
    /** 读取持久化属性 {@code userId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getUserId() { return userId; }
    /** 设置持久化属性 {@code userId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setUserId(long userId) { this.userId = userId; }
    /** 读取持久化属性 {@code systemId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getSystemId() { return systemId; }
    /** 设置持久化属性 {@code systemId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setSystemId(long systemId) { this.systemId = systemId; }
    /** 读取持久化属性 {@code status}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getStatus() { return status; }
    /** 设置持久化属性 {@code status}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setStatus(String status) { this.status = status; }
    /** 读取持久化属性 {@code expiresAt}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getExpiresAt() { return expiresAt; }
    /** 设置持久化属性 {@code expiresAt}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    /** 读取持久化属性 {@code createdAt}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getCreatedAt() { return createdAt; }
    /** 设置持久化属性 {@code createdAt}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
}
