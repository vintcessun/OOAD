package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.AuditLogJpaRepository;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.AuditLogViewEntry;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 本地关系库同事务 {@code sys_audit_log} 落库与事务提交后 MongoDB 审计读视图异步投影组件。
 *
 * <p>设计整改说明（消除审查项 H01）：专职负责业务成功审计的加密落库与 MongoDB 投影，
 * 彻底移除原审计写入方法中无条件清空 {@code CACHE_SYSTEM_META} 的隐藏缓存副作用。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class TransactionalAuditPersistenceSupport {

    private final AuditLogJpaRepository auditLogRepo;
    private final FieldEncryptionPort fieldEncryptionPort;
    private final OperationalLogPort operationalLogPort;
    private final CurrentOperatorProvider operatorProvider;
    private final ObjectMapper objectMapper;

    /**
     * 装配关系型审计表仓储、操作者姓名加密端口、MongoDB 投影端口、操作者上下文提供者与 JSON 序列化器。
     *
     * <p>职责：收拢审计落库与投影所需的专职依赖，不触碰任何业务缓存或权限表仓储。
     * <p>GRASP：高内聚（High Cohesion）与纯虚构（Pure Fabrication）。聚焦同事务审计持久化（{@code AUD-05}），
     * 不承担任何与审计记录无直接数据依赖的缓存清理职责。
     *
     * @param auditLogRepo        关系库审计日志 JPA 仓储
     * @param fieldEncryptionPort 操作者姓名快照 AES-256-GCM 加密端口
     * @param operationalLogPort  MongoDB 审计视图投影端口
     * @param operatorProvider    当前请求操作者上下文提供方
     * @param objectMapper        Jackson JSON 序列化器
     */
    public TransactionalAuditPersistenceSupport(
            AuditLogJpaRepository auditLogRepo,
            FieldEncryptionPort fieldEncryptionPort,
            OperationalLogPort operationalLogPort,
            CurrentOperatorProvider operatorProvider,
            ObjectMapper objectMapper) {
        this.auditLogRepo = auditLogRepo;
        this.fieldEncryptionPort = fieldEncryptionPort;
        this.operationalLogPort = operationalLogPort;
        this.operatorProvider = operatorProvider;
        this.objectMapper = objectMapper;
    }

    /**
     * 在当前本地数据库事务内写入一条 {@code SUCCESS} 业务审计记录至 {@code sys_audit_log}，并注册 {@code afterCommit} 投递 MongoDB 视图。
     *
     * <p>职责：加密操作者姓名快照、计算审计载荷 SHA-256 摘要并同事务持久化（若写审计失败则连同业务变更原子回滚），
     * 仅在数据库事务提交成功后向 MongoDB 投影读模型。
     * <p>GRASP：纯虚构（Pure Fabrication）与保护变化（Protected Variations）。将双存储（关系库权威落盘 + MongoDB 提交后投影）的一致性协调收拢在一处。
     *
     * @param eventType     审计事件类型编码
     * @param objectType    被操作业务对象类型
     * @param objectId      被操作业务对象标识
     * @param targetSummary 中文操作目标摘要
     * @param before        变更前关键字段快照
     * @param after         变更后关键字段快照
     */
    public void writeLocalSuccessAuditInCurrentTx(
            String eventType,
            String objectType,
            String objectId,
            String targetSummary,
            Map<String, Object> before,
            Map<String, Object> after) {
        OperatorContext actor = operatorProvider.currentOperatorOrNull();
        String requestId = UUID.randomUUID().toString();
        String traceId = MDC.get("traceId");
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        Instant now = Instant.now();
        AuditLogEntity entity = new AuditLogEntity();
        entity.setRequestId(requestId);
        entity.setSourceSystemCode(actor != null ? actor.audienceSystemCode() : "rbac-center");
        entity.setOrigin("INTERNAL");
        if (actor != null) {
            entity.setActorId(actor.userId());
            entity.setActorSubject(actor.subject());
            EncryptedField encName = fieldEncryptionPort.encryptAuditActorName(requestId, actor.decryptedName());
            if (encName != null) {
                entity.setActorNameCiphertext(encName.ciphertextBase64());
                entity.setActorNameNonce(encName.nonceBase64());
                entity.setPiiKeyVersion(encName.keyVersion());
            }
            entity.setActorRolesJson(toJson(actor.effectiveRoleCodes()));
        } else {
            entity.setActorRolesJson("[]");
        }
        entity.setEventType(eventType);
        entity.setObjectType(objectType);
        entity.setObjectId(objectId);
        entity.setTarget(targetSummary == null ? eventType : targetSummary);
        entity.setBeforeJson(before == null ? null : toJson(before));
        entity.setAfterJson(after == null ? null : toJson(after));
        entity.setResult("SUCCESS");
        entity.setTraceId(traceId);
        entity.setPayloadHash(sha256Hex(eventType + "|" + objectId + "|" + entity.getAfterJson()));
        entity.setOccurredAt(now);

        AuditLogEntity saved = auditLogRepo.save(entity);

        AuditLogViewEntry mongoView = new AuditLogViewEntry(
                requestId,
                saved.getId(),
                saved.getSourceSystemCode(),
                actor != null ? actor.userId() : null,
                actor != null ? actor.subject() : null,
                actor != null ? actor.decryptedName() : null,
                actor != null ? actor.effectiveRoleCodes() : List.of(),
                eventType,
                objectType,
                objectId,
                null,
                null,
                null,
                entity.getTarget(),
                before,
                after,
                "SUCCESS",
                traceId,
                now);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    operationalLogPort.projectAuditViewAfterCommit(mongoView);
                }
            });
        } else {
            operationalLogPort.projectAuditViewAfterCommit(mongoView);
        }
    }

    /**
     * 将任意前后值摘要对象序列化为 JSON 字符串，序列化异常时安全降级为空 JSON 对象。
     *
     * <p>职责：封装 Jackson 序列化受检异常，确保脱敏 Map/List 可稳定落入 {@code before_json}/{@code after_json} 列。
     *
     * @param value 待序列化的对象
     * @return JSON 字符串
     */
    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    /**
     * 计算输入字符串的十六进制 SHA-256 摘要，用于填充审计记录防篡改载荷哈希。
     *
     * <p>职责：生成审计载荷指纹供事后取证校验。
     *
     * @param input 待计算摘要的拼接文本
     * @return 64 位小写十六进制 SHA-256 字符串
     */
    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
