package com.xmu.rbac3.authz01;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.shared.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.DomainDecisionStep;
import com.xmu.rbac3.service.shared.policy.AuthorizationSimulationPolicy.SimulationTargetQuery;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.AuthorizationSimulationInputSnapshot;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SimulationApiRouteSpec;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.SimulationRoleMeta;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class Authz01SimulationPolicyWhiteBoxTest {
    private static final String SYSTEM = "local-simulation";
    private static final long USER = 7L;
    private static final List<Long> ASSIGNED = List.of(1L, 2L);
    private static final Map<Long, SimulationRoleMeta> ROLES = Map.of(
            1L, new SimulationRoleMeta(1L, "EDITOR", "维护员", "ENABLED", 0L),
            2L, new SimulationRoleMeta(2L, "ARCHIVED", "归档角色", "DISABLED", 0L));
    private static final Map<Long, UiNodeSpec> UI = ui("ENABLED", "ENABLED", "ENABLED", "ENABLED");
    private static final Set<Long> FULL_GRANTS = Set.of(10L, 12L, 13L);

    private final AuthorizationSimulationPolicy policy = new AuthorizationSimulationPolicy(
            new ConstraintEvaluatorRegistry(List.of()));

    @ParameterizedTest
    @CsvSource({
            "/items/{id}, /items/25, GET, true",
            "/items/{id}, ' //items//25/?format=compact ', ' get ', true",
            "/items/{id}, /items, GET, false",
            "/items/{id}, /items/25/details, GET, false",
            "/items/{id}, /items/25, POST, false",
            "/items/*, /items/document, GET, true",
            "/items/*, /items/document/history, GET, false",
            "/items/**, /items, GET, true",
            "/items/**, /items/document/history, GET, true",
            "/**/detail, /detail, GET, true",
            "/**/detail, /items/archive/detail, GET, true",
            "/**/detail, /items/recent, GET, false",
            "/, /, GET, true",
            "/, /items, GET, false",
            "/, '?format=json', GET, true"
    })
    void authz01ResolvesRegisteredMethodAndPathTemplate(String template, String requestPath,
            String requestMethod, boolean allowed) {
        var target = route("read", template, "PROTECTED", true, Set.of(12L));
        var query = new SimulationTargetQuery(SYSTEM, USER, null, null, null, null, requestMethod, requestPath, "trace");
        var result = policy.simulate(snapshot(UI, FULL_GRANTS, List.of(target)), query);

        assertThat(result.allowed()).isEqualTo(allowed);
        if (allowed) {
            assertThat(result.matchedUiToApiMappings()).singleElement().asString().contains("VIEW -> read");
        } else {
            assertThat(result.matchedUiToApiMappings()).isEmpty();
            assertThat(result.reason()).contains("未在系统受控 API 路由表中登记");
        }
    }

    @ParameterizedTest(name = "{2}")
    @MethodSource("uiDenials")
    void authz01ExplainsSpecificUiDenial(Map<Long, UiNodeSpec> nodes, Set<Long> grants, String expectedReason,
            String targetCode, int expectedStepCount) {
        var report = policy.simulate(snapshot(nodes, grants, List.of()),
                new SimulationTargetQuery(SYSTEM, USER, null, null, targetCode, null, null, null, "trace"));
        assertThat(report.allowed()).isFalse();
        assertThat(report.reason()).contains(expectedReason);
        assertThat(report.decisionSteps()).hasSize(expectedStepCount).last()
                .extracting(DomainDecisionStep::passed).isEqualTo(false);
    }

    private static Stream<Arguments> uiDenials() {
        return Stream.of(
                Arguments.of(UI, FULL_GRANTS, "不存在 UI 权限短码", "MISSING", 5),
                Arguments.of(UI, FULL_GRANTS, "为目录", "GROUP", 5),
                Arguments.of(UI, Set.of(10L, 12L), "未获授 UI 权限", "EDIT", 5),
                Arguments.of(ui("ENABLED", "ENABLED", "ENABLED", "DISABLED"), FULL_GRANTS, "自身处于停用", "EDIT", 5),
                Arguments.of(ui("ENABLED", "DISABLED", "ENABLED", "ENABLED"), FULL_GRANTS, "祖先目录", "EDIT", 5),
                Arguments.of(ui("ENABLED", "ENABLED", "DISABLED", "ENABLED"), FULL_GRANTS, "祖先菜单", "EDIT", 5),
                Arguments.of(UI, Set.of(10L, 13L), "缺少祖先菜单", "EDIT", 5),
                Arguments.of(ui("DISABLED", "ENABLED", "ENABLED", "ENABLED"), FULL_GRANTS, "根菜单已停用", "EDIT", 4),
                Arguments.of(UI, Set.of(12L, 13L), "缺少目标系统顶层 LOGIN", "EDIT", 4),
                Arguments.of(Map.of(12L, UI.get(12L)), FULL_GRANTS, "未配置顶层 LOGIN", "EDIT", 4));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("apiAccessCases")
    void authz01ExplainsApiAccessPolicyAndMapping(String scenario, SimulationApiRouteSpec target,
            Set<Long> grants, boolean allowed, String reason) {
        var report = policy.simulate(snapshot(UI, grants, List.of(target)),
                new SimulationTargetQuery(SYSTEM, USER, null, null, null, " operation ", null, null, "trace"));
        assertThat(report.allowed()).isEqualTo(allowed);
        assertThat(report.reason()).contains(reason);
    }

    private static Stream<Arguments> apiAccessCases() {
        return Stream.of(
                Arguments.of("已停用", route("operation", "/x", "PUBLIC", false, Set.of()),
                        FULL_GRANTS, false, "当前已被停用"),
                Arguments.of("公开", route("operation", "/x", "PUBLIC", true, Set.of()),
                        FULL_GRANTS, true, "PUBLIC"),
                Arguments.of("仅需登录", route("operation", "/x", "AUTHENTICATED", true, Set.of()),
                        FULL_GRANTS, true, "AUTHENTICATED"),
                Arguments.of("未绑定", route("operation", "/x", "PROTECTED", true, Set.of()),
                        FULL_GRANTS, false, "缺少任何 UI"),
                Arguments.of("绑定未获授", route("operation", "/x", "PROTECTED", true, Set.of(13L, 99L)),
                        Set.of(10L, 12L), false, "未获授受保护 API"),
                Arguments.of("绑定节点祖先未获授", route("operation", "/x", "PROTECTED", true, Set.of(13L)),
                        Set.of(10L, 13L), false, "缺少祖先菜单"),
                Arguments.of("命中其中一个绑定", route("operation", "/x", "PROTECTED", true, Set.of(12L, 99L)),
                        FULL_GRANTS, true, "映射命中"));
    }

    @Test
    void authz01RejectsUnassignedOrDisabledRoleAndFiltersRecordedSessionRoles() {
        var absent = policy.simulate(snapshot(UI, FULL_GRANTS, List.of()), uiQuery(List.of(99L)));
        assertThat(absent.reason()).contains("未直接指派");
        var archived = policy.simulate(snapshot(UI, FULL_GRANTS, List.of()), uiQuery(List.of(2L)));
        assertThat(archived.reason()).contains("已停用角色");
        var recorded = new AuthorizationSimulationInputSnapshot(1L, SYSTEM, "ENABLED", 0L, USER,
                "test-subject", "ACTIVE", "/1/2/", ROLES, Set.of(1L), Map.of(), ASSIGNED,
                List.of(99L, 2L, 1L, 1L), UI, Map.of(1L, FULL_GRANTS), List.of(), Set.of(), List.of());
        var report = policy.simulate(recorded, uiQuery(null));
        assertThat(report.allowed()).isTrue();
        assertThat(report.simulatedActiveRoleIds()).containsExactly(1L);
        assertThat(recorded.sessionRecordedRoleIds()).containsExactly(99L, 2L, 1L, 1L);
    }

    @Test
    void authz01LimitsDelegatedInspectionToOperatorSubtree() {
        var actor = new OperatorContext(1L, "operator", "tester", "测试员", 2L, "/1/2/", 1L,
                "rbac-center", 0L, 0L, false, Set.of(), Set.of(), List.of(), Map.of());
        policy.assertOperatorCanInspectUser(actor, 1L, null);
        policy.assertOperatorCanInspectUser(actor, USER, "/1/2/9/");
        assertThat(assertThrows(BusinessException.class,
                () -> policy.assertOperatorCanInspectUser(actor, USER, "/1/20/")).errorCode())
                .isEqualTo(BusinessErrorCode.FORBIDDEN);
        assertThat(assertThrows(BusinessException.class,
                () -> policy.assertOperatorCanInspectUser(actor, USER, null)).errorCode())
                .isEqualTo(BusinessErrorCode.FORBIDDEN);
    }

    private static SimulationTargetQuery uiQuery(List<Long> simulatedIds) {
        return new SimulationTargetQuery(SYSTEM, USER, null, simulatedIds, "VIEW", null, null, null, "trace");
    }

    private static SimulationApiRouteSpec route(String op, String template, String policy, boolean enabled, Set<Long> ids) {
        return new SimulationApiRouteSpec(op, "GET", template, enabled, policy, ids);
    }

    private static Map<Long, UiNodeSpec> ui(String loginStatus, String directoryStatus, String menuStatus, String buttonStatus) {
        return Map.of(
                10L, new UiNodeSpec(10L, null, "MENU", "LOGIN", loginStatus, true),
                11L, new UiNodeSpec(11L, 10L, "DIRECTORY", "GROUP", directoryStatus, false),
                12L, new UiNodeSpec(12L, 11L, "MENU", "VIEW", menuStatus, false),
                13L, new UiNodeSpec(13L, 12L, "BUTTON", "EDIT", buttonStatus, false));
    }

    private static AuthorizationSimulationInputSnapshot snapshot(Map<Long, UiNodeSpec> ui, Set<Long> grants,
            List<SimulationApiRouteSpec> routes) {
        return new AuthorizationSimulationInputSnapshot(1L, SYSTEM, "ENABLED", 0L, USER, "test-subject", "ACTIVE",
                "/1/2/", ROLES, Set.of(1L), Map.of(), ASSIGNED, null, ui, Map.of(1L, grants),
                routes, Set.of(), List.of());
    }
}
