package com.xmu.rbac3;

import static org.assertj.core.api.Assertions.assertThat;

import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.RowIntegrityMacPort;
import jakarta.persistence.EntityManagerFactory;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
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
            "app.backend-strategy=fullpower"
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
    private static long seededUserId;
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
        // 1. /.well-known/jwks.json
        webTestClient.get().uri("/.well-known/jwks.json")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.keys[0].alg").isEqualTo("RS256");

        // 2. /auth/me（菱形继承汇聚 + R2DBC 三表 HMAC 验签 + AES 解密）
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

        // 5. 外部组织目录三接口（R2DBC + AES-256-GCM 解密 + Reactive Redis 读缓存）
        webTestClient.get().uri("/auth/departments")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.items[0].code").isEqualTo("XMU");

        webTestClient.get().uri("/auth/departments/" + seededRootDeptId + "/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.items[0].name").isEqualTo("林响应式院长")
                .jsonPath("$.items[0].no").isEqualTo("R2026");

        webTestClient.get().uri("/auth/users/sso-reactive-dean")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + issuedBearerToken)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userId").isEqualTo("sso-reactive-dean")
                .jsonPath("$.name").isEqualTo("林响应式院长");

        // 6. 使用 StepVerifier 校验 Reactive Redis 已写入作用域快照键与目录缓存键，且 ReactiveMongoTemplate 已非阻塞落库运行日志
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
