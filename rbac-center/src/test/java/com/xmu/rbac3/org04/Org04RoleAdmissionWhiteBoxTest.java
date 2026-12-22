package com.xmu.rbac3.org04;

import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anySet;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.xmu.rbac3.shared.DepartmentGovernanceWhiteBoxSupport;
import java.util.Set;
import org.junit.jupiter.api.Test;

class Org04RoleAdmissionWhiteBoxTest extends DepartmentGovernanceWhiteBoxSupport {

    @Test
    void previewComputesAffectedMembersWithoutRevokingAnyRoleOrRecordingAudit() {
        var department = department(2L, 1L, "/1/2/", "ENABLED", 3L);
        service.previewDepartmentAllowedRoles(2L, Set.of(20L));

        verify(persistence).computeAllowedRolesPreview(department, Set.of(20L));
        verify(persistence, never()).replaceAllowedRolesAndRevokeRemovedFromMembers(anyLong(), anySet(), anySet());
        verifyNoInteractions(compliance, audits);
    }
}
