#!/bin/bash
set -e
mkdir -p /etc/docker
cat > /etc/docker/daemon.json <<'JSON'
{
  "registry-mirrors": [
    "https://docker.m.daocloud.io",
    "https://docker.1ms.run"
  ],
  "log-driver": "json-file",
  "log-opts": {
    "max-size": "50m",
    "max-file": "3"
  },
  "live-restore": true
}
JSON
systemctl daemon-reload
systemctl restart docker
sleep 3
docker info 2>/dev/null | grep -A4 "Registry Mirrors" || true
echo "--- pull test ---"
time timeout 300 docker pull nginx:1.27-alpine 2>&1 | tail -4
