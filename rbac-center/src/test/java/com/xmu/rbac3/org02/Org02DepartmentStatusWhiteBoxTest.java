package com.xmu.rbac3.org02;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.shared.DepartmentGovernanceWhiteBoxSupport;
import org.junit.jupiter.api.Test;

class Org02DepartmentStatusWhiteBoxTest extends DepartmentGovernanceWhiteBoxSupport {

    @Test
    void preservesBothStatusesWhenTheParentChildOrderIsViolated() {
        department(2L, 1L, "/1/2/", "ENABLED", 3L);
        when(persistence.hasEnabledChildDepartments(2L)).thenReturn(true);
        assertThatThrownBy(() -> service.disableDepartment(2L, 3L))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.CONFLICT));

        department(2L, 1L, "/1/2/", "DISABLED", 4L);
        department(3L, 2L, "/1/2/3/", "DISABLED", 5L);
        assertThatThrownBy(() -> service.enableDepartment(3L, 5L))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.CONFLICT));
        verify(persistence, never()).markDepartmentDisabled(anyLong());
        verify(persistence, never()).markDepartmentEnabled(anyLong());
        verifyNoInteractions(audits);
    }
}
