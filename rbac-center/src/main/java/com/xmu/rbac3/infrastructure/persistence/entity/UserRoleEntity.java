package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 对应 {@code sys_user_role} 表（带关系 HMAC-SHA256 防篡改签名）。 */
@Entity
@Table(name = "sys_user_role")
public class UserRoleEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private long userId;

    @Column(name = "role_id", nullable = false)
    private long roleId;

    @Column(name = "assigned_by")
    private Long assignedBy;

    @Column(name = "assigned_at", nullable = false)
    private Instant assignedAt;

    @Column(name = "integrity_mac", nullable = false, length = 64)
    private String integrityMac;

    @Column(name = "mac_key_version", nullable = false, length = 32)
    private String macKeyVersion;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(Long id) { this.id = id; }
    /** 读取持久化属性 {@code userId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getUserId() { return userId; }
    /** 设置持久化属性 {@code userId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setUserId(long userId) { this.userId = userId; }
    /** 读取持久化属性 {@code roleId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getRoleId() { return roleId; }
    /** 设置持久化属性 {@code roleId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setRoleId(long roleId) { this.roleId = roleId; }
    /** 读取持久化属性 {@code assignedBy}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getAssignedBy() { return assignedBy; }
    /** 设置持久化属性 {@code assignedBy}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setAssignedBy(Long assignedBy) { this.assignedBy = assignedBy; }
    /** 读取持久化属性 {@code assignedAt}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getAssignedAt() { return assignedAt; }
    /** 设置持久化属性 {@code assignedAt}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setAssignedAt(Instant assignedAt) { this.assignedAt = assignedAt; }
    /** 读取持久化属性 {@code integrityMac}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getIntegrityMac() { return integrityMac; }
    /** 设置持久化属性 {@code integrityMac}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setIntegrityMac(String integrityMac) { this.integrityMac = integrityMac; }
    /** 读取持久化属性 {@code macKeyVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getMacKeyVersion() { return macKeyVersion; }
    /** 设置持久化属性 {@code macKeyVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMacKeyVersion(String macKeyVersion) { this.macKeyVersion = macKeyVersion; }
}
