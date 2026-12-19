-- 已有库在发布新接口前执行。只迁移权限中心原有的用户编辑操作，保留其启停状态。
INSERT INTO sys_api_operation (system_id, operation_id, method, path_template, access_policy, enabled)
SELECT s.id, 'resetUserPassword', 'PUT', '/api/v1/users/{userId}/password', 'PROTECTED', edit.enabled
FROM sys_system s
JOIN sys_api_operation edit ON edit.system_id = s.id AND edit.operation_id = 'updateUser'
LEFT JOIN sys_api_operation reset_op ON reset_op.system_id = s.id AND reset_op.operation_id = 'resetUserPassword'
WHERE s.code = 'rbac-center' AND reset_op.id IS NULL;

-- 仅在补齐映射时使该系统已有的会话权限快照失效。
UPDATE sys_system
SET system_grant_version = system_grant_version + 1
WHERE code = 'rbac-center' AND EXISTS (
    SELECT 1 FROM sys_ui_resource u
    JOIN sys_ui_api_mapping m ON m.ui_resource_id = u.id
    JOIN sys_api_operation edit ON edit.id = m.api_operation_id AND edit.operation_id = 'updateUser'
    JOIN sys_api_operation reset_op ON reset_op.system_id = u.system_id AND reset_op.operation_id = 'resetUserPassword'
    LEFT JOIN sys_ui_api_mapping bound ON bound.ui_resource_id = u.id AND bound.api_operation_id = reset_op.id
    WHERE u.system_id = sys_system.id AND u.code = 'USER_EDIT' AND bound.api_operation_id IS NULL
);

-- 只复用已绑定资料编辑的 USER_EDIT，不改角色授权或已有的其他映射。
INSERT INTO sys_ui_api_mapping (system_id, ui_resource_id, api_operation_id)
SELECT s.id, u.id, reset_op.id
FROM sys_system s
JOIN sys_ui_resource u ON u.system_id = s.id AND u.code = 'USER_EDIT'
JOIN sys_ui_api_mapping m ON m.ui_resource_id = u.id
JOIN sys_api_operation edit ON edit.id = m.api_operation_id AND edit.operation_id = 'updateUser'
JOIN sys_api_operation reset_op ON reset_op.system_id = s.id AND reset_op.operation_id = 'resetUserPassword'
LEFT JOIN sys_ui_api_mapping bound ON bound.ui_resource_id = u.id AND bound.api_operation_id = reset_op.id
WHERE s.code = 'rbac-center' AND bound.api_operation_id IS NULL;
