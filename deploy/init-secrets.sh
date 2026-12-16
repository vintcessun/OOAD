#!/bin/bash
# 在 manager 上创建首发密钥。运行目录只允许 root 访问，重复发布复用原密钥。
set -euo pipefail
umask 077
cd "$(dirname "$0")"
mkdir -p private
chmod 700 private
cd private
for key in mysql-root-password center-db-password course-db-password redis-password course-redis-password mongo-password mongo-root-password audit-service-key admin-password teacher-password student-password dual-password; do
  test -s "$key" || openssl rand -hex 20 | tr -d '\n' > "$key"
done
for key in aes blind row-hmac; do
  test -s "$key" || openssl rand -base64 32 | tr -d '\n' > "$key"
done
for name in redis course-redis; do
  printf 'requirepass %s\n' "$(cat "$name-password")" > "$name.conf"
done
printf 'mongodb://rbac:%s@mongodb:27017/rbac_logs?authSource=rbac_logs' "$(cat mongo-password)" > mongo-uri
test -s jwt-private.pem || openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out jwt-private.pem
openssl pkey -in jwt-private.pem -pubout -out jwt-public.pem
if ! test -s tls.crt; then
  : "${TLS_SAN:?Set comma-separated IP or DNS entries for the gateway}"
  openssl req -x509 -newkey rsa:2048 -nodes -days 180 -keyout tls.key -out tls.crt -subj /CN=rbac3 -addext "subjectAltName=$TLS_SAN"
fi
