package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** 对应 {@code sys_api_operation} 表。 */
@Entity
@Table(name = "sys_api_operation")
public class ApiOperationEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "system_id", nullable = false)
    private long systemId;

    @Column(name = "operation_id", nullable = false, length = 128)
    private String operationId;

    @Column(nullable = false, length = 16)
    private String method;

    @Column(name = "path_template", nullable = false, length = 500)
    private String pathTemplate;

    @Column(name = "access_policy", nullable = false, length = 32)
    private String accessPolicy;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "protected_core", nullable = false)
    private boolean protectedCore;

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
    /** 读取持久化属性 {@code operationId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getOperationId() { return operationId; }
    /** 设置持久化属性 {@code operationId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setOperationId(String operationId) { this.operationId = operationId; }
    /** 读取持久化属性 {@code method}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getMethod() { return method; }
    /** 设置持久化属性 {@code method}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMethod(String method) { this.method = method; }
    /** 读取持久化属性 {@code pathTemplate}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getPathTemplate() { return pathTemplate; }
    /** 设置持久化属性 {@code pathTemplate}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setPathTemplate(String pathTemplate) { this.pathTemplate = pathTemplate; }
    /** 读取持久化属性 {@code accessPolicy}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getAccessPolicy() { return accessPolicy; }
    /** 设置持久化属性 {@code accessPolicy}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setAccessPolicy(String accessPolicy) { this.accessPolicy = accessPolicy; }
    /** 读取持久化属性 {@code enabled}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public boolean isEnabled() { return enabled; }
    /** 设置持久化属性 {@code enabled}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    /** 读取持久化属性 {@code protectedCore}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public boolean isProtectedCore() { return protectedCore; }
    /** 设置持久化属性 {@code protectedCore}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setProtectedCore(boolean protectedCore) { this.protectedCore = protectedCore; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
}
