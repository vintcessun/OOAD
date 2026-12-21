package com.xmu.rbac3.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.shared.TestInfraInitializer;
import com.xmu.rbac3.api.common.DataResourceExceptionDiagnostics;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort.FullPowerActivatableRole;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveReadPort;
import com.xmu.rbac3.service.fullpower.reactive.FullPowerReactiveSessionPort;
import com.xmu.rbac3.service.port.security.AuthzSnapshotCachePort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.RowIntegrityMacPort;
import com.xmu.rbac3.service.shared.model.SessionStatus;
import jakarta.persistence.EntityManagerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.test.StepVerifier;

/**
 * {@code fullpower} 范式专属的 {@code Spring WebFlux} 函数式路由 + {@code Spring Data R2DBC} + {@code Reactive Redis}
 * + {@code ReactiveMongoTemplate} 高频读平面完整端到端契约测试（成绩办法 V8 第 5、6、7 条）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.r2dbc.url=r2dbc:h2:mem:///rbac3_reactive_shared;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.backend-strategy=fullpower",
            "server.address=127.0.0.1",
            "app.reactive.admission.enabled=true",
            "app.reactive.diagnostics.enabled=true",
            "app.reactive.request-timeout=3s"
        })
@ActiveProfiles("reactive")
@AutoConfigureWebTestClient
@ContextConfiguration(initializers = TestInfraInitializer.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FullPowerReactiveWebFluxR2dbcContractTest {

    private static final String SHARED_H2_JDBC_URL =
            "jdbc:h2:mem:rbac3_reactive_shared;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    private static final AtomicBoolean SEEDED = new AtomicBoolean(false);
    private static String issuedBearerToken;
    private static String issuedCenterAdminToken;
    private static long seededUserId;
    private static long seededSecondUserId;
    private static long seededRootDeptId;
    private static String originalUserMac;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private FieldEncryptionPort fieldEncryptionPort;

    @Autowired
    private RowIntegrityMacPort rowIntegrityMacPort;

    @Autowired
    private PasswordCryptoPort passwordCryptoPort;

    @Autowired
    private JwtTokenPort jwtTokenPort;

    @Autowired
    private ReactiveStringRedisTemplate reactiveRedisTemplate;

    @Autowired
    private ReactiveMongoTemplate reactiveMongoTemplate;

    @Autowired
    private MeterRegistry meters;

    @SpyBean
    private FullPowerReactiveSessionPort reactiveSessionPortSpy;

    @SpyBean
    private FullPowerReactiveReadPort reactiveReadPortSpy;

    @BeforeEach
    void seedSharedH2SchemaOnceOutsideReactiveContext() throws Exception {
        if (!SEEDED.compareAndSet(false, true)) {
            return;
        }
        String ddl = new String(new ClassPathResource("schema.sql").getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        Instant now = Instant.parse("2026-12-09T08:00:00Z");
        Instant exp = Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);

        try (Connection conn = DriverManager.getConnection(SHARED_H2_JDBC_URL, "sa", "");
                Statement stmt = conn.createStatement()) {
            for (String sql : ddl.split(";")) {
                String trimmed = sql.trim();
                if (!trimmed.isEmpty()) {
                    stmt.execute(trimmed);
                }
            }

            long sysId = insertAndReturnId(conn,
                    "INSERT INTO sys_system(code, name, status, system_grant_version, version) VALUES ('course-project-management', '课程项目管理系统', 'ENABLED', 1, 0)");
            stmt.executeUpdate("INSERT INTO sys_constraint_owner VALUES (0, NULL)");
            stmt.executeUpdate("INSERT INTO sys_constraint_owner VALUES (" + sysId + ", " + sysId + ")");
            for (String cat : new String[] {
                "USER_ROLE_CARDINALITY", "USER_ROLE_MUTUAL_EXCLUSION", "USER_ROLE_CO_OCCURRENCE",
                "ROLE_PERMISSION_CARDINALITY", "ROLE_PERMISSION_MUTUAL_EXCLUSION", "ROLE_PERMISSION_CO_OCCURRENCE"
            }) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO sys_system_constraint_switch(system_id, category, enabled, version) VALUES (?, ?, TRUE, 0)")) {
                    ps.setLong(1, sysId);
                    ps.setString(2, cat);
                    ps.executeUpdate();
                }
            }

            seededRootDeptId = insertAndReturnId(conn,
                    "INSERT INTO sys_department(parent_id, code, name, path, status, version) VALUES (NULL, 'XMU', '厦门大学', '/1/', 'ENABLED', 0)");

            long deanRole = insertAndReturnId(conn,
                    "INSERT INTO sys_role(code, name, description, status, builtin, closure_version, version) VALUES ('COLLEGE_DEAN', '学院教学院长', '', 'ENABLED', FALSE, 1, 0)");
            long auditorRole = insertAndReturnId(conn,
                    "INSERT INTO sys_role(code, name, description, status, builtin, closure_version, version) VALUES ('COURSE_AUDITOR', '学院课程审核员', '', 'ENABLED', FALSE, 1, 0)");
            long leaderRole = insertAndReturnId(conn,
                    "INSERT INTO sys_role(code, name, description, status, builtin, closure_version, version) VALUES ('COURSE_LEADER', '课程组长', '', 'ENABLED', FALSE, 1, 0)");
            long teacherRole = insertAndReturnId(conn,
                    "INSERT INTO sys_role(code, name, description, status, builtin, closure_version, version) VALUES ('teacher', '任课教师', '', 'ENABLED', FALSE, 1, 0)");

            stmt.executeUpdate("INSERT INTO sys_role_hierarchy(senior_role_id, junior_role_id) VALUES (" + deanRole + "," + auditorRole + ")");
            stmt.executeUpdate("INSERT INTO sys_role_hierarchy(senior_role_id, junior_role_id) VALUES (" + deanRole + "," + leaderRole + ")");
            stmt.executeUpdate("INSERT INTO sys_role_hierarchy(senior_role_id, junior_role_id) VALUES (" + auditorRole + "," + teacherRole + ")");
            stmt.executeUpdate("INSERT INTO sys_role_hierarchy(senior_role_id, junior_role_id) VALUES (" + leaderRole + "," + teacherRole + ")");

            long uiLogin = insertAndReturnId(conn,
                    "INSERT INTO sys_ui_resource(system_id, parent_id, type, code, frontend_name, label_zh, frontend_path, description_zh, status, protected_core, version) "
                            + "VALUES (" + sysId + ", NULL, 'MENU', 'LOGIN', 'LOGIN', '登录', '/entry', '登录', 'ENABLED', FALSE, 0)");
            long uiMco = insertAndReturnId(conn,
                    "INSERT INTO sys_ui_resource(system_id, parent_id, type, code, frontend_name, label_zh, frontend_path, description_zh, status, protected_core, version) "
                            + "VALUES (" + sysId + ", " + uiLogin + ", 'MENU', 'MCO', 'MCO', '课程管理', '/courses', '课程管理', 'ENABLED', FALSE, 0)");
            long uiMcor = insertAndReturnId(conn,
                    "INSERT INTO sys_ui_resource(system_id, parent_id, type, code, frontend_name, label_zh, frontend_path, description_zh, status, protected_core, version) "
                            + "VALUES (" + sysId + ", " + uiMco + ", 'BUTTON', 'MCOR', 'MCOR', '课程审核', NULL, '课程审核', 'ENABLED', FALSE, 0)");
            long uiMtrc = insertAndReturnId(conn,
                    "INSERT INTO sys_ui_resource(system_id, parent_id, type, code, frontend_name, label_zh, frontend_path, description_zh, status, protected_core, version) "
                            + "VALUES (" + sysId + ", " + uiLogin + ", 'BUTTON', 'MTRC', 'MTRC', '统一选人', NULL, '统一选人', 'ENABLED', FALSE, 0)");

            long apiCv = insertAndReturnId(conn,
                    "INSERT INTO sys_api_operation(system_id, operation_id, method, path_template, access_policy, enabled, protected_core, version) "
                            + "VALUES (" + sysId + ", 'CV', 'GET', '/courses', 'PROTECTED', TRUE, FALSE, 0)");
            long apiCr = insertAndReturnId(conn,
                    "INSERT INTO sys_api_operation(system_id, operation_id, method, path_template, access_policy, enabled, protected_core, version) "
                            + "VALUES (" + sysId + ", 'CR', 'POST', '/courses/{id}/review', 'PROTECTED', TRUE, FALSE, 0)");
            long apiUl = insertAndReturnId(conn,
                    "INSERT INTO sys_api_operation(system_id, operation_id, method, path_template, access_policy, enabled, protected_core, version) "
                            + "VALUES (" + sysId + ", 'UL', 'GET', '/auth/departments', 'PROTECTED', TRUE, FALSE, 0)");

            stmt.executeUpdate("INSERT INTO sys_ui_api_mapping(system_id, ui_resource_id, api_operation_id) VALUES (" + sysId + "," + uiMco + "," + apiCv + ")");
            stmt.executeUpdate("INSERT INTO sys_ui_api_mapping(system_id, ui_resource_id, api_operation_id) VALUES (" + sysId + "," + uiMcor + "," + apiCr + ")");
            stmt.executeUpdate("INSERT INTO sys_ui_api_mapping(system_id, ui_resource_id, api_operation_id) VALUES (" + sysId + "," + uiMtrc + "," + apiUl + ")");

            String macVer = rowIntegrityMacPort.currentMacKeyVersion();
            insertSignedGrant(conn, sysId, teacherRole, uiLogin, now, macVer);
            insertSignedGrant(conn, sysId, teacherRole, uiMco, now, macVer);
            insertSignedGrant(conn, sysId, auditorRole, uiMcor, now, macVer);
            insertSignedGrant(conn, sysId, leaderRole, uiMtrc, now, macVer);

            String subject = "sso-reactive-dean";
            String pwdHash = passwordCryptoPort.hashNewPassword("Rbac3@2026");
            EncryptedField encName = fieldEncryptionPort.encryptUserPii(subject, "name", "林响应式院长");
            EncryptedField encNo = fieldEncryptionPort.encryptUserPii(subject, "no", "R2026");
            EncryptedField encPhone = fieldEncryptionPort.encryptUserPii(subject, "phone", "13900001111");
            String piiVer = fieldEncryptionPort.currentKeyVersion();
            originalUserMac = rowIntegrityMacPort.signUserRow(
                    subject, "R2026", pwdHash,
                    encName.ciphertextBase64(), encName.nonceBase64(),
                    encNo.ciphertextBase64(), encNo.nonceBase64(),
                    encPhone.ciphertextBase64(), encPhone.nonceBase64(),
                    piiVer, seededRootDeptId, "ACTIVE", 0L, 0L, false, 0, null, now, macVer);

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sys_user(subject, username, password_hash, name_ciphertext, name_nonce, name_lookup_hmac, "
                            + "no_ciphertext, no_nonce, no_lookup_hmac, phone_ciphertext, phone_nonce, phone_lookup_hmac, "
                            + "pii_key_version, department_id, status, token_version, user_role_version, must_change_password, "
                            + "failed_login_count, locked_until, version, created_at, integrity_mac, mac_key_version) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 0, 0, FALSE, 0, NULL, 0, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, subject);
                ps.setString(2, "R2026");
                ps.setString(3, pwdHash);
                ps.setString(4, encName.ciphertextBase64());
                ps.setString(5, encName.nonceBase64());
                ps.setString(6, encName.blindIndexHmac());
                ps.setString(7, encNo.ciphertextBase64());
                ps.setString(8, encNo.nonceBase64());
                ps.setString(9, encNo.blindIndexHmac());
                ps.setString(10, encPhone.ciphertextBase64());
                ps.setString(11, encPhone.nonceBase64());
                ps.setString(12, encPhone.blindIndexHmac());
                ps.setString(13, piiVer);
                ps.setLong(14, seededRootDeptId);
                ps.setTimestamp(15, Timestamp.from(now));
                ps.setString(16, originalUserMac);
                ps.setString(17, macVer);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    seededUserId = rs.getLong(1);
                }
            }

            String urMac = rowIntegrityMacPort.signUserRoleRelation(seededUserId, deanRole, null, now, macVer);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sys_user_role(user_id, role_id, assigned_by, assigned_at, integrity_mac, mac_key_version) VALUES (?, ?, NULL, ?, ?, ?)")) {
                ps.setLong(1, seededUserId);
                ps.setLong(2, deanRole);
                ps.setTimestamp(3, Timestamp.from(now));
                ps.setString(4, urMac);
                ps.setString(5, macVer);
                ps.executeUpdate();
            }

            long sessionId;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sys_session(user_id, system_id, status, expires_at, created_at, version) VALUES (?, ?, 'ACTIVE', ?, ?, 0)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, seededUserId);
                ps.setLong(2, sysId);
                ps.setTimestamp(3, Timestamp.from(exp));
                ps.setTimestamp(4, Timestamp.from(now));
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    sessionId = rs.getLong(1);
                }
            }
            stmt.executeUpdate("INSERT INTO sys_session_active_role(session_id, role_id) VALUES (" + sessionId + "," + deanRole + ")");

            IssuedAccessToken issued = jwtTokenPort.issueToken(subject, sessionId, "course-project-management", 0L);
            issuedBearerToken = issued.accessToken();

            // 增补第二名同部门活动教师以验证 Flux 流式分页累加器（pageSize=1 时 total=2 且仅返回当前页 1 条）
            String subject2 = "sso-reactive-teacher-2";
            EncryptedField encName2 = fieldEncryptionPort.encryptUserPii(subject2, "name", "陈流式讲师");
            EncryptedField encNo2 = fieldEncryptionPort.encryptUserPii(subject2, "no", "R2027");
            EncryptedField encPhone2 = fieldEncryptionPort.encryptUserPii(subject2, "phone", "13900002222");
            String mac2 = rowIntegrityMacPort.signUserRow(
                    subject2, "R2027", pwdHash,
                    encName2.ciphertextBase64(), encName2.nonceBase64(),
                    encNo2.ciphertextBase64(), encNo2.nonceBase64(),
                    encPhone2.ciphertextBase64(), encPhone2.nonceBase64(),
                    piiVer, seededRootDeptId, "ACTIVE", 0L, 0L, false, 0, null, now, macVer);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sys_user(subject, username, password_hash, name_ciphertext, name_nonce, name_lookup_hmac, "
                            + "no_ciphertext, no_nonce, no_lookup_hmac, phone_ciphertext, phone_nonce, phone_lookup_hmac, "
                            + "pii_key_version, department_id, status, token_version, user_role_version, must_change_password, "
                            + "failed_login_count, locked_until, version, created_at, integrity_mac, mac_key_version) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 0, 0, FALSE, 0, NULL, 0, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, subject2);
                ps.setString(2, "R2027");
                ps.setString(3, pwdHash);
                ps.setString(4, encName2.ciphertextBase64());
                ps.setString(5, encName2.nonceBase64());
                ps.setString(6, encName2.blindIndexHmac());
                ps.setString(7, encNo2.ciphertextBase64());
                ps.setString(8, encNo2.nonceBase64());
                ps.setString(9, encNo2.blindIndexHmac());
                ps.setString(10, encPhone2.ciphertextBase64());
                ps.setString(11, encPhone2.nonceBase64());
                ps.setString(12, encPhone2.blindIndexHmac());
                ps.setString(13, piiVer);
                ps.setLong(14, seededRootDeptId);
                ps.setTimestamp(15, Timestamp.from(now));
                ps.setString(16, mac2);
                ps.setString(17, macVer);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    seededSecondUserId = rs.getLong(1);
                }
            }

            // 初始化 rbac-center 系统与 evaluateAuthorization 映射，以验证第 9 个响应式高频接口 POST /api/v1/authorization/evaluations
            long rbacSysId = insertAndReturnId(conn,
                    "INSERT INTO sys_system(code, name, status, system_grant_version, version) VALUES ('rbac-center', '统一身份与权限中心', 'ENABLED', 1, 0)");
            stmt.executeUpdate("INSERT INTO sys_constraint_owner VALUES (" + rbacSysId + ", " + rbacSysId + ")");
            for (String cat : new String[] {
                "USER_ROLE_CARDINALITY", "USER_ROLE_MUTUAL_EXCLUSION", "USER_ROLE_CO_OCCURRENCE",
                "ROLE_PERMISSION_CARDINALITY", "ROLE_PERMISSION_MUTUAL_EXCLUSION", "ROLE_PERMISSION_CO_OCCURRENCE"
            }) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO sys_system_constraint_switch(system_id, category, enabled, version) VALUES (?, ?, TRUE, 0)")) {
                    ps.setLong(1, rbacSysId);
                    ps.setString(2, cat);
                    ps.executeUpdate();
                }
            }
            long centerLoginUi = insertAndReturnId(conn,
                    "INSERT INTO sys_ui_resource(system_id, parent_id, type, code, frontend_name, label_zh, frontend_path, description_zh, status, protected_core, version) "
                            + "VALUES (" + rbacSysId + ", NULL, 'MENU', 'LOGIN', 'LOGIN', '登录中心', '/login', '登录中心', 'ENABLED', TRUE, 0)");
            long centerSimUi = insertAndReturnId(conn,
                    "INSERT INTO sys_ui_resource(system_id, parent_id, type, code, frontend_name, label_zh, frontend_path, description_zh, status, protected_core, version) "
                            + "VALUES (" + rbacSysId + ", " + centerLoginUi + ", 'MENU', 'AUTHZ_SIM_VIEW', 'AUTHZ_SIM_VIEW', '鉴权模拟检查', '/rbac3/session-authz', '鉴权模拟', 'ENABLED', TRUE, 0)");
            long centerEvalApi = insertAndReturnId(conn,
                    "INSERT INTO sys_api_operation(system_id, operation_id, method, path_template, access_policy, enabled, protected_core, version) "
                            + "VALUES (" + rbacSysId + ", 'evaluateAuthorization', 'POST', '/api/v1/authorization/evaluations', 'PROTECTED', TRUE, TRUE, 0)");
            stmt.executeUpdate("INSERT INTO sys_ui_api_mapping(system_id, ui_resource_id, api_operation_id) VALUES ("
                    + rbacSysId + "," + centerSimUi + "," + centerEvalApi + ")");
            insertSignedGrant(conn, rbacSysId, deanRole, centerLoginUi, now, macVer);
            insertSignedGrant(conn, rbacSysId, deanRole, centerSimUi, now, macVer);

            long centerSessionId;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO sys_session(user_id, system_id, status, expires_at, created_at, version) VALUES (?, ?, 'ACTIVE', ?, ?, 0)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, seededUserId);
                ps.setLong(2, rbacSysId);
                ps.setTimestamp(3, Timestamp.from(exp));
                ps.setTimestamp(4, Timestamp.from(now));
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    rs.next();
                    centerSessionId = rs.getLong(1);
                }
            }
            stmt.executeUpdate("INSERT INTO sys_session_active_role(session_id, role_id) VALUES (" + centerSessionId + "," + deanRole + ")");
            issuedCenterAdminToken = jwtTokenPort.issueToken(subject, centerSessionId, "rbac-center", 0L).accessToken();
        }
    }

    @Test
    @Order(1)
    void reactiveContext_hasZeroBlockingDataSourceOrJpaEntityManager() {
        assertThat(applicationContext.getBeanNamesForType(DataSource.class)).isEmpty();
        assertThat(applicationContext.getBeanNamesForType(EntityManagerFactory.class)).isEmpty();
    }

    @Test
    @Order(2)
    void reactiveRouterAndR2dbc_servesAll9HighFrequencyEndpoints_populatesReactiveRedis_andLogsToReactiveMongo() {
        // 1. /auth/me（菱形继承汇聚 + R2DBC 三表 HMAC 验签 + AES 解密）
        webTestClient.get().uri("/auth/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-Trace-Id")
                .expectBody()
                .jsonPath("$.subject").isEqualTo("sso-reactive-dean")
                .jsonPath("$.roles.length()").isEqualTo(4)
                .jsonPath("$.permissions").value((java.util.List<String> perms) ->
                        assertThat(perms).contains("LOGIN", "MCO", "MCOR", "MTRC", "CV", "CR", "UL"));

        // 3. /auth/api-permissions 与 /auth/api-permissions/{operationId}（原样回显 operationId！）
        webTestClient.get().uri("/auth/api-permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.operationIds").value((java.util.List<String> ops) ->
                        assertThat(ops).contains("CV", "CR", "UL"));

        webTestClient.get().uri("/auth/api-permissions/CR")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.operationId").isEqualTo("CR")
                .jsonPath("$.allowed").isEqualTo(true);

        // 4. /auth/permissions/{permission} 与 /auth/session/active-roles
        webTestClient.get().uri("/auth/permissions/MCOR")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.permission").isEqualTo("MCOR")
                .jsonPath("$.allowed").isEqualTo(true);

        webTestClient.get().uri("/auth/session/active-roles")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.conflict").isEqualTo(false)
                .jsonPath("$.activatableRoles[0].code").isEqualTo("COLLEGE_DEAN");

        // 5. 外部组织目录三接口（R2DBC + AES-256-GCM 解密 + Flux 流式有界分页累加器 + Reactive Redis 读缓存）
        webTestClient.get().uri("/auth/departments")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-RBAC3-Plane", "fullpower-reactive")
                .expectBody()
                .jsonPath("$.items[0].code").isEqualTo("XMU");

        webTestClient.get().uri("/auth/departments/" + seededRootDeptId + "/users?page=1&pageSize=1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.total").isEqualTo(2)
                .jsonPath("$.items.length()").isEqualTo(1)
                .jsonPath("$.items[0].name").isEqualTo("林响应式院长")
                .jsonPath("$.items[0].no").isEqualTo("R2026");

        webTestClient.get().uri("/auth/departments/" + seededRootDeptId + "/users?page=2&pageSize=1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.total").isEqualTo(2)
                .jsonPath("$.items.length()").isEqualTo(1)
                .jsonPath("$.items[0].name").isEqualTo("陈流式讲师");

        // 分页边界值测试：pageSize=100 合法，pageSize=0 与 pageSize=101 快速拒绝 400 INVALID_ARGUMENT
        webTestClient.get().uri("/auth/departments/" + seededRootDeptId + "/users?page=1&pageSize=100")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.total").isEqualTo(2);

        webTestClient.get().uri("/auth/departments/" + seededRootDeptId + "/users?page=1&pageSize=0")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");

        webTestClient.get().uri("/auth/departments/" + seededRootDeptId + "/users?page=1&pageSize=101")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");

        webTestClient.get().uri("/auth/users/sso-reactive-dean")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userId").isEqualTo("sso-reactive-dean")
                .jsonPath("$.name").isEqualTo("林响应式院长");

        // 6. 第 9 个 NFR-04 高频业务接口：POST /api/v1/authorization/evaluations（AUTHZ-01 响应式无状态模拟鉴权）
        webTestClient.post().uri("/api/v1/authorization/evaluations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedCenterAdminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"systemCode\":\"course-project-management\",\"userId\":" + seededUserId + ",\"apiOperationId\":\"CR\"}")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-RBAC3-Plane", "fullpower-reactive")
                .expectBody()
                .jsonPath("$.data.allowed").isEqualTo(true)
                .jsonPath("$.data.traceId").isNotEmpty()
                .jsonPath("$.traceId").isNotEmpty();

        // 业务拒绝（200 OK + allowed=false）vs 跨系统受众令牌越权（403 AdminErrorEnvelope）vs 用户不存在（404）
        webTestClient.post().uri("/api/v1/authorization/evaluations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedCenterAdminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"systemCode\":\"course-project-management\",\"userId\":" + seededSecondUserId + ",\"apiOperationId\":\"CR\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.data.allowed").isEqualTo(false);

        webTestClient.post().uri("/api/v1/authorization/evaluations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"systemCode\":\"course-project-management\",\"userId\":" + seededUserId + ",\"apiOperationId\":\"CR\"}")
                .exchange()
                .expectStatus().isForbidden()
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("CROSS_SYSTEM_AUDIENCE_MISMATCH")
                .jsonPath("$.traceId").isNotEmpty();

        webTestClient.post().uri("/api/v1/authorization/evaluations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedCenterAdminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"systemCode\":\"course-project-management\",\"userId\":999999,\"apiOperationId\":\"CR\"}")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("USER_NOT_FOUND");

        // 7. 验证同一次 WebFlux 请求内直接复用认证过滤器已校验的 FullPowerUserSession，查询服务层 0 次重复调用 loadFullPowerSessionReactive！
        org.mockito.Mockito.verify(reactiveSessionPortSpy, org.mockito.Mockito.never())
                .loadFullPowerSessionReactive(org.mockito.Mockito.anyLong(), org.mockito.Mockito.anyString());

        // 8. 使用 StepVerifier 校验 Reactive Redis 已写入作用域快照键与目录缓存键，且 ReactiveMongoTemplate 已非阻塞落库运行日志
        StepVerifier.create(reactiveRedisTemplate.keys("rbac:authz:v2:course-project-management:*").collectList())
                .assertNext(keys -> assertThat(keys).isNotEmpty())
                .verifyComplete();

        StepVerifier.create(reactiveMongoTemplate.count(
                        Query.query(Criteria.where("backendStrategy").is("fullpower-reactive")),
                        "rbac_operation_logs"))
                .assertNext(count -> assertThat(count).isGreaterThan(0L))
                .verifyComplete();
    }

    @Test
    @Order(3)
    void reactiveR2dbcPlane_enforcesRowHmacTamperFailClosed503() throws Exception {
        try (Connection conn = DriverManager.getConnection(SHARED_H2_JDBC_URL, "sa", "");
                PreparedStatement ps = conn.prepareStatement("UPDATE sys_user SET integrity_mac = ? WHERE id = ?")) {
            ps.setString(1, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
            ps.setLong(2, seededUserId);
            ps.executeUpdate();
        }
        try {
            webTestClient.get().uri("/auth/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                    .exchange()
                    .expectStatus().isEqualTo(503)
                    .expectBody()
                    .jsonPath("$.code").isEqualTo("DATA_INTEGRITY_UNAVAILABLE");
        } finally {
            try (Connection conn = DriverManager.getConnection(SHARED_H2_JDBC_URL, "sa", "");
                    PreparedStatement ps = conn.prepareStatement("UPDATE sys_user SET integrity_mac = ? WHERE id = ?")) {
                ps.setString(1, originalUserMac);
                ps.setLong(2, seededUserId);
                ps.executeUpdate();
            }
        }
    }

    /** 真实 DB 执行计数覆盖撤销点读与用户部门联表，确认返回的操作者管辖路径。 */
    @Test
    @Order(6)
    void authenticationReadsRevocationAndVerifiedUserDepartmentInTwoStatements() {
        var claims = jwtTokenPort.parseAndVerify(issuedBearerToken);
        var sql = meters.get("rbac.reactive.sql.executed").counter();
        double before = sql.count();
        var user = reactiveReadPortSpy.verifyRevocationAndLoadUserReactive(claims.jti(), claims.subject(), claims.tokenVersion())
                .block(Duration.ofSeconds(3));
        assertThat(user.userId()).isEqualTo(seededUserId);
        assertThat(user.departmentId()).isEqualTo(seededRootDeptId);
        assertThat(user.departmentPath()).isNotBlank();
        assertThat(sql.count() - before).isEqualTo(2);
    }

    /** 认证时限取消源订阅，向客户端返回可识别的错误，并容许后续正常认证。 */
    @Test
    @Order(7)
    void requestTimeoutCancelsAuthentication_andInvalidTokenRemainsUnauthorized() {
        String invalid = issuedBearerToken.substring(0, issuedBearerToken.lastIndexOf('.') + 1) + "AAAA";
        webTestClient.get().uri("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + invalid)
                .exchange().expectStatus().isUnauthorized();
        AtomicBoolean cancelled = new AtomicBoolean();
        org.mockito.Mockito.doReturn(reactor.core.publisher.Mono.never().doOnCancel(() -> cancelled.set(true)))
                .when(reactiveReadPortSpy).verifyRevocationAndLoadUserReactive(
                        org.mockito.Mockito.anyString(), org.mockito.Mockito.anyString(), org.mockito.Mockito.anyLong());
        try {
            webTestClient.get().uri("/auth/api-permissions").header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                    .exchange().expectStatus().isEqualTo(503).expectBody()
                    .jsonPath("$.code").isEqualTo("AUTHORIZATION_STATE_UNAVAILABLE");
            assertThat(cancelled).isTrue();
        } finally {
            org.mockito.Mockito.reset(reactiveReadPortSpy);
        }
        webTestClient.get().uri("/auth/api-permissions").header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange().expectStatus().isOk();
    }

    /** 热缓存命中也必须重新检查已撤销的令牌。 */
    @Test
    @Order(8)
    void revokedTokenFailsEvenWhenSnapshotIsWarm() throws Exception {
        var claims = jwtTokenPort.parseAndVerify(issuedBearerToken);
        webTestClient.get().uri("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange().expectStatus().isOk();
        try (Connection conn = DriverManager.getConnection(SHARED_H2_JDBC_URL, "sa", "");
                PreparedStatement insert = conn.prepareStatement(
                        "INSERT INTO sys_token_revocation(jti, subject, expires_at, created_at) VALUES (?, ?, ?, ?)")) {
            insert.setString(1, claims.jti());
            insert.setString(2, claims.subject());
            insert.setTimestamp(3, Timestamp.from(claims.expiresAt()));
            insert.setTimestamp(4, Timestamp.from(Instant.now()));
            insert.executeUpdate();
            try {
                webTestClient.get().uri("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                        .exchange().expectStatus().isUnauthorized().expectBody()
                        .jsonPath("$.code").isEqualTo("TOKEN_REVOKED");
            } finally {
                try (PreparedStatement delete = conn.prepareStatement("DELETE FROM sys_token_revocation WHERE jti = ?")) {
                    delete.setString(1, claims.jti());
                    delete.executeUpdate();
                }
            }
        }
    }

    /** 部门分页在响应前继续验签页外候选行。 */
    @Test
    @Order(9)
    void departmentPageFailsClosedForTamperedRowOutsideRequestedPage() throws Exception {
        String cacheKey = "rbac:reactive:dept-users:" + seededRootDeptId + "::1:1";
        reactiveRedisTemplate.delete(cacheKey).block(Duration.ofSeconds(3));
        try (Connection conn = DriverManager.getConnection(SHARED_H2_JDBC_URL, "sa", "");
                PreparedStatement read = conn.prepareStatement("SELECT integrity_mac FROM sys_user WHERE id = ?");
                PreparedStatement update = conn.prepareStatement("UPDATE sys_user SET integrity_mac = ? WHERE id = ?")) {
            read.setLong(1, seededSecondUserId);
            String originalMac;
            try (ResultSet rows = read.executeQuery()) {
                assertThat(rows.next()).isTrue();
                originalMac = rows.getString(1);
            }
            update.setLong(2, seededSecondUserId);
            update.setString(1, "f".repeat(64));
            update.executeUpdate();
            try {
                webTestClient.get().uri("/auth/departments/" + seededRootDeptId + "/users?page=1&pageSize=1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                        .exchange().expectStatus().isEqualTo(503).expectBody()
                        .jsonPath("$.code").isEqualTo("DATA_INTEGRITY_UNAVAILABLE");
            } finally {
                update.setString(1, originalMac);
                update.executeUpdate();
            }
        }
    }

    /** 已缓存的快照只能用于仍然有效且版本相符的会话。 */
    @Test
    @Order(10)
    void changedSessionVersionUsesNewSnapshotAndRevokedSessionIsRejected() throws Exception {
        var claims = jwtTokenPort.parseAndVerify(issuedBearerToken);
        var user = reactiveReadPortSpy.verifyRevocationAndLoadUserReactive(claims.jti(), claims.subject(), claims.tokenVersion())
                .block(Duration.ofSeconds(3));
        var previous = reactiveReadPortSpy.loadSessionHeaderForVerifiedUserReactive(user, claims.sessionId(), claims.audienceSystemCode())
                .block(Duration.ofSeconds(3));
        var wrongVersionToken = jwtTokenPort.issueToken(claims.subject(), claims.sessionId(), claims.audienceSystemCode(),
                claims.tokenVersion() + 1);
        webTestClient.get().uri("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + wrongVersionToken.accessToken())
                .exchange().expectStatus().isUnauthorized().expectBody().jsonPath("$.code").isEqualTo("TOKEN_REVOKED");

        try (Connection conn = DriverManager.getConnection(SHARED_H2_JDBC_URL, "sa", "");
                PreparedStatement update = conn.prepareStatement("UPDATE sys_session SET status = ?, version = ? WHERE id = ?")) {
            update.setLong(3, claims.sessionId());
            update.setString(1, "ACTIVE");
            update.setLong(2, previous.sessionVersion() + 1);
            update.executeUpdate();
            try {
                webTestClient.get().uri("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                        .exchange().expectStatus().isOk();
                String newKey = AuthzSnapshotCachePort.buildScopedKey(previous.systemCode(), previous.sessionId(),
                        previous.tokenVersion(), previous.sessionVersion() + 1, previous.systemGrantVersion(),
                        previous.activeRoleClosureVersions());
                assertThat(reactiveRedisTemplate.hasKey(newKey).block(Duration.ofSeconds(3))).isTrue();
                update.setString(1, "REVOKED");
                update.executeUpdate();
                webTestClient.get().uri("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                        .exchange().expectStatus().isUnauthorized().expectBody()
                        .jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
            } finally {
                update.setString(1, "ACTIVE");
                update.setLong(2, previous.sessionVersion());
                update.executeUpdate();
            }
        }
    }

    /** 可激活角色按会话顺序展示，空集合只跳过角色字典查询。 */
    @Test
    @Order(11)
    void activeRoleDisplayPreservesOrderAndSkipsTheEmptyLookup() throws Exception {
        try (Connection conn = DriverManager.getConnection(SHARED_H2_JDBC_URL, "sa", "");
                Statement query = conn.createStatement();
                ResultSet rows = query.executeQuery("SELECT id FROM sys_role WHERE code IN ('COLLEGE_DEAN', 'teacher') ORDER BY id")) {
            assertThat(rows.next()).isTrue();
            long dean = rows.getLong(1);
            assertThat(rows.next()).isTrue();
            long teacher = rows.getLong(1);
            var sql = meters.get("rbac.reactive.sql.executed").counter();
            double start = sql.count();
            var snapshot = reactiveReadPortSpy.buildSessionActiveRolesSnapshotReactive(
                            roleDisplaySession(List.of(teacher, Long.MAX_VALUE, dean)))
                    .block(Duration.ofSeconds(3));
            double afterDisplay = sql.count();
            assertThat(snapshot.activatableRoles()).extracting(FullPowerActivatableRole::id).containsExactly(teacher, dean);
            var emptySnapshot = reactiveReadPortSpy.buildSessionActiveRolesSnapshotReactive(roleDisplaySession(List.of()))
                    .block(Duration.ofSeconds(3));
            assertThat(emptySnapshot.activatableRoles()).isEmpty();
            assertThat(emptySnapshot.dynamicConstraints()).isEqualTo(snapshot.dynamicConstraints());
            assertThat(afterDisplay - start).isEqualTo(sql.count() - afterDisplay + 1);
        }
    }

    /** 为 API5 的展示投影提供会话输入，其他授权字段复用空集合。 */
    private FullPowerUserSession roleDisplaySession(List<Long> activatableIds) {
        var claims = jwtTokenPort.parseAndVerify(issuedBearerToken);
        return new FullPowerUserSession(claims.sessionId(), seededUserId, claims.subject(), claims.audienceSystemCode(),
                SessionStatus.ACTIVE, claims.expiresAt(), 0L, false, List.of(), activatableIds,
                List.of(), List.of(), List.of(), List.of(), null);
    }

    @Test
    @Order(12)
    void reactiveDepartmentSearchMatchesDepartmentCodesAndNames() {
        for (String keyword : List.of(" xmU ", "厦门")) {
            webTestClient.get().uri(b -> b.path("/auth/departments").queryParam("keyword", keyword).build())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                    .exchange().expectStatus().isOk().expectBody()
                    .jsonPath("$.items[0].code").isEqualTo("XMU")
                    .jsonPath("$.total").isEqualTo(1);
        }
        webTestClient.get().uri(b -> b.path("/auth/departments")
                        .queryParam("parentId", seededRootDeptId).queryParam("pageSize", 1).build())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.total").isEqualTo(0)
                .jsonPath("$.items").isEmpty();
    }

    @Test
    @Order(13)
    void reactiveDepartmentMembersMatchSubjectNumberAndNameAndRetainTotalBeyondLastPage() {
        String members = "/auth/departments/" + seededRootDeptId + "/users";
        for (String keyword : List.of("teacher-2", " r2027 ", "陈流式")) {
            webTestClient.get().uri(b -> b.path(members).queryParam("keyword", keyword).build())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                    .exchange().expectStatus().isOk().expectBody()
                    .jsonPath("$.total").isEqualTo(1)
                    .jsonPath("$.items[0].userId").isEqualTo("sso-reactive-teacher-2");
        }
        webTestClient.get().uri(members + "?keyword=R202&page=3&pageSize=1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.total").isEqualTo(2)
                .jsonPath("$.items").isEmpty();
        webTestClient.get().uri(members + "?keyword=nonexistent")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.total").isEqualTo(0);
    }

    @Test
    @Order(14)
    void reactiveDirectoryReturnsNotFoundForAnUnknownDepartmentOrSubject() {
        webTestClient.get().uri("/auth/departments/999999/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange().expectStatus().isNotFound().expectBody()
                .jsonPath("$.code").isEqualTo("DEPARTMENT_NOT_FOUND");
        webTestClient.get().uri("/auth/users/qa-unknown-subject")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange().expectStatus().isNotFound().expectBody()
                .jsonPath("$.code").isEqualTo("USER_NOT_FOUND");
    }

    @Test
    @Order(15)
    void reactiveDirectoryRebuildsAnUnreadableLocalCacheEntry() {
        String key = "rbac:reactive:dept-page:root:XMU:1:9";
        var values = reactiveRedisTemplate.opsForValue();
        var ttl = Duration.ofSeconds(30);
        try {
            for (String staleEntry : List.of("null", "obsolete-cache-format")) {
                assertThat(values.set(key, staleEntry, ttl).block(Duration.ofSeconds(3))).isTrue();
                webTestClient.get().uri("/auth/departments?keyword=XMU&page=1&pageSize=9")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                        .exchange().expectStatus().isOk().expectBody()
                        .jsonPath("$.items[0].code").isEqualTo("XMU")
                        .jsonPath("$.total").isEqualTo(1);
                assertThat(values.get(key).block(Duration.ofSeconds(3))).contains("\"code\":\"XMU\"");
            }
        } finally {
            reactiveRedisTemplate.delete(key).block(Duration.ofSeconds(3));
        }
    }

    @Test
    @Order(16)
    void reactiveSessionDisplayProjectsEnabledDynamicRulesAndTheirRoleReferences() throws Exception {
        try (Connection conn = DriverManager.getConnection(SHARED_H2_JDBC_URL, "sa", "");
                var sql = conn.createStatement()) {
            long systemId = fixtureId(conn, "SELECT id FROM sys_system WHERE code = 'course-project-management'");
            long dean = fixtureId(conn, "SELECT id FROM sys_role WHERE code = 'COLLEGE_DEAN'");
            long auditor = fixtureId(conn, "SELECT id FROM sys_role WHERE code = 'COURSE_AUDITOR'");
            long teacher = fixtureId(conn, "SELECT id FROM sys_role WHERE code = 'teacher'");
            long login = fixtureId(conn, "SELECT id FROM sys_ui_resource WHERE code = 'LOGIN' AND system_id = " + systemId);
            long courses = fixtureId(conn, "SELECT id FROM sys_ui_resource WHERE code = 'MCO' AND system_id = " + systemId);
            long approve = fixtureId(conn, "SELECT id FROM sys_ui_resource WHERE code = 'MCOR' AND system_id = " + systemId);
            String switchRow = " WHERE system_id = " + systemId + " AND category = 'ROLE_PERMISSION_CARDINALITY'";
            try {
                long dsd = insertRule(conn, systemId, "QA_HINT_MUTUAL", "USER_ROLE", "MUTUAL_EXCLUSION", "DSD",
                        null, 1, "ENABLED");
                long co = insertRule(conn, systemId, "QA_HINT_PAIR", "USER_ROLE", "CO_OCCURRENCE", "DYNAMIC_CO",
                        null, null, "ENABLED");
                insertRule(conn, systemId, "QA_HINT_COUNT", "USER_ROLE", "CARDINALITY", "SESSION_ROLE_COUNT",
                        0, 3, "ENABLED");
                insertRule(conn, systemId, "QA_HINT_DISABLED", "USER_ROLE", "CO_OCCURRENCE", "DYNAMIC_CO",
                        null, null, "DISABLED");
                long uiMutex = insertRule(conn, systemId, "QA_HINT_UI_MUTEX", "ROLE_PERMISSION", "MUTUAL_EXCLUSION",
                        "UI_MUTUAL_EXCLUSION", null, 1, "ENABLED");
                long uiPair = insertRule(conn, systemId, "QA_HINT_UI_PAIR", "ROLE_PERMISSION", "CO_OCCURRENCE",
                        "UI_CO_OCCURRENCE", null, null, "ENABLED");
                long uiCount = insertRule(conn, systemId, "QA_HINT_UI_COUNT", "ROLE_PERMISSION", "CARDINALITY",
                        "PERMISSION_ROLE_COUNT", 1, 3, "ENABLED");
                long holderCount = insertRule(conn, 0L, "QA_HINT_HOLDER_COUNT", "USER_ROLE", "CARDINALITY",
                        "ROLE_HOLDER_COUNT", 0, 3, "ENABLED");
                sql.executeUpdate("UPDATE sys_system_constraint_switch SET enabled = FALSE" + switchRow);
                sql.executeUpdate("INSERT INTO sys_constraint_role_member(constraint_id, role_id, member_role) VALUES "
                        + "(" + dsd + "," + dean + ",'MEMBER'),(" + dsd + "," + auditor + ",'MEMBER'),"
                        + "(" + co + "," + dean + ",'ANTECEDENT'),(" + co + "," + auditor + ",'CONSEQUENT'),"
                        + "(" + holderCount + "," + teacher + ",'TARGET')");
                sql.executeUpdate("INSERT INTO sys_constraint_ui_member(constraint_id, system_id, ui_resource_id, member_role) VALUES "
                        + "(" + uiMutex + "," + systemId + "," + login + ",'MEMBER'),"
                        + "(" + uiMutex + "," + systemId + "," + courses + ",'MEMBER'),"
                        + "(" + uiPair + "," + systemId + "," + courses + ",'ANTECEDENT'),"
                        + "(" + uiPair + "," + systemId + "," + approve + ",'CONSEQUENT'),"
                        + "(" + uiCount + "," + systemId + "," + login + ",'TARGET')");
                var snapshot = reactiveReadPortSpy.buildSessionActiveRolesSnapshotReactive(roleDisplaySession(List.of(dean)))
                        .block(Duration.ofSeconds(5));
                assertThat(snapshot).isNotNull();
                assertThat(snapshot.activatableRoles()).singleElement().satisfies(role -> assertThat(role.code()).isEqualTo("COLLEGE_DEAN"));
                assertThat(snapshot.dynamicConstraints()).satisfiesExactly(
                        hint -> {
                            assertThat(hint.code()).isEqualTo("QA_HINT_MUTUAL");
                            assertThat(hint.maxCount()).isEqualTo(1);
                            assertThat(hint.relatedRoleIds()).containsExactlyInAnyOrder(dean, auditor);
                        },
                        hint -> {
                            assertThat(hint.code()).isEqualTo("QA_HINT_PAIR");
                            assertThat(hint.relatedRoleIds()).containsExactly(dean, auditor);
                        },
                        hint -> {
                            assertThat(hint.code()).isEqualTo("QA_HINT_COUNT");
                            assertThat(hint.minCount()).isZero();
                            assertThat(hint.maxCount()).isEqualTo(3);
                        });
            } finally {
                sql.executeUpdate("UPDATE sys_system_constraint_switch SET enabled = TRUE" + switchRow);
                String ruleFilter = " WHERE system_id IN (0, " + systemId + ") AND code LIKE 'QA_HINT_%'";
                String ruleIds = "(SELECT id FROM sys_constraint_rule" + ruleFilter + ")";
                sql.executeUpdate("DELETE FROM sys_constraint_ui_member WHERE constraint_id IN " + ruleIds);
                sql.executeUpdate("DELETE FROM sys_constraint_role_member WHERE constraint_id IN " + ruleIds);
                sql.executeUpdate("DELETE FROM sys_constraint_rule" + ruleFilter);
            }
        }
    }

    private static long fixtureId(Connection conn, String select) throws Exception {
        try (var stmt = conn.createStatement(); ResultSet rows = stmt.executeQuery(select)) {
            assertThat(rows.next()).isTrue();
            return rows.getLong(1);
        }
    }

    private static long insertRule(Connection conn, long systemId, String code, String dimension, String kind,
            String scope, Integer minCount, Integer maxCount, String status) throws Exception {
        try (PreparedStatement insert = conn.prepareStatement("""
                INSERT INTO sys_constraint_rule(system_id, code, name, dimension, kind, scope, min_count, max_count, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS)) {
            insert.setLong(1, systemId);
            insert.setString(2, code);
            insert.setString(3, code);
            insert.setString(4, dimension);
            insert.setString(5, kind);
            insert.setString(6, scope);
            insert.setObject(7, minCount);
            insert.setObject(8, maxCount);
            insert.setString(9, status);
            insert.executeUpdate();
            try (ResultSet rows = insert.getGeneratedKeys()) {
                assertThat(rows.next()).isTrue();
                return rows.getLong(1);
            }
        }
    }

    @Test
    @Order(4)
    void reactiveR2dbcPlane_mapsDriverConnectionResetTo503AuthorizationStateUnavailable_andExtractsSqlState() {
        io.r2dbc.spi.R2dbcNonTransientResourceException driverReset =
                new io.r2dbc.spi.R2dbcNonTransientResourceException(
                        "Connection unexpectedly closed [FAIL_NON_SERIALIZED]", "08S01", 1047);
        org.springframework.dao.DataAccessResourceFailureException wrapped =
                new org.springframework.dao.DataAccessResourceFailureException(
                        "Failed to obtain R2DBC Connection", driverReset);

        DataResourceExceptionDiagnostics.DriverFailureInfo info =
                DataResourceExceptionDiagnostics.inspectDriverFailure(wrapped);
        assertThat(DataResourceExceptionDiagnostics.isDataResourceFailure(wrapped)).isTrue();
        assertThat(info.driverExceptionType()).isEqualTo(io.r2dbc.spi.R2dbcNonTransientResourceException.class.getName());
        assertThat(info.sqlState()).isEqualTo("08S01");
        assertThat(info.vendorErrorCode()).isEqualTo(1047);

        org.mockito.Mockito.doReturn(reactor.core.publisher.Mono.error(wrapped))
                .when(reactiveReadPortSpy)
                .verifyRevocationAndLoadUserReactive(
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.anyLong());
        try {
            webTestClient.get().uri("/auth/session/active-roles")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                    .exchange()
                    .expectStatus().isEqualTo(503)
                    .expectHeader().exists("X-Trace-Id")
                    .expectBody()
                    .jsonPath("$.code").isEqualTo("AUTHORIZATION_STATE_UNAVAILABLE");

            webTestClient.post().uri("/api/v1/authorization/evaluations")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedCenterAdminToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"systemCode\":\"course-project-management\",\"userId\":" + seededUserId + ",\"apiOperationId\":\"CR\"}")
                    .exchange()
                    .expectStatus().isEqualTo(503)
                    .expectHeader().exists("X-Trace-Id")
                    .expectBody()
                    .jsonPath("$.error.code").isEqualTo("AUTHORIZATION_STATE_UNAVAILABLE")
                    .jsonPath("$.error.status").isEqualTo(503)
                    .jsonPath("$.traceId").isNotEmpty();
        } finally {
            org.mockito.Mockito.reset(reactiveReadPortSpy);
        }
    }

    @Test
    @Order(5)
    void dualPlaneDeploymentConfigs_routeAll9ReactiveEndpointsToWebFluxPlane_andKeepWritesOnMvcPlane() throws Exception {
        Path repoRoot = Path.of("..").toAbsolutePath().normalize();
        String nginxConf = Files.readString(repoRoot.resolve("deploy/rbac3-fullpower-nginx.conf"), StandardCharsets.UTF_8);
        String stackYml = Files.readString(repoRoot.resolve("deploy/rbac3-fullpower-stack.yml"), StandardCharsets.UTF_8);

        assertThat(nginxConf)
                .contains("rbac-reactive:${RBAC_REACTIVE_PORT}")
                .contains("auth/session/active-roles")
                .contains("$rbac3_session_active_roles_upstream")
                .contains("api/v1/authorization/evaluations")
                .contains("$rbac3_authz_evaluations_upstream")
                .contains("proxy_pass http://rbac-backend:${RBAC_PORT};");
        assertThat(stackYml)
                .contains("rbac-reactive:")
                .contains("SPRING_PROFILES_ACTIVE: reactive")
                .contains("REACTIVE_SERVER_PORT: '8082'")
                .contains("rbac3-fullpower-nginx.conf");
    }

    private void insertSignedGrant(
            Connection conn, long sysId, long roleId, long uiId, Instant grantedAt, String macVer) throws Exception {
        String mac = rowIntegrityMacPort.signRoleUiGrantRelation(sysId, roleId, uiId, grantedAt, macVer);
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO sys_role_ui_resource(system_id, role_id, ui_resource_id, granted_at, integrity_mac, mac_key_version) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setLong(1, sysId);
            ps.setLong(2, roleId);
            ps.setLong(3, uiId);
            ps.setTimestamp(4, Timestamp.from(grantedAt));
            ps.setString(5, mac);
            ps.setString(6, macVer);
            ps.executeUpdate();
        }
    }

    private static long insertAndReturnId(Connection conn, String sql) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
