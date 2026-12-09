package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 对应 {@code sys_audit_log} 表（兼容中心本地同事务审计与 course-project-mgt 外部幂等审计）。 */
@Entity
@Table(name = "sys_audit_log")
public class AuditLogEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "request_id", nullable = false, unique = true, length = 64)
    private String requestId;

    @Column(name = "source_system_code", nullable = false, length = 64)
    private String sourceSystemCode;

    @Column(nullable = false, length = 16)
    private String origin;

    @Column(name = "actor_id")
    private Long actorId;

    @Column(name = "actor_subject", length = 128)
    private String actorSubject;

    @Column(name = "actor_name_ciphertext", length = 1024)
    private String actorNameCiphertext;

    @Column(name = "actor_name_nonce", length = 32)
    private String actorNameNonce;

    @Column(name = "pii_key_version", length = 32)
    private String piiKeyVersion;

    @Column(name = "actor_roles_json", nullable = false, columnDefinition = "TEXT")
    private String actorRolesJson;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(name = "object_type", length = 64)
    private String objectType;

    @Column(name = "object_id", length = 128)
    private String objectId;

    @Column(name = "term_id", length = 128)
    private String termId;

    @Column(name = "course_id", length = 128)
    private String courseId;

    @Column(name = "class_id", length = 128)
    private String classId;

    @Column(nullable = false, length = 500)
    private String target;

    @Column(name = "before_json", columnDefinition = "TEXT")
    private String beforeJson;

    @Column(name = "after_json", columnDefinition = "TEXT")
    private String afterJson;

    @Column(nullable = false, length = 16)
    private String result;

    @Column(length = 255)
    private String reason;

    @Column(name = "trace_id", nullable = false, length = 64)
    private String traceId;

    @Column(name = "payload_hash", nullable = false, length = 64)
    private String payloadHash;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(Long id) { this.id = id; }
    /** 读取持久化属性 {@code requestId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getRequestId() { return requestId; }
    /** 设置持久化属性 {@code requestId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setRequestId(String requestId) { this.requestId = requestId; }
    /** 读取持久化属性 {@code sourceSystemCode}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getSourceSystemCode() { return sourceSystemCode; }
    /** 设置持久化属性 {@code sourceSystemCode}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setSourceSystemCode(String sourceSystemCode) { this.sourceSystemCode = sourceSystemCode; }
    /** 读取持久化属性 {@code origin}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getOrigin() { return origin; }
    /** 设置持久化属性 {@code origin}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setOrigin(String origin) { this.origin = origin; }
    /** 读取持久化属性 {@code actorId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getActorId() { return actorId; }
    /** 设置持久化属性 {@code actorId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setActorId(Long actorId) { this.actorId = actorId; }
    /** 读取持久化属性 {@code actorSubject}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getActorSubject() { return actorSubject; }
    /** 设置持久化属性 {@code actorSubject}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setActorSubject(String actorSubject) { this.actorSubject = actorSubject; }
    /** 读取持久化属性 {@code actorNameCiphertext}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getActorNameCiphertext() { return actorNameCiphertext; }
    /** 设置持久化属性 {@code actorNameCiphertext}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setActorNameCiphertext(String actorNameCiphertext) { this.actorNameCiphertext = actorNameCiphertext; }
    /** 读取持久化属性 {@code actorNameNonce}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getActorNameNonce() { return actorNameNonce; }
    /** 设置持久化属性 {@code actorNameNonce}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setActorNameNonce(String actorNameNonce) { this.actorNameNonce = actorNameNonce; }
    /** 读取持久化属性 {@code piiKeyVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getPiiKeyVersion() { return piiKeyVersion; }
    /** 设置持久化属性 {@code piiKeyVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setPiiKeyVersion(String piiKeyVersion) { this.piiKeyVersion = piiKeyVersion; }
    /** 读取持久化属性 {@code actorRolesJson}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getActorRolesJson() { return actorRolesJson; }
    /** 设置持久化属性 {@code actorRolesJson}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setActorRolesJson(String actorRolesJson) { this.actorRolesJson = actorRolesJson; }
    /** 读取持久化属性 {@code eventType}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getEventType() { return eventType; }
    /** 设置持久化属性 {@code eventType}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setEventType(String eventType) { this.eventType = eventType; }
    /** 读取持久化属性 {@code objectType}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getObjectType() { return objectType; }
    /** 设置持久化属性 {@code objectType}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setObjectType(String objectType) { this.objectType = objectType; }
    /** 读取持久化属性 {@code objectId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getObjectId() { return objectId; }
    /** 设置持久化属性 {@code objectId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setObjectId(String objectId) { this.objectId = objectId; }
    /** 读取持久化属性 {@code termId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getTermId() { return termId; }
    /** 设置持久化属性 {@code termId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setTermId(String termId) { this.termId = termId; }
    /** 读取持久化属性 {@code courseId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getCourseId() { return courseId; }
    /** 设置持久化属性 {@code courseId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setCourseId(String courseId) { this.courseId = courseId; }
    /** 读取持久化属性 {@code classId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getClassId() { return classId; }
    /** 设置持久化属性 {@code classId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setClassId(String classId) { this.classId = classId; }
    /** 读取持久化属性 {@code target}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getTarget() { return target; }
    /** 设置持久化属性 {@code target}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setTarget(String target) { this.target = target; }
    /** 读取持久化属性 {@code beforeJson}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getBeforeJson() { return beforeJson; }
    /** 设置持久化属性 {@code beforeJson}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setBeforeJson(String beforeJson) { this.beforeJson = beforeJson; }
    /** 读取持久化属性 {@code afterJson}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getAfterJson() { return afterJson; }
    /** 设置持久化属性 {@code afterJson}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setAfterJson(String afterJson) { this.afterJson = afterJson; }
    /** 读取持久化属性 {@code result}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getResult() { return result; }
    /** 设置持久化属性 {@code result}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setResult(String result) { this.result = result; }
    /** 读取持久化属性 {@code reason}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getReason() { return reason; }
    /** 设置持久化属性 {@code reason}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setReason(String reason) { this.reason = reason; }
    /** 读取持久化属性 {@code traceId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getTraceId() { return traceId; }
    /** 设置持久化属性 {@code traceId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setTraceId(String traceId) { this.traceId = traceId; }
    /** 读取持久化属性 {@code payloadHash}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getPayloadHash() { return payloadHash; }
    /** 设置持久化属性 {@code payloadHash}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setPayloadHash(String payloadHash) { this.payloadHash = payloadHash; }
    /** 读取持久化属性 {@code occurredAt}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getOccurredAt() { return occurredAt; }
    /** 设置持久化属性 {@code occurredAt}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }
}
