#!/usr/bin/env bash
# =============================================================================
# 发布制品哈希校验（生产 Linux / Docker Compose 环境）
#
# 校验目标（任一不满足即失败）：
#   1. 宿主机实际运行的 jar 与发布包 jar 完全一致；
#   2. 与发布单登记的基线 SHA256 一致（未提供基线视为失败，避免自证）；
#   3. 容器内 /app/app.jar 与宿主机一致（防止挂载错版本）；
#   4. 可选：前端入口 index.html 哈希，供与发布包比对。
#
# 使用方法：
#   EXPECTED_SHA256=<发布单基线> bash scripts/release/verify-artifact.sh
#   APP_JAR=/opt/yinling/app/app.jar \
#   REL_JAR=/opt/yinling/releases/current/app.jar \
#   WEB_INDEX=/opt/yinling/web/dist/index.html \
#   EVID=/opt/yinling/evidence/<RELEASE_ID> \
#   EXPECTED_SHA256=<基线> \
#   bash scripts/release/verify-artifact.sh
#
# 可配置环境变量：
#   APP_JAR        容器实际挂载的 jar，默认 /opt/yinling/app/app.jar
#   REL_JAR        发布包中的 jar，默认 /opt/yinling/releases/current/app.jar
#   WEB_INDEX      前端入口文件；留空则跳过
#   EXPECTED_SHA256 发布单基线哈希（必填）
#   CONTAINER      API 容器名，默认 yinling-api
#   EVID           证据目录；为空时读取 /opt/yinling/evidence/.current
#
# 退出码：
#   0 = 全部一致    1 = 存在不一致或缺少基线    2 = 证据目录不可写
# =============================================================================
set -uo pipefail

APP_JAR="${APP_JAR:-/opt/yinling/app/app.jar}"
REL_JAR="${REL_JAR:-/opt/yinling/releases/current/app.jar}"
WEB_INDEX="${WEB_INDEX:-}"
EXPECTED_SHA256="${EXPECTED_SHA256:-}"
CONTAINER="${CONTAINER:-yinling-api}"

EVID="${EVID:-$(cat /opt/yinling/evidence/.current 2>/dev/null || true)}"
if [ -z "$EVID" ]; then
  EVID="$(pwd)/evidence/$(date +%Y%m%d-%H%M%S)"
fi
if ! mkdir -p "$EVID" 2>/dev/null; then
  echo "[FAIL] 证据目录不可写：$EVID"
  exit 2
fi

LOG="$EVID/03-artifact-sha256.txt"
: > "$LOG"
rc=0

log() {
  printf '%s\n' "$*" | tee -a "$LOG"
}

# 统一小写，避免大小写差异造成误判
sha_of() {
  sha256sum "$1" 2>/dev/null | awk '{print tolower($1)}'
}

log "校验时间：$(date '+%F %T %Z')"
log "证据目录：$EVID"

if [ ! -f "$APP_JAR" ]; then
  log "[FAIL] 缺少运行制品：$APP_JAR"
  exit 1
fi
if [ ! -f "$REL_JAR" ]; then
  log "[FAIL] 缺少发布包制品：$REL_JAR"
  exit 1
fi

APP_SHA=$(sha_of "$APP_JAR")
REL_SHA=$(sha_of "$REL_JAR")
log "APP_JAR=$APP_JAR"
log "APP_SHA256=$APP_SHA"
log "REL_SHA256=$REL_SHA"
log "SIZE_BYTES=$(stat -c '%s' "$APP_JAR")"
log "MTIME=$(stat -c '%y' "$APP_JAR")"

# 1. 运行制品与发布包一致
if [ -n "$APP_SHA" ] && [ "$APP_SHA" = "$REL_SHA" ]; then
  log "[PASS] 运行 jar 与发布包一致"
else
  log "[FAIL] 运行 jar 与发布包不一致"
  rc=1
fi

# 2. 与发布单基线一致（未提供基线直接判失败）
if [ -z "$EXPECTED_SHA256" ]; then
  log "[FAIL] 未提供 EXPECTED_SHA256 基线，无法确认制品来源"
  rc=1
else
  expected_lc=$(printf '%s' "$EXPECTED_SHA256" | tr 'A-Z' 'a-z')
  if [ "$APP_SHA" = "$expected_lc" ]; then
    log "[PASS] 与发布单基线哈希一致"
  else
    log "[FAIL] 与发布单基线哈希不一致：expected=$expected_lc"
    rc=1
  fi
fi

# 3. 容器内制品一致
#    未安装 docker 或守护进程不可用时降级为提示；
#    docker 可用但容器内读不到制品，视为不一致。
if command -v docker >/dev/null 2>&1; then
  if docker info >/dev/null 2>&1; then
    IN_SHA=$(docker exec "$CONTAINER" sha256sum /app/app.jar 2>/dev/null | awk '{print tolower($1)}')
    if [ -z "$IN_SHA" ]; then
      log "[FAIL] 无法读取容器 $CONTAINER 内的 /app/app.jar，请确认容器已启动且挂载正确"
      rc=1
    elif [ "$IN_SHA" = "$APP_SHA" ]; then
      log "[PASS] 容器内 jar 与宿主机一致"
    else
      log "[FAIL] 容器内 jar 不一致：in=$IN_SHA host=$APP_SHA"
      rc=1
    fi
  else
    log "[WARN] Docker 守护进程不可用，跳过容器内制品校验"
  fi
else
  log "[WARN] 未找到 docker 命令，跳过容器内制品校验"
fi

# 4. 前端入口哈希（可选）
if [ -n "$WEB_INDEX" ]; then
  if [ -f "$WEB_INDEX" ]; then
    log "WEB_INDEX=$WEB_INDEX"
    log "WEB_INDEX_SHA256=$(sha_of "$WEB_INDEX")"
  else
    log "[FAIL] 缺少前端入口：$WEB_INDEX"
    rc=1
  fi
fi

log "最终结论：$([ "$rc" -eq 0 ] && echo PASS || echo FAIL)"
echo "证据已写入：$LOG"
exit "$rc"