package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** 对应 {@code sys_role} 表（全局角色 + {@code closure_version} 作用域缓存版本）。 */
@Entity
@Table(name = "sys_role")
public class RoleEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(length = 500)
    private String description;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(nullable = false)
    private boolean builtin;

    @Column(name = "closure_version", nullable = false)
    private long closureVersion;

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
    /** 读取持久化属性 {@code description}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getDescription() { return description; }
    /** 设置持久化属性 {@code description}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setDescription(String description) { this.description = description; }
    /** 读取持久化属性 {@code status}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getStatus() { return status; }
    /** 设置持久化属性 {@code status}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setStatus(String status) { this.status = status; }
    /** 读取持久化属性 {@code builtin}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public boolean isBuiltin() { return builtin; }
    /** 设置持久化属性 {@code builtin}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setBuiltin(boolean builtin) { this.builtin = builtin; }
    /** 读取持久化属性 {@code closureVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getClosureVersion() { return closureVersion; }
    /** 设置持久化属性 {@code closureVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setClosureVersion(long closureVersion) { this.closureVersion = closureVersion; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
}
