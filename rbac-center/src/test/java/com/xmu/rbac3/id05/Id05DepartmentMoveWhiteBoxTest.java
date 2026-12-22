package com.xmu.rbac3.id05;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.governance.port.DepartmentUserPersistencePort.VerifiedUserRecord;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.shared.DepartmentGovernanceWhiteBoxSupport;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class Id05DepartmentMoveWhiteBoxTest extends DepartmentGovernanceWhiteBoxSupport {

    @ParameterizedTest
    @CsvSource({"/1/3/, ENABLED, 2, VERSION_CONFLICT", "/1/3/, DISABLED, 3, CONFLICT", "/9/3/, ENABLED, 3, FORBIDDEN"})
    void checksScopeStatusAndVersionBeforeAnyReassignment(String path, String status, long version,
            BusinessErrorCode expected) {
        when(persistence.lockAndVerifyUserById(7L)).thenReturn(Optional.of(new VerifiedUserRecord(
                7L, "qa-member", "qa-member", "Fixture Member", null, 2L, "ACTIVE", 0L, 0L, false, 3L)));
        department(2L, 1L, "/1/2/", "ENABLED", 0L);
        department(3L, 1L, path, status, 0L);

        assertThatThrownBy(() -> service.moveUserDepartment(7L, 3L, version))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.errorCode()).isEqualTo(expected));
        verify(persistence, never()).moveUserToDepartmentAndClearRoles(anyLong(), anyLong());
        verifyNoInteractions(compliance, audits);
    }
}
