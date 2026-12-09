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

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public long getSystemId() { return systemId; }
    public void setSystemId(long systemId) { this.systemId = systemId; }
    public String getOperationId() { return operationId; }
    public void setOperationId(String operationId) { this.operationId = operationId; }
    public String getMethod() { return method; }
    public void setMethod(String method) { this.method = method; }
    public String getPathTemplate() { return pathTemplate; }
    public void setPathTemplate(String pathTemplate) { this.pathTemplate = pathTemplate; }
    public String getAccessPolicy() { return accessPolicy; }
    public void setAccessPolicy(String accessPolicy) { this.accessPolicy = accessPolicy; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isProtectedCore() { return protectedCore; }
    public void setProtectedCore(boolean protectedCore) { this.protectedCore = protectedCore; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
}
