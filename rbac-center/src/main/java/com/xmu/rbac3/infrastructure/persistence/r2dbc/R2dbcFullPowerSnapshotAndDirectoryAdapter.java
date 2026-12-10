package com.xmu.rbac3.infrastructure.persistence.r2dbc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort.FullPowerActivatableRole;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort.FullPowerDynamicConstraintHint;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort.FullPowerSessionActiveRolesSnapshot;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveReadPort;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentItemResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserItemResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.RowIntegrityMacPort;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SessionAuthzInputSnapshot;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.ApiMappingSpec;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import io.r2dbc.spi.Row;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的 {@code Spring Data R2DBC} 非阻塞纯数据快照只读持久化适配器（由 {@code BackendParadigmCompositionConfig} 集中装配）。
 *
 * <p>设计边界：
 * <ul>
 *   <li>彻底移除 {@code ConstraintEvaluatorRegistry}、{@code ConstraintRuleEngine} 与会话快照缓存适配器耦合；</li>
 *   <li>专注于非阻塞 R2DBC SQL 查询、三表（{@code sys_user}、{@code sys_user_role}、{@code sys_role_ui_resource}）HMAC-SHA256 验签与 AES-256-GCM 解密；</li>
 *   <li>动态会话约束评估与闭包权限推导统一上移至纯领域策略 {@code SessionAuthorizationPolicy}。</li>
 * </ul>
 */
public class R2dbcFullPowerSnapshotAndDirectoryAdapter implements FullPowerReactiveReadPort {

    private static final Logger LOG = LoggerFactory.getLogger(R2dbcFullPowerSnapshotAndDirectoryAdapter.class);
    private static final Duration DIRECTORY_CACHE_TTL = Duration.ofMinutes(10);

    private final DatabaseClient db;
    private final FieldEncryptionPort fieldEncryptionPort;
    private final RowIntegrityMacPort rowIntegrityMacPort;
    private final ObjectProvider<ReactiveStringRedisTemplate> reactiveRedisProvider;
    private final ObjectMapper objectMapper;

    /**
     * 注入 R2DBC {@link DatabaseClient}、密码学/验签端口与响应式目录缓存模板（零约束引擎、零会话策略耦合）。
     *
     * <p>职责：封装非阻塞 SQL 行解包、三表行级 HMAC 验签与用户敏感资料 AES 解密。
     * <p>GRASP：保护变化（Protected Variations）与高内聚（High Cohesion）。
     *
     * @param db                    R2DBC 数据库客户端
     * @param fieldEncryptionPort   PII 对称加解密端口
     * @param rowIntegrityMacPort   三表行级完整性签名与验签端口
     * @param reactiveRedisProvider 可选的响应式目录读缓存提供方
     * @param objectMapper          JSON 序列化器
     */
    public R2dbcFullPowerSnapshotAndDirectoryAdapter(
            DatabaseClient db,
            FieldEncryptionPort fieldEncryptionPort,
            RowIntegrityMacPort rowIntegrityMacPort,
            ObjectProvider<ReactiveStringRedisTemplate> reactiveRedisProvider,
            ObjectMapper objectMapper) {
        this.db = db;
        this.fieldEncryptionPort = fieldEncryptionPort;
        this.rowIntegrityMacPort = rowIntegrityMacPort;
        this.reactiveRedisProvider = reactiveRedisProvider;
        this.objectMapper = objectMapper;
    }

    private record R2dbcUserRow(
            long id,
            String subject,
            String username,
            String passwordHash,
            String nameCiphertext,
            String nameNonce,
            String noCiphertext,
            String noNonce,
            String phoneCiphertext,
            String phoneNonce,
            String piiKeyVersion,
            long departmentId,
            String status,
            long tokenVersion,
            long userRoleVersion,
            boolean mustChangePassword,
            int failedLoginCount,
            Instant lockedUntil,
            Instant createdAt,
            String integrityMac,
            String macKeyVersion
    ) {
    }

    private record R2dbcSessionRow(long id, long userId, long systemId, String status, Instant expiresAt, long version) {
    }

    private record R2dbcSystemRow(long id, String code, String status, long systemGrantVersion) {
    }

    private record R2dbcRoleRow(long id, String code, String name, String status, long closureVersion) {
    }

    private record R2dbcDeptRow(long id, Long parentId, String code, String name, String path, String status) {
    }

    private record R2dbcConstraintRow(
            long id,
            long systemId,
            String code,
            String name,
            String description,
            String dimension,
            String kind,
            String scope,
            Integer minCount,
            Integer maxCount,
            String status,
            long version
    ) {
    }

    /**
     * 非阻塞校验令牌撤销名单 {@code sys_token_revocation}、用户行 HMAC、活动态与 {@code tokenVersion}，返回用户基础身份。
     */
    @Override
    public Mono<ReactiveVerifiedTokenUser> verifyRevocationAndLoadUserReactive(
            String jti,
            String subject,
            long tokenVersion) {
        return db.sql("SELECT COUNT(*) AS cnt FROM sys_token_revocation WHERE jti = :jti")
                .bind("jti", jti)
                .map((row, meta) -> readLong(row, "cnt"))
                .one()
                .flatMap(cnt -> {
                    if (cnt > 0) {
                        return Mono.error(new BusinessException(BusinessErrorCode.TOKEN_REVOKED, "访问令牌已退出撤销"));
                    }
                    return findVerifiedUserBySubjectReactive(subject);
                })
                .flatMap(user -> {
                    if (!"ACTIVE".equals(user.status())) {
                        return Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户账号已停用或已注销"));
                    }
                    if (user.tokenVersion() != tokenVersion) {
                        return Mono.error(new BusinessException(BusinessErrorCode.TOKEN_REVOKED, "账号口令或状态已变更，旧令牌已失效"));
                    }
                    return findDepartmentByIdReactive(user.departmentId())
                            .map(dept -> new ReactiveVerifiedTokenUser(user.id(), dept.id(), dept.path()));
                });
    }

    /**
     * 非阻塞校验会话活跃有效且受众匹配，并读取用于计算作用域版本化缓存键的轻量会话头部。
     */
    @Override
    public Mono<ReactiveSessionHeader> loadSessionHeaderReactive(long sessionId, String expectedSystemCode) {
        return findSessionByIdReactive(sessionId)
                .flatMap(session -> {
                    if (!"ACTIVE".equals(session.status()) || !session.expiresAt().isAfter(Instant.now())) {
                        return Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话已撤销或已过期"));
                    }
                    return Mono.zip(
                                    findSystemByIdReactive(session.systemId()),
                                    findVerifiedUserByIdReactive(session.userId()),
                                    loadSessionActiveDirectRoleIdsReactive(session.id()),
                                    loadAllRolesMapReactive())
                            .flatMap(tuple -> {
                                R2dbcSystemRow system = tuple.getT1();
                                R2dbcUserRow user = tuple.getT2();
                                List<Long> activeDirectRoleIds = tuple.getT3();
                                Map<Long, R2dbcRoleRow> rolesById = tuple.getT4();
                                if (!Objects.equals(system.code(), expectedSystemCode)) {
                                    return Mono.error(new BusinessException(
                                            BusinessErrorCode.CROSS_SYSTEM_AUDIENCE_MISMATCH, "访问令牌目标系统受众不匹配"));
                                }
                                if (!"ENABLED".equals(system.status())) {
                                    return Mono.error(new BusinessException(BusinessErrorCode.FORBIDDEN, "目标业务系统已停用"));
                                }
                                if (!"ACTIVE".equals(user.status())) {
                                    return Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户账号已停用或已注销"));
                                }
                                Map<Long, Long> activeClosureVersions = new LinkedHashMap<>();
                                for (Long rid : activeDirectRoleIds) {
                                    R2dbcRoleRow r = rolesById.get(rid);
                                    activeClosureVersions.put(rid, r != null ? r.closureVersion() : -1L);
                                }
                                return Mono.just(new ReactiveSessionHeader(
                                        user.id(),
                                        user.tokenVersion(),
                                        session.id(),
                                        session.status(),
                                        session.expiresAt(),
                                        session.version(),
                                        system.id(),
                                        system.code(),
                                        system.systemGrantVersion(),
                                        activeDirectRoleIds,
                                        Map.copyOf(activeClosureVersions)));
                            });
                });
    }

    /**
     * 在缓存未命中时通过 R2DBC 非阻塞验签三表数据，装载供 {@code SessionAuthorizationPolicy} 执行纯内存推导的原始输入快照。
     */
    @Override
    public Mono<SessionAuthzInputSnapshot> loadAuthoritativeSessionInputsReactive(ReactiveSessionHeader header) {
        return Mono.zip(
                        findVerifiedUserByIdReactive(header.userId()),
                        loadAllRolesMapReactive(),
                        loadGlobalAdjacencyReactive(),
                        loadSystemUiNodesReactive(header.systemId()),
                        loadVerifiedDirectGrantsBySystemReactive(header.systemId()),
                        loadVerifiedUserRoleIdsReactive(header.userId()),
                        loadSystemApiMappingsReactive(header.systemId()),
                        Mono.zip(
                                loadEnabledSwitchesReactive(header.systemId()),
                                loadSystemConstraintSpecsReactive(header.systemId(), header.systemCode())))
                .map(tuple -> {
                    R2dbcUserRow user = tuple.getT1();
                    Map<Long, R2dbcRoleRow> rolesById = tuple.getT2();
                    Map<Long, Set<Long>> adj = tuple.getT3();
                    Map<Long, UiNodeSpec> uiNodes = tuple.getT4();
                    Map<Long, Set<Long>> directGrants = tuple.getT5();
                    List<Long> verifiedUserRoles = tuple.getT6();
                    List<ApiMappingSpec> apiMappings = tuple.getT7();
                    Set<String> enabledSwitches = tuple.getT8().getT1();
                    List<ConstraintRuleSpec> systemRules = tuple.getT8().getT2();

                    Map<Long, String> roleCodesById = new LinkedHashMap<>();
                    Set<Long> enabledRoleIds = new LinkedHashSet<>();
                    for (R2dbcRoleRow r : rolesById.values()) {
                        roleCodesById.put(r.id(), r.code());
                        if ("ENABLED".equals(r.status())) {
                            enabledRoleIds.add(r.id());
                        }
                    }
                    String decryptedName = fieldEncryptionPort.decryptUserPii(
                            user.subject(), "name", user.nameCiphertext(), user.nameNonce(), user.piiKeyVersion());

                    return new SessionAuthzInputSnapshot(
                            user.id(),
                            user.subject(),
                            user.username(),
                            decryptedName,
                            user.tokenVersion(),
                            header.sessionId(),
                            header.sessionVersion(),
                            header.systemCode(),
                            header.systemGrantVersion(),
                            roleCodesById,
                            header.activeRoleClosureVersions(),
                            enabledRoleIds,
                            adj,
                            uiNodes,
                            directGrants,
                            verifiedUserRoles,
                            header.recordedActiveDirectRoleIds(),
                            apiMappings,
                            enabledSwitches,
                            systemRules);
                });
    }

    /**
     * 非阻塞补齐当前满血会话的可激活角色信息与动态约束提示领域快照。
     */
    @Override
    public Mono<FullPowerSessionActiveRolesSnapshot> buildSessionActiveRolesSnapshotReactive(FullPowerUserSession session) {
        Mono<Map<Long, R2dbcRoleRow>> rolesMono = loadAllRolesMapReactive();
        Mono<R2dbcSystemRow> sysMono = findSystemByCodeReactive(session.systemCode());
        return Mono.zip(rolesMono, sysMono)
                .flatMap(tuple -> {
                    Map<Long, R2dbcRoleRow> rolesById = tuple.getT1();
                    R2dbcSystemRow system = tuple.getT2();
                    return Mono.zip(
                                    loadEnabledSwitchesReactive(system.id()),
                                    loadSystemConstraintSpecsReactive(system.id(), system.code()))
                            .map(swAndRules -> {
                                Set<String> enabledSwitches = swAndRules.getT1();
                                List<ConstraintRuleSpec> specs = swAndRules.getT2();
                                List<FullPowerActivatableRole> activatable = session.activatableDirectRoleIds().stream()
                                        .map(rolesById::get)
                                        .filter(Objects::nonNull)
                                        .map(r -> new FullPowerActivatableRole(r.id(), r.code(), r.name()))
                                        .toList();
                                List<FullPowerDynamicConstraintHint> hints = new ArrayList<>();
                                for (ConstraintRuleSpec spec : specs) {
                                    if (!spec.enabled() || !enabledSwitches.contains(spec.key().switchCategory())) {
                                        continue;
                                    }
                                    if ("DSD".equals(spec.scope())
                                            || "DYNAMIC_CO".equals(spec.scope())
                                            || "SESSION_ROLE_COUNT".equals(spec.scope())) {
                                        List<Long> related = new ArrayList<>();
                                        if (spec.antecedentRoleId() != null) {
                                            related.add(spec.antecedentRoleId());
                                        }
                                        related.addAll(spec.memberRoleIds());
                                        related.addAll(spec.consequentRoleIds());
                                        hints.add(new FullPowerDynamicConstraintHint(
                                                spec.code(), spec.name(), spec.scope(), spec.minCount(), spec.maxCount(), List.copyOf(related)));
                                    }
                                }
                                return new FullPowerSessionActiveRolesSnapshot(
                                        session.sessionId(),
                                        session.sessionVersion(),
                                        session.conflict(),
                                        session.conflictReasons(),
                                        activatable,
                                        session.activeDirectRoleIds(),
                                        List.copyOf(hints),
                                        session.mergedEffectivePermissions());
                            });
                });
    }

    /**
     * 响应式分页查询启用组织部门目录（优先命中 Reactive Redis 读缓存，未命中经 R2DBC 查询并回填）。
     */
    @Override
    public Mono<DepartmentPageResult> queryEnabledDepartmentsReactive(DepartmentDirectoryQuery query) {
        String kw = query.keyword() == null ? "" : query.keyword().trim();
        String cacheKey = "rbac:reactive:dept-page:"
                + (query.parentId() == null ? "root" : query.parentId())
                + ":" + kw + ":" + query.page() + ":" + query.pageSize();
        return getOrComputeReactiveCache(cacheKey, DepartmentPageResult.class, () ->
                db.sql("SELECT id, parent_id, code, name, path, status FROM sys_department WHERE status = 'ENABLED' ORDER BY id ASC")
                        .map((row, meta) -> mapDeptRow(row))
                        .all()
                        .collectList()
                        .map(allEnabled -> {
                            Set<Long> parentIdsHavingChildren = allEnabled.stream()
                                    .map(R2dbcDeptRow::parentId)
                                    .filter(Objects::nonNull)
                                    .collect(Collectors.toSet());
                            String lowerKw = kw.toLowerCase(Locale.ROOT);
                            List<R2dbcDeptRow> filtered = allEnabled.stream()
                                    .filter(d -> {
                                        if (!lowerKw.isEmpty()) {
                                            return d.name().toLowerCase(Locale.ROOT).contains(lowerKw)
                                                    || d.code().toLowerCase(Locale.ROOT).contains(lowerKw);
                                        }
                                        return query.parentId() == null
                                                ? d.parentId() == null
                                                : Objects.equals(query.parentId(), d.parentId());
                                    })
                                    .toList();
                            int total = filtered.size();
                            int from = Math.min((query.page() - 1) * query.pageSize(), total);
                            int to = Math.min(from + query.pageSize(), total);
                            List<DepartmentItemResult> items = filtered.subList(from, to).stream()
                                    .map(d -> new DepartmentItemResult(
                                            d.id(), d.code(), d.name(), d.parentId(), parentIdsHavingChildren.contains(d.id())))
                                    .toList();
                            return new DepartmentPageResult(query.page(), query.pageSize(), total, items);
                        }));
    }

    /**
     * 响应式查询指定启用部门下的活动用户，逐行核验 {@code sys_user.integrity_mac} 并执行 {@code AES-256-GCM} 解密。
     */
    @Override
    public Mono<DepartmentUserPageResult> queryEnabledDepartmentUsersReactive(DepartmentUserQuery query) {
        String kw = query.keyword() == null ? "" : query.keyword().trim();
        String cacheKey = "rbac:reactive:dept-users:" + query.departmentId() + ":" + kw + ":" + query.page() + ":" + query.pageSize();
        return getOrComputeReactiveCache(cacheKey, DepartmentUserPageResult.class, () ->
                findDepartmentByIdReactive(query.departmentId())
                        .filter(d -> "ENABLED".equals(d.status()))
                        .switchIfEmpty(Mono.error(new BusinessException(
                                BusinessErrorCode.DEPARTMENT_NOT_FOUND, "启用部门不存在: " + query.departmentId())))
                        .flatMap(dept -> db.sql("SELECT * FROM sys_user WHERE department_id = :deptId AND status = 'ACTIVE' ORDER BY id ASC")
                                .bind("deptId", dept.id())
                                .map((row, meta) -> mapUserRow(row))
                                .all()
                                .collectList()
                                .map(users -> {
                                    String lowerKw = kw.toLowerCase(Locale.ROOT);
                                    List<DepartmentUserItemResult> matched = new ArrayList<>();
                                    for (R2dbcUserRow u : users) {
                                        verifyUserMac(u);
                                        String name = fieldEncryptionPort.decryptUserPii(
                                                u.subject(), "name", u.nameCiphertext(), u.nameNonce(), u.piiKeyVersion());
                                        String no = fieldEncryptionPort.decryptUserPii(
                                                u.subject(), "no", u.noCiphertext(), u.noNonce(), u.piiKeyVersion());
                                        String safeNo = no == null ? u.username() : no;
                                        if (lowerKw.isEmpty()
                                                || u.subject().toLowerCase(Locale.ROOT).contains(lowerKw)
                                                || safeNo.toLowerCase(Locale.ROOT).contains(lowerKw)
                                                || (name != null && name.toLowerCase(Locale.ROOT).contains(lowerKw))) {
                                            matched.add(new DepartmentUserItemResult(
                                                    u.subject(), safeNo, name, dept.id(), dept.name()));
                                        }
                                    }
                                    int total = matched.size();
                                    int from = Math.min((query.page() - 1) * query.pageSize(), total);
                                    int to = Math.min(from + query.pageSize(), total);
                                    return new DepartmentUserPageResult(
                                            query.page(), query.pageSize(), total, List.copyOf(matched.subList(from, to)));
                                })));
    }

    /**
     * 响应式按 {@code subject} 查询有效用户基础档案（行 HMAC 验签 + AES-256-GCM 解密 + Reactive Redis 缓存）。
     */
    @Override
    public Mono<LookupUserResult> lookupActiveUserBySubjectReactive(String subject) {
        String cacheKey = "rbac:reactive:user-lookup:" + subject;
        return getOrComputeReactiveCache(cacheKey, LookupUserResult.class, () ->
                findVerifiedUserBySubjectReactive(subject)
                        .filter(u -> "ACTIVE".equals(u.status()))
                        .switchIfEmpty(Mono.error(new BusinessException(
                                BusinessErrorCode.USER_NOT_FOUND, "有效用户不存在: " + subject)))
                        .map(u -> {
                            String name = fieldEncryptionPort.decryptUserPii(
                                    u.subject(), "name", u.nameCiphertext(), u.nameNonce(), u.piiKeyVersion());
                            String no = fieldEncryptionPort.decryptUserPii(
                                    u.subject(), "no", u.noCiphertext(), u.noNonce(), u.piiKeyVersion());
                            return new LookupUserResult(u.subject(), no == null ? u.username() : no, name);
                        }));
    }

    /**
     * 按会话主键通过 R2DBC 非阻塞查询会话行，不存在时发出 {@code UNAUTHENTICATED}。
     */
    private Mono<R2dbcSessionRow> findSessionByIdReactive(long sessionId) {
        return db.sql("SELECT id, user_id, system_id, status, expires_at, version FROM sys_session WHERE id = :id")
                .bind("id", sessionId)
                .map((row, meta) -> new R2dbcSessionRow(
                        readLong(row, "id"),
                        readLong(row, "user_id"),
                        readLong(row, "system_id"),
                        row.get("status", String.class),
                        readInstant(row, "expires_at"),
                        readLong(row, "version")))
                .one()
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在")));
    }

    /**
     * 按业务系统主键通过 R2DBC 非阻塞查询系统行。
     */
    private Mono<R2dbcSystemRow> findSystemByIdReactive(long systemId) {
        return db.sql("SELECT id, code, status, system_grant_version FROM sys_system WHERE id = :id")
                .bind("id", systemId)
                .map((row, meta) -> new R2dbcSystemRow(
                        readLong(row, "id"),
                        row.get("code", String.class),
                        row.get("status", String.class),
                        readLong(row, "system_grant_version")))
                .one()
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "系统不存在")));
    }

    /**
     * 按业务系统唯一编码通过 R2DBC 非阻塞查询系统行。
     */
    private Mono<R2dbcSystemRow> findSystemByCodeReactive(String systemCode) {
        return db.sql("SELECT id, code, status, system_grant_version FROM sys_system WHERE code = :code")
                .bind("code", systemCode)
                .map((row, meta) -> new R2dbcSystemRow(
                        readLong(row, "id"),
                        row.get("code", String.class),
                        row.get("status", String.class),
                        readLong(row, "system_grant_version")))
                .one()
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "系统不存在")));
    }

    /**
     * 按用户主键通过 R2DBC 非阻塞查询用户行并强制执行行级 HMAC-SHA256 验签。
     */
    private Mono<R2dbcUserRow> findVerifiedUserByIdReactive(long userId) {
        return db.sql("SELECT * FROM sys_user WHERE id = :id")
                .bind("id", userId)
                .map((row, meta) -> mapUserRow(row))
                .one()
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户不存在")))
                .doOnNext(this::verifyUserMac);
    }

    /**
     * 按永久不可变 {@code subject} 通过 R2DBC 非阻塞查询用户行并强制执行行级 HMAC-SHA256 验签。
     */
    private Mono<R2dbcUserRow> findVerifiedUserBySubjectReactive(String subject) {
        return db.sql("SELECT * FROM sys_user WHERE subject = :subject")
                .bind("subject", subject)
                .map((row, meta) -> mapUserRow(row))
                .one()
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在: " + subject)))
                .doOnNext(this::verifyUserMac);
    }

    /**
     * 按部门主键通过 R2DBC 非阻塞查询部门行。
     */
    private Mono<R2dbcDeptRow> findDepartmentByIdReactive(long deptId) {
        return db.sql("SELECT id, parent_id, code, name, path, status FROM sys_department WHERE id = :id")
                .bind("id", deptId)
                .map((row, meta) -> mapDeptRow(row))
                .one()
                .switchIfEmpty(Mono.error(new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "部门不存在")));
    }

    /**
     * 通过 R2DBC 非阻塞查询指定会话当前激活的直接角色 ID 列表。
     */
    private Mono<List<Long>> loadSessionActiveDirectRoleIdsReactive(long sessionId) {
        return db.sql("SELECT role_id FROM sys_session_active_role WHERE session_id = :sid ORDER BY role_id ASC")
                .bind("sid", sessionId)
                .map((row, meta) -> readLong(row, "role_id"))
                .all()
                .collectList();
    }

    /**
     * 通过 R2DBC 非阻塞加载全部角色行映射（{@code roleId -> R2dbcRoleRow}）。
     */
    private Mono<Map<Long, R2dbcRoleRow>> loadAllRolesMapReactive() {
        return db.sql("SELECT id, code, name, status, closure_version FROM sys_role ORDER BY id ASC")
                .map((row, meta) -> new R2dbcRoleRow(
                        readLong(row, "id"),
                        row.get("code", String.class),
                        row.get("name", String.class),
                        row.get("status", String.class),
                        readLong(row, "closure_version")))
                .all()
                .collectList()
                .map(list -> {
                    Map<Long, R2dbcRoleRow> map = new LinkedHashMap<>();
                    for (R2dbcRoleRow r : list) {
                        map.put(r.id(), r);
                    }
                    return map;
                });
    }

    /**
     * 通过 R2DBC 非阻塞读取全局角色继承邻接表。
     */
    private Mono<Map<Long, Set<Long>>> loadGlobalAdjacencyReactive() {
        return db.sql("SELECT senior_role_id, junior_role_id FROM sys_role_hierarchy")
                .map((row, meta) -> new long[] { readLong(row, "senior_role_id"), readLong(row, "junior_role_id") })
                .all()
                .collectList()
                .map(edges -> {
                    Map<Long, Set<Long>> adj = new HashMap<>();
                    for (long[] e : edges) {
                        adj.computeIfAbsent(e[0], k -> new LinkedHashSet<>()).add(e[1]);
                    }
                    return adj;
                });
    }

    /**
     * 通过 R2DBC 非阻塞读取用户直接角色关系并逐行执行 HMAC-SHA256 验签。
     */
    private Mono<List<Long>> loadVerifiedUserRoleIdsReactive(long userId) {
        return db.sql("SELECT user_id, role_id, assigned_by, assigned_at, integrity_mac, mac_key_version "
                        + "FROM sys_user_role WHERE user_id = :uid ORDER BY role_id ASC")
                .bind("uid", userId)
                .map((row, meta) -> {
                    long uid = readLong(row, "user_id");
                    long rid = readLong(row, "role_id");
                    Long assignedBy = readNullableLong(row, "assigned_by");
                    Instant assignedAt = readInstant(row, "assigned_at");
                    String mac = row.get("integrity_mac", String.class);
                    String keyVer = row.get("mac_key_version", String.class);
                    rowIntegrityMacPort.verifyUserRoleOrFailClosed(uid, rid, assignedBy, assignedAt, mac, keyVer);
                    return rid;
                })
                .all()
                .collectList();
    }

    /**
     * 通过 R2DBC 非阻塞读取系统全部角色直接 UI 授权并逐行执行 HMAC-SHA256 验签。
     */
    private Mono<Map<Long, Set<Long>>> loadVerifiedDirectGrantsBySystemReactive(long systemId) {
        return db.sql("SELECT system_id, role_id, ui_resource_id, granted_at, integrity_mac, mac_key_version "
                        + "FROM sys_role_ui_resource WHERE system_id = :sid")
                .bind("sid", systemId)
                .map((row, meta) -> {
                    long sid = readLong(row, "system_id");
                    long rid = readLong(row, "role_id");
                    long uiId = readLong(row, "ui_resource_id");
                    Instant grantedAt = readInstant(row, "granted_at");
                    String mac = row.get("integrity_mac", String.class);
                    String keyVer = row.get("mac_key_version", String.class);
                    rowIntegrityMacPort.verifyRoleUiGrantOrFailClosed(sid, rid, uiId, grantedAt, mac, keyVer);
                    return new long[] { rid, uiId };
                })
                .all()
                .collectList()
                .map(rows -> {
                    Map<Long, Set<Long>> byRole = new HashMap<>();
                    for (long[] pair : rows) {
                        byRole.computeIfAbsent(pair[0], k -> new LinkedHashSet<>()).add(pair[1]);
                    }
                    return byRole;
                });
    }

    /**
     * 通过 R2DBC 非阻塞读取指定系统的 UI 资源树节点映射。
     */
    private Mono<Map<Long, UiNodeSpec>> loadSystemUiNodesReactive(long systemId) {
        return db.sql("SELECT id, parent_id, type, code, status, protected_core FROM sys_ui_resource WHERE system_id = :sid ORDER BY id ASC")
                .bind("sid", systemId)
                .map((row, meta) -> new UiNodeSpec(
                        readLong(row, "id"),
                        readNullableLong(row, "parent_id"),
                        row.get("type", String.class),
                        row.get("code", String.class),
                        row.get("status", String.class),
                        readBoolean(row, "protected_core")))
                .all()
                .collectList()
                .map(list -> {
                    Map<Long, UiNodeSpec> map = new LinkedHashMap<>();
                    for (UiNodeSpec n : list) {
                        map.put(n.id(), n);
                    }
                    return map;
                });
    }

    /**
     * 通过 R2DBC 非阻塞读取指定系统的受控 API 与 {@code UI <-> API} 映射规约列表。
     */
    private Mono<List<ApiMappingSpec>> loadSystemApiMappingsReactive(long systemId) {
        Mono<List<Map<String, Object>>> apisMono = db.sql(
                        "SELECT id, operation_id, enabled, access_policy FROM sys_api_operation WHERE system_id = :sid ORDER BY id ASC")
                .bind("sid", systemId)
                .map((row, meta) -> Map.<String, Object>of(
                        "id", readLong(row, "id"),
                        "operationId", Objects.requireNonNull(row.get("operation_id", String.class)),
                        "enabled", readBoolean(row, "enabled"),
                        "accessPolicy", Objects.requireNonNull(row.get("access_policy", String.class))))
                .all()
                .collectList();
        Mono<List<long[]>> mappingsMono = db.sql(
                        "SELECT ui_resource_id, api_operation_id FROM sys_ui_api_mapping WHERE system_id = :sid")
                .bind("sid", systemId)
                .map((row, meta) -> new long[] { readLong(row, "ui_resource_id"), readLong(row, "api_operation_id") })
                .all()
                .collectList();
        return Mono.zip(apisMono, mappingsMono)
                .map(tuple -> {
                    Map<Long, Set<Long>> uiByApi = new HashMap<>();
                    for (long[] pair : tuple.getT2()) {
                        uiByApi.computeIfAbsent(pair[1], k -> new LinkedHashSet<>()).add(pair[0]);
                    }
                    List<ApiMappingSpec> result = new ArrayList<>();
                    for (Map<String, Object> a : tuple.getT1()) {
                        long apiId = (Long) a.get("id");
                        result.add(new ApiMappingSpec(
                                (String) a.get("operationId"),
                                (Boolean) a.get("enabled"),
                                (String) a.get("accessPolicy"),
                                uiByApi.getOrDefault(apiId, Set.of())));
                    }
                    return result;
                });
    }

    /**
     * 通过 R2DBC 非阻塞读取指定系统当前已开启的 RBAC2 约束开关类别集合。
     */
    private Mono<Set<String>> loadEnabledSwitchesReactive(long systemId) {
        return db.sql("SELECT category, enabled FROM sys_system_constraint_switch WHERE system_id = :sid")
                .bind("sid", systemId)
                .map((row, meta) -> readBoolean(row, "enabled") ? row.get("category", String.class) : "")
                .all()
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 通过 R2DBC 非阻塞读取指定系统的全部约束规则及角色/UI 成员并还原为 {@link ConstraintRuleSpec} 列表。
     */
    private Mono<List<ConstraintRuleSpec>> loadSystemConstraintSpecsReactive(long systemId, String systemCode) {
        Mono<List<R2dbcConstraintRow>> rulesMono = db.sql(
                        "SELECT id, system_id, code, name, description, dimension, kind, scope, min_count, max_count, status, version "
                                + "FROM sys_constraint_rule WHERE system_id = :sid ORDER BY id ASC")
                .bind("sid", systemId)
                .map((row, meta) -> new R2dbcConstraintRow(
                        readLong(row, "id"),
                        readLong(row, "system_id"),
                        row.get("code", String.class),
                        row.get("name", String.class),
                        row.get("description", String.class),
                        row.get("dimension", String.class),
                        row.get("kind", String.class),
                        row.get("scope", String.class),
                        readNullableInt(row, "min_count"),
                        readNullableInt(row, "max_count"),
                        row.get("status", String.class),
                        readLong(row, "version")))
                .all()
                .collectList();
        Mono<List<Map<String, Object>>> roleMembersMono = db.sql(
                        "SELECT m.constraint_id, m.role_id, m.member_role FROM sys_constraint_role_member m "
                                + "JOIN sys_constraint_rule c ON c.id = m.constraint_id WHERE c.system_id = :sid")
                .bind("sid", systemId)
                .map((row, meta) -> Map.<String, Object>of(
                        "cid", readLong(row, "constraint_id"),
                        "rid", readLong(row, "role_id"),
                        "mr", Objects.requireNonNull(row.get("member_role", String.class))))
                .all()
                .collectList();
        Mono<List<Map<String, Object>>> uiMembersMono = db.sql(
                        "SELECT constraint_id, ui_resource_id, member_role FROM sys_constraint_ui_member WHERE system_id = :sid")
                .bind("sid", systemId)
                .map((row, meta) -> Map.<String, Object>of(
                        "cid", readLong(row, "constraint_id"),
                        "uid", readLong(row, "ui_resource_id"),
                        "mr", Objects.requireNonNull(row.get("member_role", String.class))))
                .all()
                .collectList();

        return Mono.zip(rulesMono, roleMembersMono, uiMembersMono)
                .map(tuple -> {
                    Map<Long, List<Map<String, Object>>> rmByCid = tuple.getT2().stream()
                            .collect(Collectors.groupingBy(m -> (Long) m.get("cid")));
                    Map<Long, List<Map<String, Object>>> umByCid = tuple.getT3().stream()
                            .collect(Collectors.groupingBy(m -> (Long) m.get("cid")));
                    List<ConstraintRuleSpec> specs = new ArrayList<>();
                    for (R2dbcConstraintRow r : tuple.getT1()) {
                        Long targetRole = null;
                        Set<Long> memberRoles = new LinkedHashSet<>();
                        Long antecedentRole = null;
                        Set<Long> consequentRoles = new LinkedHashSet<>();
                        for (Map<String, Object> m : rmByCid.getOrDefault(r.id(), List.of())) {
                            long rid = (Long) m.get("rid");
                            String mr = (String) m.get("mr");
                            if ("TARGET".equals(mr)) {
                                targetRole = rid;
                            } else if ("MEMBER".equals(mr)) {
                                memberRoles.add(rid);
                            } else if ("ANTECEDENT".equals(mr)) {
                                antecedentRole = rid;
                            } else if ("CONSEQUENT".equals(mr)) {
                                consequentRoles.add(rid);
                            }
                        }
                        Long targetUi = null;
                        Set<Long> memberUis = new LinkedHashSet<>();
                        Long antecedentUi = null;
                        Set<Long> consequentUis = new LinkedHashSet<>();
                        for (Map<String, Object> m : umByCid.getOrDefault(r.id(), List.of())) {
                            long uid = (Long) m.get("uid");
                            String mr = (String) m.get("mr");
                            if ("TARGET".equals(mr)) {
                                targetUi = uid;
                            } else if ("MEMBER".equals(mr)) {
                                memberUis.add(uid);
                            } else if ("ANTECEDENT".equals(mr)) {
                                antecedentUi = uid;
                            } else if ("CONSEQUENT".equals(mr)) {
                                consequentUis.add(uid);
                            }
                        }
                        specs.add(new ConstraintRuleSpec(
                                r.id(),
                                r.systemId(),
                                systemCode,
                                r.code(),
                                r.name(),
                                r.description(),
                                ConstraintDimension.valueOf(r.dimension()),
                                ConstraintKind.valueOf(r.kind()),
                                r.scope(),
                                r.minCount(),
                                r.maxCount(),
                                "ENABLED".equals(r.status()),
                                r.version(),
                                targetRole,
                                Set.copyOf(memberRoles),
                                antecedentRole,
                                Set.copyOf(consequentRoles),
                                targetUi,
                                Set.copyOf(memberUis),
                                antecedentUi,
                                Set.copyOf(consequentUis)));
                    }
                    return List.copyOf(specs);
                });
    }

    /**
     * 从响应式 Redis 读缓存获取 JSON 反序列化结果；若缓存未命中或 Redis 降级则透明回源 R2DBC 并在成功后异步回填。
     */
    private <T> Mono<T> getOrComputeReactiveCache(String key, Class<T> valueType, Supplier<Mono<T>> dbLoader) {
        ReactiveStringRedisTemplate redis = reactiveRedisProvider.getIfAvailable();
        if (redis == null) {
            return dbLoader.get();
        }
        return redis.opsForValue().get(key)
                .flatMap(raw -> {
                    try {
                        return Mono.just(objectMapper.readValue(raw, valueType));
                    } catch (Exception ex) {
                        return Mono.empty();
                    }
                })
                .onErrorResume(ex -> {
                    LOG.warn("Reactive directory cache GET fallback key={}: {}", key, ex.getMessage());
                    return Mono.empty();
                })
                .switchIfEmpty(Mono.defer(() -> dbLoader.get().flatMap(computed -> {
                    try {
                        String json = objectMapper.writeValueAsString(computed);
                        return redis.opsForValue().set(key, json, DIRECTORY_CACHE_TTL)
                                .onErrorResume(ex -> Mono.just(false))
                                .thenReturn(computed);
                    } catch (Exception ex) {
                        return Mono.just(computed);
                    }
                })));
    }

    /**
     * 对 R2DBC 读取的用户记录执行行级 HMAC-SHA256 完整性验签，失配立即抛出 {@code DATA_INTEGRITY_UNAVAILABLE}。
     */
    private void verifyUserMac(R2dbcUserRow u) {
        rowIntegrityMacPort.verifyUserRowOrFailClosed(
                u.id(),
                u.subject(),
                u.username(),
                u.passwordHash(),
                u.nameCiphertext(),
                u.nameNonce(),
                u.noCiphertext(),
                u.noNonce(),
                u.phoneCiphertext(),
                u.phoneNonce(),
                u.piiKeyVersion(),
                u.departmentId(),
                u.status(),
                u.tokenVersion(),
                u.userRoleVersion(),
                u.mustChangePassword(),
                u.failedLoginCount(),
                u.lockedUntil(),
                u.createdAt(),
                u.integrityMac(),
                u.macKeyVersion());
    }

    /** 将 R2DBC 结果行解包映射为部门内部记录。 */
    private static R2dbcDeptRow mapDeptRow(Row row) {
        return new R2dbcDeptRow(
                readLong(row, "id"),
                readNullableLong(row, "parent_id"),
                row.get("code", String.class),
                row.get("name", String.class),
                row.get("path", String.class),
                row.get("status", String.class));
    }

    /** 将 R2DBC 结果行解包映射为包含密文与签名列的用户内部记录。 */
    private static R2dbcUserRow mapUserRow(Row row) {
        return new R2dbcUserRow(
                readLong(row, "id"),
                row.get("subject", String.class),
                row.get("username", String.class),
                row.get("password_hash", String.class),
                row.get("name_ciphertext", String.class),
                row.get("name_nonce", String.class),
                row.get("no_ciphertext", String.class),
                row.get("no_nonce", String.class),
                row.get("phone_ciphertext", String.class),
                row.get("phone_nonce", String.class),
                row.get("pii_key_version", String.class),
                readLong(row, "department_id"),
                row.get("status", String.class),
                readLong(row, "token_version"),
                readLong(row, "user_role_version"),
                readBoolean(row, "must_change_password"),
                readInt(row, "failed_login_count"),
                readInstant(row, "locked_until"),
                readInstant(row, "created_at"),
                row.get("integrity_mac", String.class),
                row.get("mac_key_version", String.class));
    }

    /** 从 R2DBC 行安全读取非空 {@code long} 列值。 */
    private static long readLong(Row row, String col) {
        Number n = row.get(col, Number.class);
        return n == null ? 0L : n.longValue();
    }

    /** 从 R2DBC 行读取可空 {@link Long} 列值。 */
    private static Long readNullableLong(Row row, String col) {
        Number n = row.get(col, Number.class);
        return n == null ? null : n.longValue();
    }

    /** 从 R2DBC 行安全读取非空 {@code int} 列值。 */
    private static int readInt(Row row, String col) {
        Number n = row.get(col, Number.class);
        return n == null ? 0 : n.intValue();
    }

    /** 从 R2DBC 行读取可空 {@link Integer} 列值。 */
    private static Integer readNullableInt(Row row, String col) {
        Number n = row.get(col, Number.class);
        return n == null ? null : n.intValue();
    }

    /** 兼容不同 R2DBC 驱动读取布尔列值。 */
    private static boolean readBoolean(Row row, String col) {
        Object val = row.get(col, Object.class);
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof Number n) {
            return n.intValue() != 0;
        }
        return Boolean.parseBoolean(String.valueOf(val));
    }

    /** 兼容不同 R2DBC 驱动时间类型读取 {@link Instant} 时间戳列值。 */
    private static Instant readInstant(Row row, String col) {
        Object raw = row.get(col, Object.class);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Instant inst) {
            return inst;
        }
        if (raw instanceof LocalDateTime ldt) {
            return ldt.atZone(ZoneId.systemDefault()).toInstant();
        }
        if (raw instanceof OffsetDateTime odt) {
            return odt.toInstant();
        }
        if (raw instanceof ZonedDateTime zdt) {
            return zdt.toInstant();
        }
        return Instant.parse(raw.toString());
    }
}
