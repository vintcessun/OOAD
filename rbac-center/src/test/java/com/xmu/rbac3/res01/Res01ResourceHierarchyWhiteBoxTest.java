package com.xmu.rbac3.res01;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.governance.SystemResourceGovernanceService;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.ApiOperationRecord;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.SystemRecord;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UiApiBindingPair;
import com.xmu.rbac3.service.governance.port.SystemResourcePersistencePort.UiResourceRecord;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.CreateUiResourceCommand;
import com.xmu.rbac3.service.port.governance.SystemResourceGovernanceUseCase.UpdateUiResourceCommand;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.shared.policy.OperatorPrivilegeCeilingPolicy;
import com.xmu.rbac3.service.shared.policy.StaticConstraintCompliancePolicy;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class Res01ResourceHierarchyWhiteBoxTest {
    private static final String SYSTEM_CODE = "test-system";
    private static final SystemRecord SYSTEM = new SystemRecord(1L, SYSTEM_CODE, "测试系统", "ENABLED", 1L, 0L);
    private static final UiResourceRecord LOGIN = node(1L, null, "MENU", "LOGIN", "登录", null, true);
    private static final UiResourceRecord DIRECTORY = node(2L, 1L, "DIRECTORY", "GROUP", "分组", null, false);
    private static final UiResourceRecord VIEW = node(3L, 2L, "MENU", "VIEW", "查询", "/view", false);
    private static final UiResourceRecord ACTION = node(4L, 3L, "BUTTON", "ACTION", "操作", null, false);

    private final SystemResourcePersistencePort persistence = mock(SystemResourcePersistencePort.class);
    private final SystemResourceGovernanceService service = new SystemResourceGovernanceService(
            persistence, mock(OperatorPrivilegeCeilingPolicy.class), mock(StaticConstraintCompliancePolicy.class),
            mock(CurrentOperatorProvider.class), mock(MutationAuditRecorder.class));

    @BeforeEach
    void existingCatalog() {
        when(persistence.findSystemByCode(SYSTEM_CODE)).thenReturn(Optional.of(SYSTEM));
        when(persistence.listUiResourcesBySystem(SYSTEM.id())).thenReturn(List.of(LOGIN, DIRECTORY, VIEW, ACTION));
        when(persistence.listApiOperationsBySystem(SYSTEM.id())).thenReturn(List.of(
                new ApiOperationRecord(1L, SYSTEM.id(), "view", "GET", "/view", "PROTECTED", true, false, 0L)));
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

    private static UiResourceRecord node(long id, Long parent, String type, String code, String name, String path,
            boolean protectedCore) {
        return new UiResourceRecord(id, SYSTEM.id(), parent, type, code, null, name, path, null, "ENABLED",
                protectedCore, 0L);
    }
}
