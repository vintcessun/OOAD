package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.AuditLogJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.AuditLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.AuditLogViewEntry;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 本地关系库同事务 {@code sys_audit_log} 落库、外部业务系统 {@code requestId} 幂等审计写入与 MongoDB 审计读视图投影组件。
 *
 * <p>同时实现 {@link AuditLogPort} 供 {@code POST/GET /auth/audit-logs}（{@code EXT-03}）、{@code GET /api/v1/audit-logs}（{@code AUD-01}）
 * 与 {@code GET /integration/authorities} 跨三套设计范式一致复用。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class TransactionalAuditPersistenceSupport implements AuditLogPort {

    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final AuditLogJpaRepository auditLogRepo;
    private final UserJpaRepository userRepo;
    private final FieldEncryptionPort fieldEncryptionPort;
    private final OperationalLogPort operationalLogPort;
    private final CurrentOperatorProvider operatorProvider;
    private final SessionAuthzSnapshotPort sessionAuthzSnapshotPort;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate externalAuditTransaction;

    /**
     * 装配关系型审计表仓储、用户表仓储、操作者姓名加密端口、MongoDB 投影端口、操作者上下文提供者、会话快照端口与 JSON 序列化器。
     *
     * <p>职责：收拢本地同事务审计与外部接入系统幂等审计落库、解密查询及 MongoDB 投影所需的专职依赖，绝不触碰任何业务缓存淘汰。
     * <p>GRASP：高内聚（High Cohesion）与纯虚构（Pure Fabrication）。
     *
     * @param auditLogRepo             关系库审计日志 JPA 仓储
     * @param userRepo                 用户主表仓储（用于计算操作人当前 {@code deleted} 状态）
     * @param fieldEncryptionPort      操作者姓名快照 AES-256-GCM 加解密端口
     * @param operationalLogPort       MongoDB 审计视图投影端口
     * @param operatorProvider         当前请求操作者上下文提供方
     * @param sessionAuthzSnapshotPort 当前会话权限快照端口
     * @param objectMapper             Jackson JSON 序列化器
     * @param transactionManager       外部审计写入与冲突恢复使用的关系库事务管理器
     */
    public TransactionalAuditPersistenceSupport(
            AuditLogJpaRepository auditLogRepo,
            UserJpaRepository userRepo,
            FieldEncryptionPort fieldEncryptionPort,
            OperationalLogPort operationalLogPort,
            CurrentOperatorProvider operatorProvider,
            @Lazy SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager) {
        this.auditLogRepo = auditLogRepo;
        this.userRepo = userRepo;
        this.fieldEncryptionPort = fieldEncryptionPort;
        this.operationalLogPort = operationalLogPort;
        this.operatorProvider = operatorProvider;
        this.sessionAuthzSnapshotPort = sessionAuthzSnapshotPort;
        this.objectMapper = objectMapper;
        this.externalAuditTransaction = new TransactionTemplate(transactionManager);
        this.externalAuditTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 在当前本地数据库事务内写入一条 {@code SUCCESS} 业务审计记录至 {@code sys_audit_log}，并注册 {@code afterCommit} 投递 MongoDB 视图。
     *
     * <p>职责：加密操作者姓名快照、计算审计载荷 SHA-256 摘要并同事务持久化（若写审计失败则连同业务变更原子回滚），
     * 仅在数据库事务提交成功后向 MongoDB 投影读模型。
     * <p>GRASP：纯虚构（Pure Fabrication）与保护变化（Protected Variations）。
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
        String traceId = currentOrNewTraceId();
        Instant now = Instant.now();
        AuditLogEntity entity = new AuditLogEntity();
        entity.setRequestId(requestId);
        entity.setSourceSystemCode(actor != null ? actor.audienceSystemCode() : "rbac-center");
        entity.setOrigin("INTERNAL");
        populateActorSnapshot(entity, requestId, actor);
        entity.setEventType(eventType);
        entity.setObjectType(objectType);
        entity.setObjectId(objectId);
        entity.setTarget(targetSummary == null ? eventType : targetSummary);
        entity.setBeforeJson(before == null ? null : toJson(before));
        entity.setAfterJson(after == null ? null : toJson(after));
        entity.setResult("SUCCESS");
        entity.setTraceId(traceId);
        entity.setPayloadHash(computePayloadHash(
                entity.getSourceSystemCode(), eventType, objectType, objectId, entity.getTarget(),
                entity.getBeforeJson(), entity.getAfterJson()));
        entity.setOccurredAt(now);

        AuditLogEntity saved = auditLogRepo.save(entity);
        registerMongoAuditProjection(saved, actor != null ? actor.decryptedName() : null,
                actor != null ? actor.effectiveRoleCodes() : List.of(), before, after);
    }

    /**
     * 幂等写入外部业务系统（如 {@code course-project-management}）提交的审计事件（{@code EXT-03}）。
     *
     * <p>职责：校验必填 {@code requestId}/{@code type}/{@code target}，自动从 {@code (objectType, objectId)} 与 {@code before}/{@code after}
     * 提取 {@code termId}、{@code courseId}、{@code classId} 作用域标识；若相同 {@code requestId} 已落库且载荷指纹一致则安全幂等重放，
     * 若载荷被篡改不一致则抛出 {@link BusinessErrorCode#AUDIT_DUPLICATE_CONFLICT}。
     * <p>GRASP：信息专家（Information Expert）与纯虚构（Pure Fabrication）。
     *
     * @param command 外部幂等审计写入命令
     * @return 首次创建或幂等重放结果视图
     */
    @Override
    public ExternalAuditWriteOutcome writeExternalAuditIdempotent(ExternalAuditWriteCommand command) {
        if (command == null
                || isBlank(command.requestId())
                || isBlank(command.type())
                || isBlank(command.target())) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "审计请求 requestId、type、target 不能为空");
        }
        String requestId = command.requestId().trim();
        if (requestId.length() > 64) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "审计 requestId 长度不能超过 64 个字符");
        }
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        String sourceSystem = actor.audienceSystemCode();
        String beforeJson = command.before() == null ? null : toJson(command.before());
        String afterJson = command.after() == null ? null : toJson(command.after());
        String expectedHash = computePayloadHash(
                sourceSystem, command.type().trim(), command.objectType(), command.objectId(),
                command.target().trim(), beforeJson, afterJson);

        try {
            return externalAuditTransaction.execute(status -> auditLogRepo.findByRequestId(requestId)
                    .map(existing -> verifyReplayOrThrow(existing, expectedHash))
                    .orElseGet(() -> insertExternalAudit(command, requestId, actor, beforeJson, afterJson, expectedHash)));
        } catch (DataIntegrityViolationException writeFailure) {
            // The failed flush has rolled back. A new transaction can read the committed winner.
            return externalAuditTransaction.execute(status -> {
                AuditLogEntity winner = auditLogRepo.findByRequestId(requestId).orElseThrow(() -> writeFailure);
                return verifyReplayOrThrow(winner, expectedHash);
            });
        }
    }

    private ExternalAuditWriteOutcome insertExternalAudit(
            ExternalAuditWriteCommand command,
            String requestId,
            OperatorContext actor,
            String beforeJson,
            String afterJson,
            String expectedHash) {
        AuditLogEntity entity = new AuditLogEntity();
        entity.setRequestId(requestId);
        entity.setSourceSystemCode(actor.audienceSystemCode());
        entity.setOrigin("EXTERNAL");
        populateActorSnapshot(entity, requestId, actor);
        entity.setEventType(command.type().trim());
        entity.setObjectType(trimToNull(command.objectType()));
        entity.setObjectId(trimToNull(command.objectId()));
        entity.setTermId(extractScopeId("term", "termId", command.objectType(), command.objectId(), command.before(), command.after()));
        entity.setCourseId(extractScopeId("course", "courseId", command.objectType(), command.objectId(), command.before(), command.after()));
        entity.setClassId(extractScopeId("class", "classId", command.objectType(), command.objectId(), command.before(), command.after()));
        entity.setTarget(command.target().trim());
        entity.setBeforeJson(beforeJson);
        entity.setAfterJson(afterJson);
        entity.setResult("SUCCESS");
        entity.setTraceId(currentOrNewTraceId());
        entity.setPayloadHash(expectedHash);
        entity.setOccurredAt(Instant.now());

        AuditLogEntity saved = auditLogRepo.saveAndFlush(entity);
        registerMongoAuditProjection(saved, actor.decryptedName(), actor.effectiveRoleCodes(), command.before(), command.after());
        return new ExternalAuditWriteOutcome(AuditWriteDisposition.CREATED, toAuditLogItemView(saved));
    }

    /**
     * 分页查询权威审计日志，解密操作人姓名快照并动态关联用户当前逻辑删除状态（{@code EXT-03}、{@code AUD-01}）。
     *
     * <p>职责：校验分页边界（{@code page >= 1}、{@code 1 <= pageSize <= 100}）与时间区间合法性，按条件过滤并以发生时间倒序稳定分页。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param query 审计日志分页过滤参数
     * @return 分页审计日志视图
     */
    @Override
    @Transactional(readOnly = true)
    public AuditLogPageView queryAuditLogs(AuditLogSearchQuery query) {
        if (query.page() < 1 || query.pageSize() < 1 || query.pageSize() > 100) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数必须满足 page >= 1 且 1 <= pageSize <= 100");
        }
        if (query.from() != null && query.to() != null && query.from().isAfter(query.to())) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "起始时间 from 不能晚于结束时间 to");
        }

        List<AuditLogEntity> all = auditLogRepo.findAll();
        all.sort(Comparator.comparing(AuditLogEntity::getOccurredAt).reversed()
                .thenComparing(Comparator.comparing(AuditLogEntity::getId).reversed()));

        String actorKeyword = query.actor() == null ? null : query.actor().trim().toLowerCase(Locale.ROOT);
        String targetKeyword = query.target() == null ? null : query.target().trim().toLowerCase(Locale.ROOT);
        List<AuditLogItemView> matched = new ArrayList<>();
        for (AuditLogEntity row : all) {
            if (!isBlank(query.sourceSystemCode()) && !query.sourceSystemCode().equals(row.getSourceSystemCode())) {
                continue;
            }
            if (query.actorId() != null && !Objects.equals(query.actorId(), row.getActorId())) {
                continue;
            }
            if (!isBlank(query.eventType()) && !query.eventType().trim().equalsIgnoreCase(row.getEventType())) {
                continue;
            }
            if (!isBlank(query.termId()) && !query.termId().trim().equals(row.getTermId())) {
                continue;
            }
            if (!isBlank(query.courseId()) && !query.courseId().trim().equals(row.getCourseId())) {
                continue;
            }
            if (!isBlank(query.classId()) && !query.classId().trim().equals(row.getClassId())) {
                continue;
            }
            if (query.from() != null && row.getOccurredAt().isBefore(query.from())) {
                continue;
            }
            if (query.to() != null && row.getOccurredAt().isAfter(query.to())) {
                continue;
            }
            if (targetKeyword != null && !targetKeyword.isEmpty()) {
                String hay = ((row.getTarget() == null ? "" : row.getTarget()) + " "
                        + (row.getObjectId() == null ? "" : row.getObjectId())).toLowerCase(Locale.ROOT);
                if (!hay.contains(targetKeyword)) {
                    continue;
                }
            }
            AuditLogItemView view = toAuditLogItemView(row);
            if (actorKeyword != null && !actorKeyword.isEmpty()) {
                String actorName = view.actor() != null && view.actor().name() != null
                        ? view.actor().name().toLowerCase(Locale.ROOT) : "";
                String actorSub = row.getActorSubject() == null ? "" : row.getActorSubject().toLowerCase(Locale.ROOT);
                if (!actorName.contains(actorKeyword) && !actorSub.contains(actorKeyword)) {
                    continue;
                }
            }
            matched.add(view);
        }

        long total = matched.size();
        long fromIdx = (long) (query.page() - 1) * query.pageSize();
        if (fromIdx >= total) {
            return new AuditLogPageView(query.page(), query.pageSize(), total, List.of());
        }
        int toIdx = (int) Math.min(total, fromIdx + query.pageSize());
        return new AuditLogPageView(query.page(), query.pageSize(), total, matched.subList((int) fromIdx, toIdx));
    }

    /**
     * 解析当前已验证会话在受众业务系统下的可信权限集合（{@code ROLE_<roleCode>} + 有效 UI 短码 + 有效 API {@code operationId}），
     * 供课程集成层 {@code GET /integration/authorities} 使用。
     *
     * <p>职责：从作用域缓存/持久层加载当前会话快照并标准化拼装权限标识列表。
     * <p>GRASP：间接（Indirection）与信息专家（Information Expert）。
     *
     * @return 去重保序的权限字符串列表
     */
    @Override
    @Transactional(readOnly = true)
    public List<String> resolveCurrentIntegrationAuthorities() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        if (snapshot.conflict()) {
            return List.of();
        }
        Set<String> authorities = new LinkedHashSet<>();
        for (String roleCode : snapshot.effectiveRoleCodes()) {
            authorities.add("ROLE_" + roleCode);
        }
        authorities.addAll(snapshot.effectiveUiCodes());
        authorities.addAll(snapshot.effectiveApiOperationIds());
        return List.copyOf(authorities);
    }

    /**
     * 填充审计实体的操作人标识、AES-256-GCM 加密姓名快照与有效角色列表 JSON。
     *
     * @param entity    待填充的审计实体
     * @param requestId 审计幂等键（兼作姓名快照 GCM AAD）
     * @param actor     当前操作者上下文
     */
    private void populateActorSnapshot(AuditLogEntity entity, String requestId, OperatorContext actor) {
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
    }

    /**
     * 核验已存在的同 {@code requestId} 审计记录载荷哈希是否一致；一致则返回 {@code REPLAYED}，不一致则拒绝篡改重放。
     *
     * @param existing     数据库中已存在的审计实体
     * @param expectedHash 本次请求计算的规范化载荷哈希
     * @return 幂等重放结果载体
     */
    private ExternalAuditWriteOutcome verifyReplayOrThrow(AuditLogEntity existing, String expectedHash) {
        if (!Objects.equals(existing.getPayloadHash(), expectedHash)) {
            throw new BusinessException(
                    BusinessErrorCode.AUDIT_DUPLICATE_CONFLICT,
                    "相同 requestId 的重放请求载荷与原始已确认审计记录不一致");
        }
        return new ExternalAuditWriteOutcome(AuditWriteDisposition.REPLAYED, toAuditLogItemView(existing));
    }

    /**
     * 将持久化审计实体解密还原为对外契约视图 {@link AuditLogItemView}。
     *
     * @param entity 关系库审计日志实体
     * @return 解密后的审计日志项视图
     */
    private AuditLogItemView toAuditLogItemView(AuditLogEntity entity) {
        String actorName = null;
        if (entity.getActorNameCiphertext() != null && entity.getActorNameNonce() != null) {
            actorName = fieldEncryptionPort.decryptAuditActorName(
                    entity.getRequestId(),
                    entity.getActorNameCiphertext(),
                    entity.getActorNameNonce(),
                    entity.getPiiKeyVersion());
        }
        boolean deleted = false;
        if (entity.getActorId() != null) {
            Optional<UserEntity> userOpt = userRepo.findById(entity.getActorId());
            deleted = userOpt.isEmpty() || "DELETED".equalsIgnoreCase(userOpt.get().getStatus());
        }
        List<String> roles = parseStringList(entity.getActorRolesJson());
        AuditActorView actorView = new AuditActorView(entity.getActorId(), actorName, roles, deleted);
        return new AuditLogItemView(
                entity.getId(),
                OffsetDateTime.ofInstant(entity.getOccurredAt(), ZoneOffset.UTC),
                actorView,
                entity.getEventType(),
                entity.getTarget(),
                parseMap(entity.getBeforeJson()),
                parseMap(entity.getAfterJson()),
                entity.getTermId(),
                entity.getCourseId(),
                entity.getClassId());
    }

    /**
     * 注册事务提交后向 MongoDB {@code rbac_audit_log_views} 集合投递审计读视图的回调。
     */
    private void registerMongoAuditProjection(
            AuditLogEntity saved,
            String decryptedActorName,
            List<String> actorRoles,
            Map<String, Object> before,
            Map<String, Object> after) {
        AuditLogViewEntry mongoView = new AuditLogViewEntry(
                saved.getRequestId(),
                saved.getId(),
                saved.getSourceSystemCode(),
                saved.getActorId(),
                saved.getActorSubject(),
                decryptedActorName,
                actorRoles,
                saved.getEventType(),
                saved.getObjectType(),
                saved.getObjectId(),
                saved.getTermId(),
                saved.getCourseId(),
                saved.getClassId(),
                saved.getTarget(),
                before,
                after,
                saved.getResult(),
                saved.getTraceId(),
                saved.getOccurredAt());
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
     * 从 {@code (objectType, objectId)} 或 {@code after}/{@code before} 上下文映射中自动提取学期、课程或教学班作用域标识。
     */
    private static String extractScopeId(
            String matchingObjectType,
            String contextKey,
            String objectType,
            String objectId,
            Map<String, Object> before,
            Map<String, Object> after) {
        if (matchingObjectType.equalsIgnoreCase(trimToNull(objectType)) && !isBlank(objectId)) {
            return normalizeCourseScopeId(matchingObjectType, objectId.trim());
        }
        Object fromAfter = after == null ? null : after.get(contextKey);
        if (fromAfter != null && !isBlank(String.valueOf(fromAfter))) {
            return normalizeCourseScopeId(matchingObjectType, String.valueOf(fromAfter).trim());
        }
        Object fromBefore = before == null ? null : before.get(contextKey);
        if (fromBefore != null && !isBlank(String.valueOf(fromBefore))) {
            return normalizeCourseScopeId(matchingObjectType, String.valueOf(fromBefore).trim());
        }
        return null;
    }

    /**
     * 对纯数字业务主键补齐课程系统规范前缀 {@code cpm-<type>-<id>}，已带前缀标识原样保留。
     */
    private static String normalizeCourseScopeId(String scopeType, String rawValue) {
        if (rawValue.matches("[0-9]+")) {
            return "cpm-" + scopeType + "-" + rawValue;
        }
        return rawValue;
    }

    /**
     * 计算审计关键载荷的确定性 SHA-256 指纹，用于幂等重放一致性校验。
     */
    private static String computePayloadHash(
            String sourceSystem,
            String eventType,
            String objectType,
            String objectId,
            String target,
            String beforeJson,
            String afterJson) {
        return sha256Hex(String.join("|",
                Objects.toString(sourceSystem, ""),
                Objects.toString(eventType, ""),
                Objects.toString(trimToNull(objectType), ""),
                Objects.toString(trimToNull(objectId), ""),
                Objects.toString(target, ""),
                Objects.toString(beforeJson, ""),
                Objects.toString(afterJson, "")));
    }

    /** 获取当前 MDC {@code traceId}，不存在时生成 16 位随机追踪号。 */
    private static String currentOrNewTraceId() {
        String traceId = MDC.get("traceId");
        if (traceId == null || traceId.isBlank()) {
            return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        return traceId;
    }

    /** 反序列化角色列表 JSON，空值或异常时返回空列表。 */
    private List<String> parseStringList(String json) {
        if (isBlank(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, STRING_LIST_TYPE);
        } catch (Exception ex) {
            return List.of();
        }
    }

    /** 反序列化前后快照 JSON，空值或异常时返回 {@code null}。 */
    private Map<String, Object> parseMap(String json) {
        if (isBlank(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 将任意前后值摘要对象序列化为 JSON 字符串，序列化异常时安全降级为空 JSON 对象。
     */
    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    /** 判断字符串是否为空引用或纯空白。 */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 去除首尾空白并将空串归约为 {@code null}。 */
    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 计算输入字符串的十六进制 SHA-256 摘要，用于填充审计记录防篡改载荷哈希。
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
