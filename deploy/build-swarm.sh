#!/bin/bash
# 在有 Docker、JDK 21 和 Node 的构建机执行。数据卷与运行密钥不进入镜像上下文。
set -euo pipefail
cd "$(dirname "$0")/.."
bash tools/prepare-course.sh --build
bash course-integration/build-images.sh
bash mvnw -B -ntp verify
npm --prefix rbac-web ci
npm --prefix rbac-web run build
bash deploy/prepare-mysql.sh
docker build -f deploy/web-dist.Dockerfile -t ooad/rbac-web:rbac3-1216b rbac-web/dist
docker build -f deploy/center.Dockerfile -t ooad/rbac-center:rbac3-1216b rbac-center/target
