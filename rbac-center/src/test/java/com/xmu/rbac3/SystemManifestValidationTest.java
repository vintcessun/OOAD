package com.xmu.rbac3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.governance.SystemResourceGovernanceService;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.ApiOperationRecord;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.NewApiOperationSpec;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.SystemRecord;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UiApiBindingPair;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UiResourceRecord;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UpdatedApiOperationSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ApiInitialState;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ApiOperationCatalogItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.CreateApiOperationCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.CreateUiResourceCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestApiItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestUiItem;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.ManifestValidationIssue;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemManifestCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.SystemResourceCatalogResult;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UpdateApiOperationCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UpdateUiResourceCommand;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataIntegrityViolationException;

class SystemManifestValidationTest {
    private static final String SYSTEM_CODE = "test-system";
    private static final SystemRecord SYSTEM = new SystemRecord(1L, SYSTEM_CODE, "测试系统", "ENABLED", 1L, 0L);
    private static final UiResourceRecord LOGIN = node(1L, null, "MENU", "LOGIN", "登录", null, true);
    private static final UiResourceRecord DIRECTORY = node(2L, 1L, "DIRECTORY", "GROUP", "分组", null, false);
    private static final UiResourceRecord VIEW = node(3L, 2L, "MENU", "VIEW", "查询", "/view", false);
    private static final UiResourceRecord ACTION = node(4L, 3L, "BUTTON", "ACTION", "操作", null, false);

    private final SystemResourcePersistencePort persistence = mock(SystemResourcePersistencePort.class);
    private final MutationAuditRecorder audit = mock(MutationAuditRecorder.class);
    private final StaticConstraintCompliancePolicy compliance = mock(StaticConstraintCompliancePolicy.class);
    private final SystemResourceGovernanceService service = new SystemResourceGovernanceService(
            persistence, mock(OperatorPrivilegeCeilingPolicy.class), compliance,
            mock(CurrentOperatorProvider.class), audit);

    @BeforeEach
    void existingCatalog() {
        when(persistence.findSystemByCode(SYSTEM_CODE)).thenReturn(Optional.of(SYSTEM));
        when(persistence.listUiResourcesBySystem(SYSTEM.id())).thenReturn(List.of(LOGIN, DIRECTORY, VIEW, ACTION));
        when(persistence.listApiOperationsBySystem(SYSTEM.id())).thenReturn(List.of(
                new ApiOperationRecord(1L, SYSTEM.id(), "view", "GET", "/view", "PROTECTED", true, false, 0L)));
    }

    @Test
    void res02PreviewReportsChangesAndNormalizesDuplicateBindingsWithoutWriting() {
        var preview = service.previewSystemManifest(new SystemManifestCommand(" " + SYSTEM_CODE + " ", List.of(
                ui("LOGIN", null, " menu ", " 登录 ", null, ""),
                ui("VIEW", " GROUP ", "MENU", "查询管理", "/view", " enabled "),
                ui("EXPORT", "VIEW", "BUTTON", "导出", null, null)),
                List.of(
                        new ManifestApiItem("view", " get ", "/view", " protected ", null,
                                Arrays.asList(null, "", " VIEW ", "VIEW")),
                        new ManifestApiItem("export", "POST", "/view/export", "PROTECTED", "ENABLED", List.of("EXPORT")),
                        new ManifestApiItem("help", "GET", "/help", "PUBLIC", null, null),
                        new ManifestApiItem("draft", "POST", "/draft", "PROTECTED", "DISABLED", null))));

        assertThat(preview.valid()).isTrue();
        assertThat(preview.addedUiCodes()).containsExactly("EXPORT");
        assertThat(preview.updatedUiCodes()).containsExactly("VIEW");
        assertThat(preview.unchangedUiCodes()).containsExactly("LOGIN");
        assertThat(preview.untouchedExistingUiCodes()).containsExactly("GROUP", "ACTION");
        assertThat(preview.updatedApiOperationIds()).containsExactly("view");
        assertThat(preview.addedApiOperationIds()).containsExactly("export", "help", "draft");
        assertThat(preview.totalDeclaredMappings()).isEqualTo(2);
        verify(persistence, never()).persistValidatedManifest(any(), anyList(), anyList());
        verifyNoInteractions(audit);
    }

    @Test
    void res02PreviewIdentifiesInvalidHierarchyAndApiBindingsAndSyncRejectsTheWholeManifest() {
        when(persistence.isUiResourceGrantedToAnyRole(VIEW.id())).thenReturn(true);
        var command = new SystemManifestCommand(SYSTEM_CODE, List.of(
                ui(null, null, null, null, null, null),
                ui("LOGIN", "GROUP", "MENU", "登录", null, "DISABLED"),
                ui("LOGIN", null, "MENU", "重复", null, "ENABLED"),
                ui("VIEW", "GROUP", "DIRECTORY", "查询", null, "ENABLED"),
                ui("EMPTY_PARENT", null, null, "", null, "UNKNOWN"),
                ui("DANGLING", "UNKNOWN", "MENU", "找不到父节点", null, "ENABLED"),
                ui("CHILD_OF_BUTTON", "ACTION", "MENU", "按钮子项", null, "ENABLED"),
                ui("LOOP_ONE", "LOOP_TWO", "MENU", "循环一", null, "ENABLED"),
                ui("LOOP_TWO", "LOOP_ONE", "MENU", "循环二", null, "ENABLED")),
                List.of(
                        new ManifestApiItem(null, null, null, null, null, null),
                        new ManifestApiItem("badSyntax", null, null, null, null, null),
                        new ManifestApiItem("publicBound", "GET", "/same", "PUBLIC", "ENABLED", List.of("GROUP", "MISSING")),
                        new ManifestApiItem("duplicateRoute", "GET", "/same", "AUTHENTICATED", "", List.of()),
                        new ManifestApiItem("duplicateRoute", "POST", "/another", "AUTHENTICATED", "", null),
                        new ManifestApiItem("unbound", "POST", "relative", "PROTECTED", "ENABLED", List.of())));

        var preview = service.previewSystemManifest(command);
        assertThat(preview.valid()).isFalse();
        assertIssue(preview.issues(), "LOGIN", "禁止通过清单停用");
        assertIssue(preview.issues(), "LOGIN", "重复");
        assertIssue(preview.issues(), "VIEW", "已存在角色直接授权");
        assertIssue(preview.issues(), "EMPTY_PARENT", "必须指定上级");
        assertIssue(preview.issues(), "DANGLING", "父节点不存在");
        assertIssue(preview.issues(), "CHILD_OF_BUTTON", "为 BUTTON");
        assertIssue(preview.issues(), "LOOP_ONE", "形成环路");
        assertIssue(preview.issues(), "LOOP_TWO", "形成环路");
        assertIssue(preview.issues(), "badSyntax", "HTTP 方法");
        assertIssue(preview.issues(), "publicBound", "不适用界面节点映射");
        assertIssue(preview.issues(), "publicBound", "不可作为授权来源");
        assertIssue(preview.issues(), "publicBound", "权限编码不存在");
        assertIssue(preview.issues(), "duplicateRoute", "路径模板");
        assertIssue(preview.issues(), "duplicateRoute", "重复的 operationId");
        assertIssue(preview.issues(), "unbound", "pathTemplate");
        assertIssue(preview.issues(), "unbound", "至少关联一个");

        var rejected = assertThrows(BusinessException.class, () -> service.syncSystemManifest(command));
        assertThat(rejected.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT);
        assertThat(rejected.details()).containsEntry("issues", preview.issues());
        verify(persistence, never()).persistValidatedManifest(any(), anyList(), anyList());
        verifyNoInteractions(audit);
    }

    @Test
    void res02SyncSendsParentsToPersistenceBeforeTheirChildren() {
        when(persistence.listApiOperationsBySystem(SYSTEM.id())).thenReturn(List.of());
        when(persistence.findSystemById(SYSTEM.id())).thenReturn(Optional.of(SYSTEM));
        var catalog = new SystemResourceCatalogResult(1L, SYSTEM_CODE, SYSTEM.name(), "ENABLED", 1L, List.of(), List.of());
        when(persistence.assembleCatalog(SYSTEM)).thenReturn(catalog);
        var parent = ui("MANAGE", "LOGIN", "MENU", "管理", "/manage", "ENABLED");
        var child = ui("APPROVE", "MANAGE", "BUTTON", "审批", null, "ENABLED");
        var api = new ManifestApiItem("approve", "POST", "/manage/approve", "PROTECTED", null, List.of("APPROVE"));

        assertThat(service.syncSystemManifest(new SystemManifestCommand(SYSTEM_CODE, List.of(child, parent), List.of(api))))
                .isEqualTo(catalog);
        verify(persistence).persistValidatedManifest(SYSTEM, List.of(parent, child), List.of(api));
    }

    @Test
    void res02StopsBeforeComplianceAuditAndCatalogResponseWhenManifestWriteFails() {
        when(persistence.listApiOperationsBySystem(SYSTEM.id())).thenReturn(List.of());
        var item = ui("REPORT", "LOGIN", "MENU", "报表", "/reports", "ENABLED");
        var api = new ManifestApiItem("report", "GET", "/reports", "PROTECTED", "ENABLED", List.of("REPORT"));
        var command = new SystemManifestCommand(SYSTEM_CODE, List.of(item), List.of(api));
        var rejection = new DataIntegrityViolationException("fixture write failure after an earlier row");
        doThrow(rejection).when(persistence).persistValidatedManifest(SYSTEM, List.of(item), List.of(api));

        assertThat(assertThrows(DataIntegrityViolationException.class, () -> service.syncSystemManifest(command)))
                .isSameAs(rejection);
        verify(persistence, never()).assembleCatalog(any());
        verifyNoInteractions(compliance, audit);
    }

    @Test
    void res02PreviewRequiresAKnownSystemAndLoginRoot() {
        var blank = assertThrows(BusinessException.class, () ->
                service.previewSystemManifest(new SystemManifestCommand(" ", null, null)));
        assertThat(blank.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT);
        var missing = assertThrows(BusinessException.class, () ->
                service.previewSystemManifest(new SystemManifestCommand("missing", null, null)));
        assertThat(missing.errorCode()).isEqualTo(BusinessErrorCode.SYSTEM_NOT_FOUND);

        when(persistence.listUiResourcesBySystem(SYSTEM.id())).thenReturn(List.of());
        var preview = service.previewSystemManifest(new SystemManifestCommand(SYSTEM_CODE, null, null));
        assertThat(preview.valid()).isFalse();
        assertIssue(preview.issues(), "LOGIN", "系统必须包含顶层");
    }

    @ParameterizedTest(name = "{2}")
    @MethodSource("invalidDirectApiRegistrations")
    void res02RejectsInvalidDirectApiRegistrationBeforePersistence(CreateApiOperationCommand command,
            BusinessErrorCode code, String reason) {
        when(persistence.findApiOperationBySystemAndOpId(SYSTEM.id(), "view"))
                .thenReturn(Optional.of(new ApiOperationRecord(1L, SYSTEM.id(), "view", "GET", "/view", "PROTECTED", true, false, 0L)));

        var rejected = assertThrows(BusinessException.class, () -> service.createApiOperation(command));
        assertThat(rejected.errorCode()).isEqualTo(code);
        assertThat(rejected).hasMessageContaining(reason);
        verify(persistence, never()).insertEnabledApiOperation(any(), any());
        verify(persistence, never()).insertDisabledApiOperation(any(), any());
    }

    private static Stream<Arguments> invalidDirectApiRegistrations() {
        return Stream.of(
                Arguments.of(api("view", "POST", "/duplicate", "PUBLIC", null),
                        BusinessErrorCode.CONFLICT, "operationId 已存在"),
                Arguments.of(api("otherView", "GET", "/view", "AUTHENTICATED", null),
                        BusinessErrorCode.CONFLICT, "相同 HTTP 方法与路径"),
                Arguments.of(api("badMethod", "TRACE", "/new", "PUBLIC", null),
                        BusinessErrorCode.INVALID_ARGUMENT, "HTTP 方法"),
                Arguments.of(api("relative", "GET", "new", "PUBLIC", null),
                        BusinessErrorCode.INVALID_ARGUMENT, "必须以 / 开头"),
                Arguments.of(api("unbound", "POST", "/new", "PROTECTED", null),
                        BusinessErrorCode.INVALID_ARGUMENT, "至少绑定一个"),
                Arguments.of(api("publicBound", "POST", "/new", "PUBLIC", Set.of(VIEW.id())),
                        BusinessErrorCode.INVALID_ARGUMENT, "不适用界面权限映射"),
                Arguments.of(api("missingUi", "POST", "/new", "PROTECTED", Set.of(999L)),
                        BusinessErrorCode.INVALID_ARGUMENT, "不属于同一业务系统"),
                Arguments.of(api("directoryUi", "POST", "/new", "PROTECTED", Set.of(DIRECTORY.id())),
                        BusinessErrorCode.INVALID_ARGUMENT, "目录"));
    }

    @Test
    void res02AllowsUnboundDraftButRequiresMappingBeforeEnabling() {
        var draft = new ApiOperationCatalogItem(2L, "draft", "POST", "/draft", "PROTECTED",
                false, false, 0L, true, List.of(), List.of());
        var spec = new NewApiOperationSpec(SYSTEM.id(), "draft", "POST", "/draft", "PROTECTED", Set.of());
        when(persistence.insertDisabledApiOperation(SYSTEM, spec)).thenReturn(draft);
        when(persistence.findSystemById(SYSTEM.id())).thenReturn(Optional.of(SYSTEM));
        when(persistence.findApiOperationById(draft.id())).thenReturn(Optional.of(
                new ApiOperationRecord(draft.id(), SYSTEM.id(), "draft", "POST", "/draft", "PROTECTED", false, false, 0L)));

        assertThat(service.createApiOperation(new CreateApiOperationCommand(
                SYSTEM_CODE, "draft", " post ", "/draft", "PROTECTED", ApiInitialState.DISABLED, null))).isEqualTo(draft);
        var rejected = assertThrows(BusinessException.class, () -> service.enableApiOperation(draft.id(), 0L));
        assertThat(rejected.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT);
        verify(persistence, never()).markApiOperationEnabled(any(), anyLong());
    }

    @Test
    void res02UpdatesOrdinaryRouteAndPreservesCoreRoute() {
        var core = new ApiOperationRecord(1L, SYSTEM.id(), "view", "GET", "/view", "PROTECTED", true, true, 3L);
        var editable = new ApiOperationRecord(2L, SYSTEM.id(), "help", "GET", "/help", "PUBLIC", true, false, 1L);
        when(persistence.findApiOperationById(1L)).thenReturn(Optional.of(core));
        when(persistence.findApiOperationById(2L)).thenReturn(Optional.of(editable));
        when(persistence.findSystemById(SYSTEM.id())).thenReturn(Optional.of(SYSTEM));
        when(persistence.listApiOperationsBySystem(SYSTEM.id())).thenReturn(List.of(core, editable));
        var protectedChange = assertThrows(BusinessException.class, () -> service.updateApiOperation(
                new UpdateApiOperationCommand(1L, "GET", "/elsewhere", "PROTECTED", Set.of(VIEW.id()), 3L)));
        assertThat(protectedChange.errorCode()).isEqualTo(BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN);
        var stale = assertThrows(BusinessException.class, () -> service.updateApiOperation(
                new UpdateApiOperationCommand(2L, "GET", "/help", "AUTHENTICATED", null, 0L)));
        assertThat(stale.errorCode()).isEqualTo(BusinessErrorCode.VERSION_CONFLICT);
        var spec = new UpdatedApiOperationSpec(2L, SYSTEM.id(), "GET", "/help", "AUTHENTICATED", Set.of());
        var updated = new ApiOperationCatalogItem(2L, "help", "GET", "/help", "AUTHENTICATED",
                true, false, 2L, false, List.of(), List.of());
        when(persistence.saveUpdatedApiOperation(SYSTEM, spec)).thenReturn(updated);

        assertThat(service.updateApiOperation(new UpdateApiOperationCommand(
                2L, "GET", "/help", "AUTHENTICATED", null, 1L))).isEqualTo(updated);
        verify(persistence).saveUpdatedApiOperation(SYSTEM, spec);
    }

    @Test
    void res01RejectsConvertingParentsAndReferencedNodesToIncompatibleTypes() {
        when(persistence.findSystemById(SYSTEM.id())).thenReturn(Optional.of(SYSTEM));
        when(persistence.findUiResourceById(LOGIN.id())).thenReturn(Optional.of(LOGIN));
        when(persistence.findUiResourceById(VIEW.id())).thenReturn(Optional.of(VIEW));
        when(persistence.listUiApiBindingsBySystem(SYSTEM.id())).thenReturn(List.of(new UiApiBindingPair(VIEW.id(), 1L)));

        assertThat(assertThrows(BusinessException.class, () -> service.updateUiResource(
                new UpdateUiResourceCommand(LOGIN.id(), null, "DIRECTORY", null, "登录", null, null, 0L))))
                .hasMessageContaining("无父节点的 MENU");
        assertThat(assertThrows(BusinessException.class, () -> service.updateUiResource(
                new UpdateUiResourceCommand(VIEW.id(), DIRECTORY.id(), "DIRECTORY", null, "查询", null, null, 0L))))
                .hasMessageContaining("已绑定后端 API");
        assertThat(assertThrows(BusinessException.class, () -> service.updateUiResource(
                new UpdateUiResourceCommand(VIEW.id(), DIRECTORY.id(), "BUTTON", null, "查询", null, null, 0L))))
                .hasMessageContaining("存在下级子节点");
        assertThat(assertThrows(BusinessException.class, () -> service.createUiResource(
                new CreateUiResourceCommand(SYSTEM_CODE, ACTION.id(), "MENU", "CHILD", null, "子节点", null, null))))
                .hasMessageContaining("叶级操作节点");
        assertThat(assertThrows(BusinessException.class, () -> service.createUiResource(
                new CreateUiResourceCommand(SYSTEM_CODE, null, "MENU", "ANOTHER_ROOT", null, "其他根", null, null))))
                .hasMessageContaining("唯一根入口");
        verify(persistence, never()).saveUpdatedUiResource(any(), any());
        verify(persistence, never()).insertUiResource(any(), any());
    }

    private static CreateApiOperationCommand api(String id, String method, String path, String policy, Set<Long> uiIds) {
        return new CreateApiOperationCommand(SYSTEM_CODE, id, method, path, policy, null, uiIds);
    }

    private static void assertIssue(List<ManifestValidationIssue> issues, String identifier, String reason) {
        assertThat(issues).anySatisfy(issue -> {
            assertThat(issue.identifier()).isEqualTo(identifier);
            assertThat(issue.reasonZh()).contains(reason);
        });
    }

    private static ManifestUiItem ui(String code, String parent, String type, String name, String path, String status) {
        return new ManifestUiItem(code, parent, type, name, null, path, null, status);
    }

    private static UiResourceRecord node(long id, Long parent, String type, String code, String name, String path,
            boolean protectedCore) {
        return new UiResourceRecord(id, SYSTEM.id(), parent, type, code, null, name, path, null, "ENABLED",
                protectedCore, 0L);
    }
}
