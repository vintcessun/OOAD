-- 存量库（V1/V2/V3）幂等补齐权限中心管理台核心读接口与菜单关联映射。
-- 当已有数据库存在 sys_system 记录时，Rbac3BootstrapDataInitializer 不会覆盖或重跑种子；
-- 本脚本仅在不改写任何既有资源名称、启停状态与角色 HMAC 授权行的前提下，补齐角色授权页（ROLE_HIER_VIEW）、
-- 访问约束页（CONSTRAINT_VIEW / CONSTRAINT_EDIT）、鉴权排查页（AUTHZ_SIM_VIEW）及会话档案所需的缺失接口登记与 UI->API 映射，防止升级后返回 403。

CREATE TABLE rbac_v4_missing_flag (
    needs_bump BOOLEAN PRIMARY KEY
);

INSERT INTO rbac_v4_missing_flag (needs_bump)
SELECT TRUE
FROM sys_system s
WHERE s.code = 'rbac-center'
  AND (
      NOT EXISTS (SELECT 1 FROM sys_api_operation a WHERE a.system_id = s.id AND a.operation_id = 'getSessionProfile')
      OR NOT EXISTS (SELECT 1 FROM sys_api_operation a WHERE a.system_id = s.id AND a.operation_id = 'listSystems')
      OR NOT EXISTS (SELECT 1 FROM sys_api_operation a WHERE a.system_id = s.id AND a.operation_id = 'getSystemResourceCatalog')
      OR NOT EXISTS (SELECT 1 FROM sys_api_operation a WHERE a.system_id = s.id AND a.operation_id = 'getRoleProvenanceDetails')
      OR (EXISTS (SELECT 1 FROM sys_api_operation a WHERE a.system_id = s.id AND a.operation_id = 'createConstraintRule')
          AND NOT EXISTS (SELECT 1 FROM sys_api_operation a WHERE a.system_id = s.id AND a.operation_id = 'updateConstraintRule'))
      OR EXISTS (
          SELECT 1 FROM sys_ui_resource u
          WHERE u.system_id = s.id
            AND u.code IN ('SYSTEM_VIEW','RESOURCE_VIEW','ROLE_HIER_VIEW','CONSTRAINT_VIEW','AUTHZ_SIM_VIEW','AUDIT_VIEW','MONGO_LOG_VIEW','USER_VIEW')
            AND NOT EXISTS (
                SELECT 1 FROM sys_ui_api_mapping m
                JOIN sys_api_operation a ON a.id = m.api_operation_id
                WHERE m.system_id = s.id AND m.ui_resource_id = u.id AND a.operation_id = 'listSystems'
            )
      )
      OR EXISTS (
          SELECT 1 FROM sys_ui_resource u
          WHERE u.system_id = s.id
            AND u.code IN ('ROLE_HIER_VIEW','CONSTRAINT_VIEW','USER_VIEW','DEPT_VIEW','AUTHZ_SIM_VIEW')
            AND NOT EXISTS (
                SELECT 1 FROM sys_ui_api_mapping m
                JOIN sys_api_operation a ON a.id = m.api_operation_id
                WHERE m.system_id = s.id AND m.ui_resource_id = u.id AND a.operation_id = 'getGlobalRoleHierarchy'
            )
      )
      OR EXISTS (
          SELECT 1 FROM sys_ui_resource u
          WHERE u.system_id = s.id
            AND u.code IN ('RESOURCE_VIEW','ROLE_HIER_VIEW','CONSTRAINT_VIEW','AUTHZ_SIM_VIEW')
            AND NOT EXISTS (
                SELECT 1 FROM sys_ui_api_mapping m
                JOIN sys_api_operation a ON a.id = m.api_operation_id
                WHERE m.system_id = s.id AND m.ui_resource_id = u.id AND a.operation_id = 'getSystemResourceCatalog'
            )
      )
      OR EXISTS (
          SELECT 1 FROM sys_ui_resource u
          WHERE u.system_id = s.id
            AND u.code = 'ROLE_HIER_VIEW'
            AND NOT EXISTS (
                SELECT 1 FROM sys_ui_api_mapping m
                JOIN sys_api_operation a ON a.id = m.api_operation_id
                WHERE m.system_id = s.id AND m.ui_resource_id = u.id AND a.operation_id = 'getRoleProvenanceDetails'
            )
      )
      OR EXISTS (
          SELECT 1 FROM sys_ui_resource u
          JOIN sys_ui_api_mapping m_create ON m_create.system_id = s.id AND m_create.ui_resource_id = u.id
          JOIN sys_api_operation op_create ON op_create.id = m_create.api_operation_id AND op_create.operation_id = 'createConstraintRule'
          WHERE u.system_id = s.id AND u.code = 'CONSTRAINT_EDIT'
            AND NOT EXISTS (
                SELECT 1 FROM sys_ui_api_mapping m_upd
                JOIN sys_api_operation op_upd ON op_upd.id = m_upd.api_operation_id
                WHERE m_upd.system_id = s.id AND m_upd.ui_resource_id = u.id AND op_upd.operation_id = 'updateConstraintRule'
            )
      )
  );

INSERT INTO sys_api_operation (system_id, operation_id, method, path_template, access_policy, enabled, protected_core)
SELECT s.id, 'getSessionProfile', 'GET', '/api/v1/session/profile', 'AUTHENTICATED', TRUE, TRUE
FROM sys_system s
LEFT JOIN sys_api_operation existing ON existing.system_id = s.id
    AND (existing.operation_id = 'getSessionProfile' OR (existing.method = 'GET' AND existing.path_template = '/api/v1/session/profile'))
WHERE s.code = 'rbac-center' AND existing.id IS NULL;

INSERT INTO sys_api_operation (system_id, operation_id, method, path_template, access_policy, enabled, protected_core)
SELECT s.id, 'listSystems', 'GET', '/api/v1/systems', 'PROTECTED', TRUE, TRUE
FROM sys_system s
LEFT JOIN sys_api_operation existing ON existing.system_id = s.id
    AND (existing.operation_id = 'listSystems' OR (existing.method = 'GET' AND existing.path_template = '/api/v1/systems'))
WHERE s.code = 'rbac-center' AND existing.id IS NULL;

INSERT INTO sys_api_operation (system_id, operation_id, method, path_template, access_policy, enabled, protected_core)
SELECT s.id, 'getSystemResourceCatalog', 'GET', '/api/v1/systems/{systemCode}/resource-catalog', 'PROTECTED', TRUE, TRUE
FROM sys_system s
LEFT JOIN sys_api_operation existing ON existing.system_id = s.id
    AND (existing.operation_id = 'getSystemResourceCatalog' OR (existing.method = 'GET' AND existing.path_template = '/api/v1/systems/{systemCode}/resource-catalog'))
WHERE s.code = 'rbac-center' AND existing.id IS NULL;

INSERT INTO sys_api_operation (system_id, operation_id, method, path_template, access_policy, enabled, protected_core)
SELECT s.id, 'getRoleProvenanceDetails', 'GET', '/api/v1/roles/{roleId}/provenance/{systemCode}', 'PROTECTED', TRUE, TRUE
FROM sys_system s
LEFT JOIN sys_api_operation existing ON existing.system_id = s.id
    AND (existing.operation_id = 'getRoleProvenanceDetails' OR (existing.method = 'GET' AND existing.path_template = '/api/v1/roles/{roleId}/provenance/{systemCode}'))
WHERE s.code = 'rbac-center' AND existing.id IS NULL;

INSERT INTO sys_api_operation (system_id, operation_id, method, path_template, access_policy, enabled, protected_core)
SELECT s.id, 'updateConstraintRule', 'PUT', '/api/v1/constraints/{constraintId}', 'PROTECTED', create_op.enabled, FALSE
FROM sys_system s
JOIN sys_api_operation create_op ON create_op.system_id = s.id AND create_op.operation_id = 'createConstraintRule'
LEFT JOIN sys_api_operation existing ON existing.system_id = s.id
    AND (existing.operation_id = 'updateConstraintRule' OR (existing.method = 'PUT' AND existing.path_template = '/api/v1/constraints/{constraintId}'))
WHERE s.code = 'rbac-center' AND existing.id IS NULL;

INSERT INTO sys_ui_api_mapping (system_id, ui_resource_id, api_operation_id)
SELECT s.id, u.id, op.id
FROM sys_system s
JOIN sys_ui_resource u ON u.system_id = s.id
    AND u.code IN ('SYSTEM_VIEW','RESOURCE_VIEW','ROLE_HIER_VIEW','CONSTRAINT_VIEW','AUTHZ_SIM_VIEW','AUDIT_VIEW','MONGO_LOG_VIEW','USER_VIEW')
JOIN sys_api_operation op ON op.system_id = s.id AND op.operation_id = 'listSystems'
LEFT JOIN sys_ui_api_mapping bound ON bound.system_id = s.id AND bound.ui_resource_id = u.id AND bound.api_operation_id = op.id
WHERE s.code = 'rbac-center' AND bound.api_operation_id IS NULL;

INSERT INTO sys_ui_api_mapping (system_id, ui_resource_id, api_operation_id)
SELECT s.id, u.id, op.id
FROM sys_system s
JOIN sys_ui_resource u ON u.system_id = s.id
    AND u.code IN ('ROLE_HIER_VIEW','CONSTRAINT_VIEW','USER_VIEW','DEPT_VIEW','AUTHZ_SIM_VIEW')
JOIN sys_api_operation op ON op.system_id = s.id AND op.operation_id = 'getGlobalRoleHierarchy'
LEFT JOIN sys_ui_api_mapping bound ON bound.system_id = s.id AND bound.ui_resource_id = u.id AND bound.api_operation_id = op.id
WHERE s.code = 'rbac-center' AND bound.api_operation_id IS NULL;

INSERT INTO sys_ui_api_mapping (system_id, ui_resource_id, api_operation_id)
SELECT s.id, u.id, op.id
FROM sys_system s
JOIN sys_ui_resource u ON u.system_id = s.id
    AND u.code IN ('RESOURCE_VIEW','ROLE_HIER_VIEW','CONSTRAINT_VIEW','AUTHZ_SIM_VIEW')
JOIN sys_api_operation op ON op.system_id = s.id AND op.operation_id = 'getSystemResourceCatalog'
LEFT JOIN sys_ui_api_mapping bound ON bound.system_id = s.id AND bound.ui_resource_id = u.id AND bound.api_operation_id = op.id
WHERE s.code = 'rbac-center' AND bound.api_operation_id IS NULL;

INSERT INTO sys_ui_api_mapping (system_id, ui_resource_id, api_operation_id)
SELECT s.id, u.id, op.id
FROM sys_system s
JOIN sys_ui_resource u ON u.system_id = s.id AND u.code = 'ROLE_HIER_VIEW'
JOIN sys_api_operation op ON op.system_id = s.id AND op.operation_id = 'getRoleProvenanceDetails'
LEFT JOIN sys_ui_api_mapping bound ON bound.system_id = s.id AND bound.ui_resource_id = u.id AND bound.api_operation_id = op.id
WHERE s.code = 'rbac-center' AND bound.api_operation_id IS NULL;

INSERT INTO sys_ui_api_mapping (system_id, ui_resource_id, api_operation_id)
SELECT s.id, u.id, op_upd.id
FROM sys_system s
JOIN sys_ui_resource u ON u.system_id = s.id AND u.code = 'CONSTRAINT_EDIT'
JOIN sys_ui_api_mapping m_create ON m_create.system_id = s.id AND m_create.ui_resource_id = u.id
JOIN sys_api_operation op_create ON op_create.id = m_create.api_operation_id AND op_create.operation_id = 'createConstraintRule'
JOIN sys_api_operation op_upd ON op_upd.system_id = s.id AND op_upd.operation_id = 'updateConstraintRule'
LEFT JOIN sys_ui_api_mapping bound ON bound.system_id = s.id AND bound.ui_resource_id = u.id AND bound.api_operation_id = op_upd.id
WHERE s.code = 'rbac-center' AND bound.api_operation_id IS NULL;

UPDATE sys_system
SET system_grant_version = system_grant_version + 1
WHERE code = 'rbac-center' AND EXISTS (SELECT 1 FROM rbac_v4_missing_flag WHERE needs_bump = TRUE);

DROP TABLE rbac_v4_missing_flag;
