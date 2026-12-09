package com.xmu.rbac3.service.port.reactive;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionCheckResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ApiPermissionListResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.CurrentIdentityResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.UiPermissionCheckResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;
import reactor.core.publisher.Mono;

/**
 * {@code fullpower} 范式专属的响应式（{@code Spring WebFlux} + {@code Spring Data R2DBC}）高频只读入站用例契约
 * （成绩办法 V8 第 5、6、7 条）。
 */
public interface ReactiveHighFrequencyQueryUseCase {

    Mono<CurrentIdentityResult> getCurrentIdentityReactive();

    Mono<ApiPermissionListResult> listCurrentApiPermissionsReactive();

    Mono<ApiPermissionCheckResult> checkCurrentApiPermissionReactive(String operationId);

    Mono<UiPermissionCheckResult> checkCurrentUiPermissionReactive(String permissionCode);

    Mono<SessionActiveRolesResult> getSessionActiveRolesReactive();

    Mono<DepartmentPageResult> listEnabledDepartmentsReactive(DepartmentDirectoryQuery query);

    Mono<DepartmentUserPageResult> listEnabledDepartmentUsersReactive(DepartmentUserQuery query);

    Mono<LookupUserResult> lookupUserBySubjectReactive(String subject);
}
