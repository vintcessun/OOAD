package com.xmu.rbac3.ext02;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentItemResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.structured.StructuredExternalDirectoryService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class Ext02StructuredDirectoryWhiteBoxTest {

    private final DepartmentJpaRepository departments = mock(DepartmentJpaRepository.class);
    private final UserJpaRepository users = mock(UserJpaRepository.class);
    private final HmacIntegrityPersistenceSupport fields = mock(HmacIntegrityPersistenceSupport.class);
    private final StructuredExternalDirectoryService directory = new StructuredExternalDirectoryService(departments, users, fields);

    @Test
    void delegatesRootChildAndKeywordQueriesToTheirCorrespondingRepositoryMethods() {
        var page = PageRequest.of(0, 2);
        var parent = department(10L, "ENABLED");
        var leaf = department(20L, "ENABLED");
        when(departments.findEnabledRoots(page)).thenReturn(new PageImpl<>(List.of(parent, leaf), page, 6));
        when(departments.findParentIdsHavingEnabledChildren(List.of(10L, 20L))).thenReturn(List.of(10L));
        when(departments.findEnabledByParentId(10L, page)).thenReturn(Page.empty(page));
        when(departments.searchEnabledByKeyword("Engineering", page)).thenReturn(Page.empty(page));

        var root = directory.listEnabledDepartments(new DepartmentDirectoryQuery(null, " ", 1, 2));
        assertThat(root.items()).extracting(DepartmentItemResult::hasChildren).containsExactly(true, false);
        assertThat(root.total()).isEqualTo(6);
        assertThat(directory.listEnabledDepartments(new DepartmentDirectoryQuery(10L, "", 1, 2)).items()).isEmpty();
        assertThat(directory.listEnabledDepartments(new DepartmentDirectoryQuery(10L, " Engineering ", 1, 2)).items()).isEmpty();

        verify(departments).findEnabledRoots(page);
        verify(departments).findEnabledByParentId(10L, page);
        verify(departments).searchEnabledByKeyword("Engineering", page);
        verify(departments).findParentIdsHavingEnabledChildren(List.of(10L, 20L));
        verifyNoMoreInteractions(departments);
    }

    @Test
    void paginatesOnlyMatchedActiveUsersAndRetainsTotalBeyondTheLastPage() {
        var match = new UserEntity();
        match.setSubject("qa-matched-user");
        var other = new UserEntity();
        other.setSubject("qa-other-user");
        when(departments.findById(10L)).thenReturn(Optional.of(department(10L, "ENABLED")));
        when(users.findByDepartmentIdAndStatusOrderByIdAsc(10L, "ACTIVE")).thenReturn(List.of(match, other));
        when(fields.decryptUserName(match)).thenReturn("Alice");
        when(fields.decryptUserName(other)).thenReturn("Bob");
        when(fields.decryptUserNumberOrUsername(match)).thenReturn("T001");
        when(fields.decryptUserNumberOrUsername(other)).thenReturn("T002");

        var first = directory.listEnabledDepartmentUsers(new DepartmentUserQuery(10L, " ALICE ", 1, 1));
        assertThat(first.total()).isEqualTo(1);
        assertThat(first.items()).singleElement().satisfies(item -> {
            assertThat(item.userId()).isEqualTo("qa-matched-user");
            assertThat(item.no()).isEqualTo("T001");
        });
        var beyond = directory.listEnabledDepartmentUsers(new DepartmentUserQuery(10L, " ALICE ", 2, 1));
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isEqualTo(1);
        var calls = inOrder(fields);
        calls.verify(fields).verifyUserIntegrity(match);
        calls.verify(fields).decryptUserName(match);
        calls.verify(fields).decryptUserNumberOrUsername(match);
    }

    @Test
    void rejectsAnInvalidPageOrDisabledDepartmentBeforeReadingUsers() {
        when(departments.findById(10L)).thenReturn(Optional.of(department(10L, "DISABLED")));
        assertThatThrownBy(() -> directory.listEnabledDepartmentUsers(new DepartmentUserQuery(10L, null, 0, 10)))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.INVALID_ARGUMENT));
        assertThatThrownBy(() -> directory.listEnabledDepartmentUsers(new DepartmentUserQuery(10L, null, 1, 10)))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.DEPARTMENT_NOT_FOUND));
        verifyNoInteractions(users, fields);
    }

    @Test
    void looksUpAnActiveUserByNormalizedSubjectAndHidesInactiveUsers() {
        var active = new UserEntity();
        active.setSubject("qa-active");
        active.setStatus("ACTIVE");
        var inactive = new UserEntity();
        inactive.setStatus("DISABLED");
        when(users.findBySubject("qa-active")).thenReturn(Optional.of(active));
        when(users.findBySubject("qa-inactive")).thenReturn(Optional.of(inactive));
        when(fields.decryptUserName(active)).thenReturn("Fixture User");
        when(fields.decryptUserNumberOrUsername(active)).thenReturn("T1000");

        assertThat(directory.lookupUserBySubject(" qa-active ")).isEqualTo(new LookupUserResult("qa-active", "T1000", "Fixture User"));
        assertThatThrownBy(() -> directory.lookupUserBySubject("qa-inactive"))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(BusinessErrorCode.USER_NOT_FOUND));
        verify(fields).verifyUserIntegrity(active);
        verify(fields).decryptUserName(active);
        verify(fields).decryptUserNumberOrUsername(active);
        verifyNoMoreInteractions(fields);
    }

    private static DepartmentEntity department(long id, String status) {
        var result = new DepartmentEntity();
        result.setId(id);
        result.setCode("QA_" + id);
        result.setName("Department " + id);
        result.setStatus(status);
        return result;
    }
}
