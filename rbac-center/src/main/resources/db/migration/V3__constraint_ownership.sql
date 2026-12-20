-- V1 + V2 存量库停写、备份后执行一次。预检保留名以及变更后的编码唯一性。
CREATE TABLE rbac_v3_move (
    rule_id BIGINT PRIMARY KEY,
    new_code VARCHAR(64) NOT NULL UNIQUE,
    new_status VARCHAR(16) NOT NULL,
    CONSTRAINT chk_v3_reserved_name CHECK (rule_id > 0)
);
INSERT INTO rbac_v3_move SELECT 0, code, status FROM sys_system WHERE LOWER(code) = '_global';
INSERT INTO rbac_v3_move (rule_id, new_code, new_status)
SELECT c.id,
       CASE WHEN ROW_NUMBER() OVER (PARTITION BY c.code ORDER BY c.id) = 1 THEN c.code
            ELSE CONCAT('G', c.id, '_', LEFT(c.code, 40)) END,
       CASE WHEN s.status = 'ENABLED' AND sw.enabled = TRUE THEN c.status ELSE 'DISABLED' END
FROM sys_constraint_rule c
JOIN sys_system s ON s.id = c.system_id
LEFT JOIN sys_system_constraint_switch sw ON sw.system_id = s.id AND sw.category = CONCAT('USER_ROLE_', c.kind)
WHERE c.scope IN ('ROLE_HOLDER_COUNT','USER_ROLE_COUNT','SSD','STATIC_CO');

CREATE TABLE IF NOT EXISTS sys_constraint_owner (
    id BIGINT PRIMARY KEY,
    business_system_id BIGINT NULL,
    CONSTRAINT fk_owner_system FOREIGN KEY (business_system_id) REFERENCES sys_system(id),
    CONSTRAINT chk_constraint_owner CHECK (
        (id = 0 AND business_system_id IS NULL) OR
        (id > 0 AND business_system_id IS NOT NULL AND business_system_id = id)
    )
);

INSERT INTO sys_constraint_owner (id, business_system_id) VALUES (0, NULL);
INSERT INTO sys_constraint_owner (id, business_system_id) SELECT id, id FROM sys_system;
ALTER TABLE sys_system_constraint_switch DROP FOREIGN KEY fk_switch_system;
ALTER TABLE sys_constraint_rule DROP FOREIGN KEY fk_con_system;
ALTER TABLE sys_system_constraint_switch ADD CONSTRAINT fk_switch_owner FOREIGN KEY (system_id) REFERENCES sys_constraint_owner(id);
ALTER TABLE sys_constraint_rule ADD CONSTRAINT fk_con_owner FOREIGN KEY (system_id) REFERENCES sys_constraint_owner(id);
INSERT INTO sys_system_constraint_switch (system_id, category, enabled) VALUES
    (0, 'USER_ROLE_CARDINALITY', TRUE),
    (0, 'USER_ROLE_MUTUAL_EXCLUSION', TRUE),
    (0, 'USER_ROLE_CO_OCCURRENCE', TRUE);

UPDATE sys_constraint_rule
SET code = (SELECT m.new_code FROM rbac_v3_move m WHERE m.rule_id = sys_constraint_rule.id),
    status = (SELECT m.new_status FROM rbac_v3_move m WHERE m.rule_id = sys_constraint_rule.id),
    system_id = 0, version = version + 1
WHERE id IN (SELECT rule_id FROM rbac_v3_move);

ALTER TABLE sys_system_constraint_switch ADD CONSTRAINT chk_switch_owner CHECK (system_id > 0 OR category IN (
        'USER_ROLE_CARDINALITY','USER_ROLE_MUTUAL_EXCLUSION','USER_ROLE_CO_OCCURRENCE'));
ALTER TABLE sys_constraint_rule ADD CONSTRAINT chk_rule_owner CHECK (
        (system_id = 0 AND dimension = 'USER_ROLE' AND scope IN ('ROLE_HOLDER_COUNT','USER_ROLE_COUNT','SSD','STATIC_CO'))
        OR (system_id > 0 AND scope NOT IN ('ROLE_HOLDER_COUNT','USER_ROLE_COUNT','SSD','STATIC_CO'))
    );
DROP TABLE rbac_v3_move;
