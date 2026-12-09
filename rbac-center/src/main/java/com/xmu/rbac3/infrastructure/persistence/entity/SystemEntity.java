package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** 对应 {@code sys_system} 表。 */
@Entity
@Table(name = "sys_system")
public class SystemEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(name = "system_grant_version", nullable = false)
    private long systemGrantVersion;

    @Version
    @Column(nullable = false)
    private long version;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(Long id) { this.id = id; }
    /** 读取持久化属性 {@code code}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getCode() { return code; }
    /** 设置持久化属性 {@code code}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setCode(String code) { this.code = code; }
    /** 读取持久化属性 {@code name}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getName() { return name; }
    /** 设置持久化属性 {@code name}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setName(String name) { this.name = name; }
    /** 读取持久化属性 {@code status}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getStatus() { return status; }
    /** 设置持久化属性 {@code status}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setStatus(String status) { this.status = status; }
    /** 读取持久化属性 {@code systemGrantVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getSystemGrantVersion() { return systemGrantVersion; }
    /** 设置持久化属性 {@code systemGrantVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setSystemGrantVersion(long systemGrantVersion) { this.systemGrantVersion = systemGrantVersion; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
}
