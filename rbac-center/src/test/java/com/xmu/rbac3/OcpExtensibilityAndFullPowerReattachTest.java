package com.xmu.rbac3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xmu.rbac3.service.fullpower.application.FullPowerChain1ApplicationServices.FullPowerRoleConstraintCatalogService;
import com.xmu.rbac3.service.fullpower.application.FullPowerChain2ApplicationServices.FullPowerIdentityCatalogService;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerIdentitySessionDomain.FullPowerUserSession;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleConstraintDomain.FullPowerRoleHierarchy;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintDimension;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluationContext;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintEvaluator;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKey;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintKind;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintViolationDetail;
import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.EnforcementPhase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleNodeItem;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 专门验证成绩办法 V8 第 1 条（约束开闭原则 OCP）与满血模型 {@code transient} 协作者序列化反序列化 {@code reattachCollaborators} 规范。
 */
@SpringBootTest(properties = {
    "app.backend-strategy=fullpower",
    "spring.datasource.url=jdbc:h2:mem:rbac3_ocp_reattach;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
@Import(OcpExtensibilityAndFullPowerReattachTest.TwelfthCustomConstraintConfig.class)
@ContextConfiguration(initializers = TestInfraInitializer.class)
class OcpExtensibilityAndFullPowerReattachTest {

    /**
     * 在零行修改任何既有生产 Service、Controller、聚合根或 {@code ConstraintEvaluatorRegistry} 的前提下，
     * 通过新增一个独立策略 Bean 扩展第 12 种约束子作用域：{@code EVEN_CLOSURE_ROLE_COUNT}（要求用户有效角色闭包数为偶数）。
     */
    @TestConfiguration
    static class TwelfthCustomConstraintConfig {

        @Bean
        ConstraintEvaluator twelfthEvenClosureConstraintEvaluator() {
            return new ConstraintEvaluator() {
                private final ConstraintKey key = new ConstraintKey(
                        ConstraintDimension.USER_ROLE, ConstraintKind.CARDINALITY, "EVEN_CLOSURE_ROLE_COUNT");

                @Override
                public ConstraintKey supportedKey() {
                    return key;
                }

                @Override
                public EnforcementPhase phase() {
                    return EnforcementPhase.STATIC_MUTATION;
                }

                @Override
                public void validateDefinition(ConstraintRuleSpec spec) {
                    if (spec.code() == null || spec.code().isBlank()) {
                        throw new BusinessException(BusinessErrorCode.INVALID_CONSTRAINT_DEFINITION, "第 12 类扩展约束编码不能为空");
                    }
                }

                @Override
                public List<ConstraintViolationDetail> evaluate(ConstraintRuleSpec rule, ConstraintEvaluationContext context) {
                    List<ConstraintViolationDetail> violations = new ArrayList<>();
                    for (Map.Entry<Long, Set<Long>> entry : context.staticUserClosures().entrySet()) {
                        int size = entry.getValue().size();
                        if (size > 0 && (size % 2 != 0)) {
                            violations.add(new ConstraintViolationDetail(
                                    rule.code(),
                                    rule.name(),
                                    key,
                                    "userId=" + entry.getKey(),
                                    "违反第 12 类扩展约束：用户有效角色闭包数必须为偶数，当前=" + size));
                        }
                    }
                    return violations;
                }
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private FullPowerIdentityCatalogService identityCatalogService;

    @Autowired
    private FullPowerRoleConstraintCatalogService roleConstraintCatalogService;

    @Test
    void ocpProof_twelfthConstraintEvaluator_autoRegistersAndEnforcesWithZeroProductionChanges() throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Rbac3@2026\",\"systemCode\":\"rbac-center\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String adminToken = objectMapper.readTree(loginRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("accessToken").asText();

        // 通过标准 API 提交第 12 种新 scope = EVEN_CLOSURE_ROLE_COUNT：
        // 基线用户 admin / student 有效角色闭包数为 1（奇数），新评估器立即被自动分派并拦截为 409！
        mockMvc.perform(post("/api/v1/systems/course-project-management/constraints")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"
                                + "\"code\":\"EXT_12TH_EVEN_CLOSURE\","
                                + "\"name\":\"扩展第12类偶数角色闭包约束\","
                                + "\"dimension\":\"USER_ROLE\","
                                + "\"kind\":\"CARDINALITY\","
                                + "\"scope\":\"EVEN_CLOSURE_ROLE_COUNT\""
                                + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.details.ruleCode").value("EXT_12TH_EVEN_CLOSURE"))
                .andExpect(jsonPath("$.error.details.scope").value("EVEN_CLOSURE_ROLE_COUNT"));
    }

    @Test
    void fullPowerSerializationProof_transientCollaboratorsAreStripped_andReattachRestoresDomainBehavior() throws Exception {
        // 1. 满血会话对象 FullPowerUserSession 序列化与 reattachCollaborators 验证
        FullPowerUserSession originalSession = new FullPowerUserSession(
                100L,
                1L,
                "sso-super-admin",
                "rbac-center",
                "ACTIVE",
                Instant.now().plusSeconds(3600),
                1L,
                false,
                List.of(),
                List.of(1L),
                List.of(1L),
                List.of("SUPER_ADMIN"),
                List.of("LOGIN", "ROLE_HIER_VIEW"),
                List.of("getGlobalRoleHierarchy"),
                identityCatalogService.collaborators());

        FullPowerUserSession deserializedSession = roundTripJavaSerialization(originalSession);
        // 未 reattachCollaborators 时调用需要协作者端口的行为必须快速失败（防止静默半残废状态）
        assertThatThrownBy(() -> deserializedSession.logout("Bearer dummy"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("reattachCollaborators");

        // 执行 reattachCollaborators 后恢复完整满血领域能力
        deserializedSession.reattachCollaborators(identityCatalogService.collaborators());
        assertThat(deserializedSession.evaluateApiPermission("getGlobalRoleHierarchy").allowed()).isTrue();

        // 2. 满血账号对象 FullPowerUserAccount 序列化与 reattachCollaborators 验证
        FullPowerUserAccount account = new FullPowerUserAccount(
                1L, "sso-super-admin", "admin", "$2a$10$hash", "ACTIVE", 0L, 0, null, Set.of(1L),
                identityCatalogService.collaborators());
        FullPowerUserAccount deserializedAccount = roundTripJavaSerialization(account);
        assertThatThrownBy(() -> deserializedAccount.changeMyPasswordAndRevokeSessions("old", "NewPass@2026"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("reattachCollaborators");
        deserializedAccount.reattachCollaborators(identityCatalogService.collaborators());

        // 3. 链路一满血角色继承图 FullPowerRoleHierarchy 序列化与 reattachCollaborators 验证
        FullPowerRoleHierarchy hierarchy = new FullPowerRoleHierarchy(
                List.of(new RoleNodeItem(1L, "R1", "角色1", "", "ENABLED", false, 1L, 0L)),
                Map.of())
                .reattachCollaborators(roleConstraintCatalogService.collaborators());
        assertThat(hierarchy.hasCollaboratorsAttached()).isTrue();
        FullPowerRoleHierarchy deserializedHierarchy = roundTripJavaSerialization(hierarchy);
        assertThat(deserializedHierarchy.hasCollaboratorsAttached()).isFalse();
        deserializedHierarchy.reattachCollaborators(roleConstraintCatalogService.collaborators());
        assertThat(deserializedHierarchy.hasCollaboratorsAttached()).isTrue();
    }

    @SuppressWarnings("unchecked")
    private static <T> T roundTripJavaSerialization(T source) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) {
            oos.writeObject(source);
        }
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) {
            return (T) ois.readObject();
        }
    }
}
