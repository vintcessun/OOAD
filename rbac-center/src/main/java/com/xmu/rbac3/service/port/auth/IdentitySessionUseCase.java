package com.xmu.rbac3.service.port.auth;

import java.util.List;

/**
 * 链路二核心入站用例契约：统一认证（BCrypt + AES-GCM + 三表 HMAC）、最小化 JWT 签发、本人改密、会话角色切换在线自救
 * 及对齐 {@code course-project-management} 的高频身份与权限查询（{@code ID-02}、{@code ID-03}、{@code SES-01}、{@code EXT-01}）。
 */
public interface IdentitySessionUseCase {

    record LoginCommand(
            String username,
            String password,
            List<String> systems,
            String systemCode,
            List<Long> activeRoleIds
    ) {
    }

    /** 严格对齐 {@code course-project-mgt} {@code IdentityLoginResponse(accessToken, tokenType, expiresIn)}。 */
    record LoginTokenResult(String accessToken, String tokenType, long expiresIn) {
    }

    record ChangePasswordCommand(String oldPassword, String newPassword) {
    }

    /** 严格对齐 {@code course-project-mgt} {@code IdentityCurrentUserResponse(subject, roles, permissions)}。 */
    record CurrentIdentityResult(String subject, List<String> roles, List<String> permissions) {
    }

    /** 严格对齐 {@code course-project-mgt} {@code IdentityApiPermissionListResponse(operationIds)}。 */
    record ApiPermissionListResult(List<String> operationIds) {
    }

    /** 严格对齐 {@code course-project-mgt} {@code IdentityApiPermissionResponse(operationId, allowed)}（必须回显 operationId！）。 */
    record ApiPermissionCheckResult(String operationId, boolean allowed) {
    }

    record UiPermissionCheckResult(String permission, boolean allowed) {
    }

    record ActivatableRoleItem(long id, String code, String name) {
    }

    record DynamicConstraintHint(String code, String name, String scope, Integer minCount, Integer maxCount, List<Long> roleIds) {
    }

    record SessionActiveRolesResult(
            long sessionId,
            long version,
            boolean conflict,
            List<String> conflictReasons,
            List<ActivatableRoleItem> activatableRoles,
            List<Long> activeRoleIds,
            List<DynamicConstraintHint> dynamicConstraints,
            List<String> effectivePermissions
    ) {
    }

    record ReplaceSessionActiveRolesCommand(List<Long> roleIds, long version) {
    }

    LoginTokenResult login(LoginCommand command);

    void logoutCurrentSession(String rawBearerToken);

    void changeMyPassword(ChangePasswordCommand command);

    CurrentIdentityResult getCurrentIdentity();

    ApiPermissionListResult listCurrentApiPermissions();

    ApiPermissionCheckResult checkCurrentApiPermission(String operationId);

    UiPermissionCheckResult checkCurrentUiPermission(String permissionCode);

    SessionActiveRolesResult getSessionActiveRoles();

    SessionActiveRolesResult replaceSessionActiveRoles(ReplaceSessionActiveRolesCommand command);
}
