#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
: "${COURSE_IMAGE_PREFIX:=ooad}"
source_dir="${COURSE_CACHE:-$ROOT/.cache/course-source}/prepared"
pin=$(sed -n 's/^commit=//p' "$ROOT/course-integration/UPSTREAM.lock")
[[ $(cat "$source_dir/UPSTREAM_COMMIT") == "$pin" && -f "$source_dir/web/dist/index.html" && -f "$source_dir/backend/target/course-project-backend-0.0.1-SNAPSHOT.jar" ]] || { echo 'Run tools/prepare-course.sh --build first'; exit 1; }
docker build -f "$ROOT/course-integration/Dockerfile.backend" -t "$COURSE_IMAGE_PREFIX/course-backend:${pin:0:7}" "$source_dir"
docker build -f "$ROOT/deploy/web-dist.Dockerfile" -t "$COURSE_IMAGE_PREFIX/course-web:${pin:0:7}" "$source_dir/web/dist"
