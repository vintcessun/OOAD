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

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public String getSourceSystemCode() { return sourceSystemCode; }
    public void setSourceSystemCode(String sourceSystemCode) { this.sourceSystemCode = sourceSystemCode; }
    public String getOrigin() { return origin; }
    public void setOrigin(String origin) { this.origin = origin; }
    public Long getActorId() { return actorId; }
    public void setActorId(Long actorId) { this.actorId = actorId; }
    public String getActorSubject() { return actorSubject; }
    public void setActorSubject(String actorSubject) { this.actorSubject = actorSubject; }
    public String getActorNameCiphertext() { return actorNameCiphertext; }
    public void setActorNameCiphertext(String actorNameCiphertext) { this.actorNameCiphertext = actorNameCiphertext; }
    public String getActorNameNonce() { return actorNameNonce; }
    public void setActorNameNonce(String actorNameNonce) { this.actorNameNonce = actorNameNonce; }
    public String getPiiKeyVersion() { return piiKeyVersion; }
    public void setPiiKeyVersion(String piiKeyVersion) { this.piiKeyVersion = piiKeyVersion; }
    public String getActorRolesJson() { return actorRolesJson; }
    public void setActorRolesJson(String actorRolesJson) { this.actorRolesJson = actorRolesJson; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public String getObjectType() { return objectType; }
    public void setObjectType(String objectType) { this.objectType = objectType; }
    public String getObjectId() { return objectId; }
    public void setObjectId(String objectId) { this.objectId = objectId; }
    public String getTermId() { return termId; }
    public void setTermId(String termId) { this.termId = termId; }
    public String getCourseId() { return courseId; }
    public void setCourseId(String courseId) { this.courseId = courseId; }
    public String getClassId() { return classId; }
    public void setClassId(String classId) { this.classId = classId; }
    public String getTarget() { return target; }
    public void setTarget(String target) { this.target = target; }
    public String getBeforeJson() { return beforeJson; }
    public void setBeforeJson(String beforeJson) { this.beforeJson = beforeJson; }
    public String getAfterJson() { return afterJson; }
    public void setAfterJson(String afterJson) { this.afterJson = afterJson; }
    public String getResult() { return result; }
    public void setResult(String result) { this.result = result; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
    public String getPayloadHash() { return payloadHash; }
    public void setPayloadHash(String payloadHash) { this.payloadHash = payloadHash; }
    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant occurredAt) { this.occurredAt = occurredAt; }
}
