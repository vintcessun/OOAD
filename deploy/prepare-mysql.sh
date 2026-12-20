#!/bin/bash
# Keep the H2 test DDL separate from the one-time MySQL 8 initialization script.
set -euo pipefail
cd "$(dirname "$0")"
src=../rbac-center/src/main/resources/schema.sql
grep -q "chk_rule_owner" "$src"
{
  echo 'USE rbac_center;'
  sed -e 's/^CREATE INDEX IF NOT EXISTS /CREATE INDEX /' \
      -e 's/idx_dept_path ON sys_department(path);/idx_dept_path ON sys_department(path(191));/' "$src"
} > schema-mysql.sql
