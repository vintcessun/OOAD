package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 对应 {@code sys_token_revocation} 表。 */
@Entity
@Table(name = "sys_token_revocation")
public class TokenRevocationEntity {
    @Id
    @Column(length = 128)
    private String jti;

    @Column(nullable = false, length = 128)
    private String subject;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** 读取持久化属性 {@code jti}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getJti() { return jti; }
    /** 设置持久化属性 {@code jti}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setJti(String jti) { this.jti = jti; }
    /** 读取持久化属性 {@code subject}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getSubject() { return subject; }
    /** 设置持久化属性 {@code subject}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setSubject(String subject) { this.subject = subject; }
    /** 读取持久化属性 {@code expiresAt}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getExpiresAt() { return expiresAt; }
    /** 设置持久化属性 {@code expiresAt}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    /** 读取持久化属性 {@code createdAt}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getCreatedAt() { return createdAt; }
    /** 设置持久化属性 {@code createdAt}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
