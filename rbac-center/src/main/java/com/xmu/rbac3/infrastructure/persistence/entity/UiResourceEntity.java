package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** 对应 {@code sys_ui_resource} 表。 */
@Entity
@Table(name = "sys_ui_resource")
public class UiResourceEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "system_id", nullable = false)
    private long systemId;

    @Column(name = "parent_id")
    private Long parentId;

    @Column(nullable = false, length = 16)
    private String type;

    @Column(nullable = false, length = 128)
    private String code;

    @Column(name = "frontend_name", length = 128)
    private String frontendName;

    @Column(name = "label_zh", nullable = false, length = 128)
    private String labelZh;

    @Column(name = "frontend_path", length = 255)
    private String frontendPath;

    @Column(name = "description_zh", nullable = false, length = 500)
    private String descriptionZh;

    @Column(nullable = false, length = 16)
    private String status;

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
    /** 读取持久化属性 {@code parentId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getParentId() { return parentId; }
    /** 设置持久化属性 {@code parentId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setParentId(Long parentId) { this.parentId = parentId; }
    /** 读取持久化属性 {@code type}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getType() { return type; }
    /** 设置持久化属性 {@code type}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setType(String type) { this.type = type; }
    /** 读取持久化属性 {@code code}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getCode() { return code; }
    /** 设置持久化属性 {@code code}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setCode(String code) { this.code = code; }
    /** 读取持久化属性 {@code frontendName}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getFrontendName() { return frontendName; }
    /** 设置持久化属性 {@code frontendName}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setFrontendName(String frontendName) { this.frontendName = frontendName; }
    /** 读取持久化属性 {@code labelZh}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getLabelZh() { return labelZh; }
    /** 设置持久化属性 {@code labelZh}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setLabelZh(String labelZh) { this.labelZh = labelZh; }
    /** 读取持久化属性 {@code frontendPath}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getFrontendPath() { return frontendPath; }
    /** 设置持久化属性 {@code frontendPath}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setFrontendPath(String frontendPath) { this.frontendPath = frontendPath; }
    /** 读取持久化属性 {@code descriptionZh}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getDescriptionZh() { return descriptionZh; }
    /** 设置持久化属性 {@code descriptionZh}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setDescriptionZh(String descriptionZh) { this.descriptionZh = descriptionZh; }
    /** 读取持久化属性 {@code status}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getStatus() { return status; }
    /** 设置持久化属性 {@code status}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setStatus(String status) { this.status = status; }
    /** 读取持久化属性 {@code protectedCore}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public boolean isProtectedCore() { return protectedCore; }
    /** 设置持久化属性 {@code protectedCore}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setProtectedCore(boolean protectedCore) { this.protectedCore = protectedCore; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
}
