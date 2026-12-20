-- =====================================================================
-- RBAC3 统一身份与权限中心最终权威关系数据库 DDL（完整 21 张表、28 条外键）
-- 同时兼容 MySQL 8.0 与 H2 (MODE=MySQL) 标准 SQL，供 JPA 与 R2DBC 共用
-- =====================================================================

CREATE TABLE IF NOT EXISTS sys_system (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL,
    system_grant_version BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_sys_system_code UNIQUE (code),
    CONSTRAINT chk_sys_system_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

CREATE TABLE IF NOT EXISTS sys_constraint_owner (
    id BIGINT PRIMARY KEY,
    business_system_id BIGINT NULL,
    CONSTRAINT fk_owner_system FOREIGN KEY (business_system_id) REFERENCES sys_system(id),
    CONSTRAINT chk_constraint_owner CHECK (
        (id = 0 AND business_system_id IS NULL) OR
        (id > 0 AND business_system_id IS NOT NULL AND business_system_id = id)
    )
);

CREATE TABLE IF NOT EXISTS sys_system_constraint_switch (
    system_id BIGINT NOT NULL,
    category VARCHAR(40) NOT NULL,
    enabled BOOLEAN NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (system_id, category),
    CONSTRAINT fk_switch_owner FOREIGN KEY (system_id) REFERENCES sys_constraint_owner(id),
    CONSTRAINT chk_switch_owner CHECK (system_id > 0 OR category IN (
        'USER_ROLE_CARDINALITY','USER_ROLE_MUTUAL_EXCLUSION','USER_ROLE_CO_OCCURRENCE')),
    CONSTRAINT chk_switch_category CHECK (category IN (
        'USER_ROLE_CARDINALITY',
        'USER_ROLE_MUTUAL_EXCLUSION',
        'USER_ROLE_CO_OCCURRENCE',
        'ROLE_PERMISSION_CARDINALITY',
        'ROLE_PERMISSION_MUTUAL_EXCLUSION',
        'ROLE_PERMISSION_CO_OCCURRENCE'
    ))
);

CREATE TABLE IF NOT EXISTS sys_department (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    parent_id BIGINT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    path VARCHAR(1024) NOT NULL,
    status VARCHAR(16) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_sys_dept_code UNIQUE (code),
    CONSTRAINT fk_dept_parent FOREIGN KEY (parent_id) REFERENCES sys_department(id),
    CONSTRAINT chk_dept_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

CREATE INDEX IF NOT EXISTS idx_dept_parent_status ON sys_department(parent_id, status, id);
CREATE INDEX IF NOT EXISTS idx_dept_path ON sys_department(path);

CREATE TABLE IF NOT EXISTS sys_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject VARCHAR(128) NOT NULL,
    username VARCHAR(128) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    name_ciphertext VARCHAR(1024) NOT NULL,
    name_nonce VARCHAR(32) NOT NULL,
    name_lookup_hmac CHAR(64) NOT NULL,
    no_ciphertext VARCHAR(512) NULL,
    no_nonce VARCHAR(32) NULL,
    no_lookup_hmac CHAR(64) NULL,
    phone_ciphertext VARCHAR(512) NULL,
    phone_nonce VARCHAR(32) NULL,
    phone_lookup_hmac CHAR(64) NULL,
    pii_key_version VARCHAR(32) NOT NULL,
    department_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    token_version BIGINT NOT NULL DEFAULT 0,
    user_role_version BIGINT NOT NULL DEFAULT 0,
    must_change_password BOOLEAN NOT NULL DEFAULT TRUE,
    failed_login_count INTEGER NOT NULL DEFAULT 0,
    locked_until TIMESTAMP(3) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(3) NOT NULL,
    integrity_mac CHAR(64) NOT NULL,
    mac_key_version VARCHAR(32) NOT NULL,
    CONSTRAINT uq_sys_user_subject UNIQUE (subject),
    CONSTRAINT uq_sys_user_username UNIQUE (username),
    CONSTRAINT fk_user_dept FOREIGN KEY (department_id) REFERENCES sys_department(id),
    CONSTRAINT chk_user_status CHECK (status IN ('ACTIVE', 'DISABLED', 'DELETED'))
);

CREATE INDEX IF NOT EXISTS idx_user_dept_status ON sys_user(department_id, status, id);
CREATE INDEX IF NOT EXISTS idx_user_name_hmac ON sys_user(name_lookup_hmac);
CREATE INDEX IF NOT EXISTS idx_user_no_hmac ON sys_user(no_lookup_hmac);
CREATE INDEX IF NOT EXISTS idx_user_phone_hmac ON sys_user(phone_lookup_hmac);

CREATE TABLE IF NOT EXISTS sys_role (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    description VARCHAR(500) NULL,
    status VARCHAR(16) NOT NULL,
    builtin BOOLEAN NOT NULL DEFAULT FALSE,
    closure_version BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_sys_role_code UNIQUE (code),
    CONSTRAINT chk_role_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

CREATE TABLE IF NOT EXISTS sys_department_allowed_role (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    department_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    CONSTRAINT uq_dept_allowed_role UNIQUE (department_id, role_id),
    CONSTRAINT fk_dar_dept FOREIGN KEY (department_id) REFERENCES sys_department(id),
    CONSTRAINT fk_dar_role FOREIGN KEY (role_id) REFERENCES sys_role(id)
);

CREATE TABLE IF NOT EXISTS sys_user_role (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    assigned_by BIGINT NULL,
    assigned_at TIMESTAMP(3) NOT NULL,
    integrity_mac CHAR(64) NOT NULL,
    mac_key_version VARCHAR(32) NOT NULL,
    CONSTRAINT uq_user_role UNIQUE (user_id, role_id),
    CONSTRAINT fk_ur_user FOREIGN KEY (user_id) REFERENCES sys_user(id),
    CONSTRAINT fk_ur_role FOREIGN KEY (role_id) REFERENCES sys_role(id),
    CONSTRAINT fk_ur_assigned_by FOREIGN KEY (assigned_by) REFERENCES sys_user(id)
);

CREATE INDEX IF NOT EXISTS idx_ur_role_user ON sys_user_role(role_id, user_id);

CREATE TABLE IF NOT EXISTS sys_role_hierarchy (
    senior_role_id BIGINT NOT NULL,
    junior_role_id BIGINT NOT NULL,
    PRIMARY KEY (senior_role_id, junior_role_id),
    CONSTRAINT fk_rh_senior FOREIGN KEY (senior_role_id) REFERENCES sys_role(id),
    CONSTRAINT fk_rh_junior FOREIGN KEY (junior_role_id) REFERENCES sys_role(id),
    CONSTRAINT chk_rh_no_self_loop CHECK (senior_role_id <> junior_role_id)
);

CREATE INDEX IF NOT EXISTS idx_rh_junior ON sys_role_hierarchy(junior_role_id);

CREATE TABLE IF NOT EXISTS sys_ui_resource (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    system_id BIGINT NOT NULL,
    parent_id BIGINT NULL,
    type VARCHAR(16) NOT NULL,
    code VARCHAR(128) NOT NULL,
    frontend_name VARCHAR(128) NULL,
    label_zh VARCHAR(128) NOT NULL,
    frontend_path VARCHAR(255) NULL,
    description_zh VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL,
    protected_core BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_ui_sys_id UNIQUE (system_id, id),
    CONSTRAINT uq_ui_sys_code UNIQUE (system_id, code),
    CONSTRAINT fk_ui_system FOREIGN KEY (system_id) REFERENCES sys_system(id),
    CONSTRAINT fk_ui_parent_same_sys FOREIGN KEY (system_id, parent_id) REFERENCES sys_ui_resource(system_id, id),
    CONSTRAINT chk_ui_type CHECK (type IN ('DIRECTORY', 'MENU', 'BUTTON')),
    CONSTRAINT chk_ui_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

CREATE TABLE IF NOT EXISTS sys_role_ui_resource (
    system_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    ui_resource_id BIGINT NOT NULL,
    granted_at TIMESTAMP(3) NOT NULL,
    integrity_mac CHAR(64) NOT NULL,
    mac_key_version VARCHAR(32) NOT NULL,
    PRIMARY KEY (system_id, role_id, ui_resource_id),
    CONSTRAINT fk_rui_system FOREIGN KEY (system_id) REFERENCES sys_system(id),
    CONSTRAINT fk_rui_role FOREIGN KEY (role_id) REFERENCES sys_role(id),
    CONSTRAINT fk_rui_ui_same_sys FOREIGN KEY (system_id, ui_resource_id) REFERENCES sys_ui_resource(system_id, id)
);

CREATE INDEX IF NOT EXISTS idx_rui_role_sys ON sys_role_ui_resource(role_id, system_id);

CREATE TABLE IF NOT EXISTS sys_constraint_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    system_id BIGINT NOT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    description VARCHAR(500) NULL,
    dimension VARCHAR(24) NOT NULL,
    kind VARCHAR(24) NOT NULL,
    scope VARCHAR(40) NOT NULL,
    min_count INTEGER NULL,
    max_count INTEGER NULL,
    status VARCHAR(16) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_con_sys_code UNIQUE (system_id, code),
    CONSTRAINT uq_con_id_sys UNIQUE (id, system_id),
    CONSTRAINT fk_con_owner FOREIGN KEY (system_id) REFERENCES sys_constraint_owner(id),
    CONSTRAINT chk_rule_owner CHECK (
        (system_id = 0 AND dimension = 'USER_ROLE' AND scope IN ('ROLE_HOLDER_COUNT','USER_ROLE_COUNT','SSD','STATIC_CO'))
        OR (system_id > 0 AND scope NOT IN ('ROLE_HOLDER_COUNT','USER_ROLE_COUNT','SSD','STATIC_CO'))
    ),
    CONSTRAINT chk_con_dim CHECK (dimension IN ('USER_ROLE', 'ROLE_PERMISSION')),
    CONSTRAINT chk_con_kind CHECK (kind IN ('CARDINALITY', 'MUTUAL_EXCLUSION', 'CO_OCCURRENCE')),
    CONSTRAINT chk_con_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

CREATE TABLE IF NOT EXISTS sys_constraint_role_member (
    constraint_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    member_role VARCHAR(16) NOT NULL,
    PRIMARY KEY (constraint_id, role_id),
    CONSTRAINT fk_crm_con FOREIGN KEY (constraint_id) REFERENCES sys_constraint_rule(id),
    CONSTRAINT fk_crm_role FOREIGN KEY (role_id) REFERENCES sys_role(id),
    CONSTRAINT chk_crm_member_role CHECK (member_role IN ('MEMBER', 'TARGET', 'ANTECEDENT', 'CONSEQUENT'))
);

CREATE TABLE IF NOT EXISTS sys_constraint_ui_member (
    constraint_id BIGINT NOT NULL,
    system_id BIGINT NOT NULL,
    ui_resource_id BIGINT NOT NULL,
    member_role VARCHAR(16) NOT NULL,
    PRIMARY KEY (constraint_id, ui_resource_id),
    CONSTRAINT fk_cum_con_same_sys FOREIGN KEY (constraint_id, system_id) REFERENCES sys_constraint_rule(id, system_id),
    CONSTRAINT fk_cum_ui_same_sys FOREIGN KEY (system_id, ui_resource_id) REFERENCES sys_ui_resource(system_id, id),
    CONSTRAINT chk_cum_member_role CHECK (member_role IN ('MEMBER', 'TARGET', 'ANTECEDENT', 'CONSEQUENT'))
);

CREATE TABLE IF NOT EXISTS sys_session (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    system_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP(3) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_sess_user FOREIGN KEY (user_id) REFERENCES sys_user(id),
    CONSTRAINT fk_sess_sys FOREIGN KEY (system_id) REFERENCES sys_system(id),
    CONSTRAINT chk_sess_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT chk_sess_expiry CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_sess_user_sys ON sys_session(user_id, system_id, status);

CREATE TABLE IF NOT EXISTS sys_session_active_role (
    session_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (session_id, role_id),
    CONSTRAINT fk_sar_session FOREIGN KEY (session_id) REFERENCES sys_session(id),
    CONSTRAINT fk_sar_role FOREIGN KEY (role_id) REFERENCES sys_role(id)
);

CREATE TABLE IF NOT EXISTS sys_api_operation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    system_id BIGINT NOT NULL,
    operation_id VARCHAR(128) NOT NULL,
    method VARCHAR(16) NOT NULL,
    path_template VARCHAR(500) NOT NULL,
    access_policy VARCHAR(32) NOT NULL DEFAULT 'PROTECTED',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    protected_core BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_api_sys_id UNIQUE (system_id, id),
    CONSTRAINT uq_api_sys_op UNIQUE (system_id, operation_id),
    CONSTRAINT uq_api_sys_route UNIQUE (system_id, method, path_template),
    CONSTRAINT fk_api_system FOREIGN KEY (system_id) REFERENCES sys_system(id),
    CONSTRAINT chk_api_policy CHECK (access_policy IN ('PUBLIC', 'AUTHENTICATED', 'PROTECTED'))
);

CREATE TABLE IF NOT EXISTS sys_ui_api_mapping (
    system_id BIGINT NOT NULL,
    ui_resource_id BIGINT NOT NULL,
    api_operation_id BIGINT NOT NULL,
    PRIMARY KEY (system_id, ui_resource_id, api_operation_id),
    CONSTRAINT fk_uam_ui_same_sys FOREIGN KEY (system_id, ui_resource_id) REFERENCES sys_ui_resource(system_id, id),
    CONSTRAINT fk_uam_api_same_sys FOREIGN KEY (system_id, api_operation_id) REFERENCES sys_api_operation(system_id, id)
);

CREATE TABLE IF NOT EXISTS sys_token_revocation (
    jti VARCHAR(128) PRIMARY KEY,
    subject VARCHAR(128) NOT NULL,
    expires_at TIMESTAMP(3) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_revocation_exp ON sys_token_revocation(expires_at);

CREATE TABLE IF NOT EXISTS sys_grant_version (
    id SMALLINT PRIMARY KEY,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_grant_ver_singleton CHECK (id = 1)
);

CREATE TABLE IF NOT EXISTS sys_audit_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id VARCHAR(64) NOT NULL,
    source_system_code VARCHAR(64) NOT NULL,
    origin VARCHAR(16) NOT NULL,
    actor_id BIGINT NULL,
    actor_subject VARCHAR(128) NULL,
    actor_name_ciphertext VARCHAR(1024) NULL,
    actor_name_nonce VARCHAR(32) NULL,
    pii_key_version VARCHAR(32) NULL,
    actor_roles_json TEXT NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    object_type VARCHAR(64) NULL,
    object_id VARCHAR(128) NULL,
    term_id VARCHAR(128) NULL,
    course_id VARCHAR(128) NULL,
    class_id VARCHAR(128) NULL,
    target VARCHAR(500) NOT NULL,
    before_json TEXT NULL,
    after_json TEXT NULL,
    result VARCHAR(16) NOT NULL,
    reason VARCHAR(255) NULL,
    trace_id VARCHAR(64) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    occurred_at TIMESTAMP(3) NOT NULL,
    CONSTRAINT uq_audit_request_id UNIQUE (request_id),
    CONSTRAINT chk_audit_origin CHECK (origin IN ('INTERNAL', 'EXTERNAL')),
    CONSTRAINT chk_audit_result CHECK (result IN ('SUCCESS', 'DENIED', 'FAILURE'))
);

CREATE INDEX IF NOT EXISTS idx_audit_sys_time ON sys_audit_log(source_system_code, occurred_at);
CREATE INDEX IF NOT EXISTS idx_audit_course_time ON sys_audit_log(source_system_code, course_id, occurred_at);
