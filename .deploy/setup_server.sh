#!/bin/bash
set -e
BASE=/opt/yinling
mkdir -p $BASE/app $BASE/web $BASE/sql $BASE/model

if [ ! -f $BASE/.env ]; then
  DB_PWD=$(openssl rand -hex 16)
  JWT=$(openssl rand -hex 32)
  umask 077
  cat > $BASE/.env <<EOF
DB_ROOT_PASSWORD=$DB_PWD
JWT_SECRET=$JWT
EOF
  echo ".env created"
else
  echo ".env exists"
fi
chmod 600 $BASE/.env

# 防火墙放行 80（若 firewalld 运行）
if systemctl is-active firewalld >/dev/null 2>&1; then
  firewall-cmd --permanent --add-port=80/tcp >/dev/null 2>&1 || true
  firewall-cmd --reload >/dev/null 2>&1 || true
  echo "firewalld 80 opened"
fi
echo "server dir ready: $BASE"
df -h / | tail -1
