package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** 对应 {@code sys_constraint_rule} 表（开放 scope 字符串支持 OCP 扩展）。 */
@Entity
@Table(name = "sys_constraint_rule")
public class ConstraintRuleEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "system_id", nullable = false)
    private long systemId;

    @Column(nullable = false, length = 64)
    private String code;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(length = 500)
    private String description;

    @Column(nullable = false, length = 24)
    private String dimension;

    @Column(nullable = false, length = 24)
    private String kind;

    @Column(nullable = false, length = 40)
    private String scope;

    @Column(name = "min_count")
    private Integer minCount;

    @Column(name = "max_count")
    private Integer maxCount;

    @Column(nullable = false, length = 16)
    private String status;

    @Version
    @Column(nullable = false)
    private long version;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(Long id) { this.id = id; }
    /** 读取持久化属性 {@code systemId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getSystemId() { return systemId; }
    /** 设置持久化属性 {@code systemId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setSystemId(long systemId) { this.systemId = systemId; }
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
    /** 读取持久化属性 {@code dimension}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getDimension() { return dimension; }
    /** 设置持久化属性 {@code dimension}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setDimension(String dimension) { this.dimension = dimension; }
    /** 读取持久化属性 {@code kind}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getKind() { return kind; }
    /** 设置持久化属性 {@code kind}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setKind(String kind) { this.kind = kind; }
    /** 读取持久化属性 {@code scope}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getScope() { return scope; }
    /** 设置持久化属性 {@code scope}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setScope(String scope) { this.scope = scope; }
    /** 读取持久化属性 {@code minCount}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Integer getMinCount() { return minCount; }
    /** 设置持久化属性 {@code minCount}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMinCount(Integer minCount) { this.minCount = minCount; }
    /** 读取持久化属性 {@code maxCount}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Integer getMaxCount() { return maxCount; }
    /** 设置持久化属性 {@code maxCount}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMaxCount(Integer maxCount) { this.maxCount = maxCount; }
    /** 读取持久化属性 {@code status}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getStatus() { return status; }
    /** 设置持久化属性 {@code status}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setStatus(String status) { this.status = status; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
}
