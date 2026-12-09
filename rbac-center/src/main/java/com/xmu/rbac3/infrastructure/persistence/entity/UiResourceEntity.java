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

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public long getSystemId() { return systemId; }
    public void setSystemId(long systemId) { this.systemId = systemId; }
    public Long getParentId() { return parentId; }
    public void setParentId(Long parentId) { this.parentId = parentId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getFrontendName() { return frontendName; }
    public void setFrontendName(String frontendName) { this.frontendName = frontendName; }
    public String getLabelZh() { return labelZh; }
    public void setLabelZh(String labelZh) { this.labelZh = labelZh; }
    public String getFrontendPath() { return frontendPath; }
    public void setFrontendPath(String frontendPath) { this.frontendPath = frontendPath; }
    public String getDescriptionZh() { return descriptionZh; }
    public void setDescriptionZh(String descriptionZh) { this.descriptionZh = descriptionZh; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public boolean isProtectedCore() { return protectedCore; }
    public void setProtectedCore(boolean protectedCore) { this.protectedCore = protectedCore; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
}
