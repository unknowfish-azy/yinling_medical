#!/usr/bin/env bash
# =============================================================================
# 发布后健康检查（生产 Linux / Docker Compose 环境）
#
# 用途：
#   1. 校验后端直连与 Nginx 反向代理两条链路均返回 UP；
#   2. 校验数据库组件状态，避免「进程活着但库连不上」的假通过；
#   3. 校验容器 healthcheck 与前端首页可访问；
#   4. 将原始响应与判定结果写入证据目录，直接作为上线清单的证据文件。
#
# 使用方法：
#   bash scripts/release/verify-health.sh
#   BASE_URL=http://127.0.0.1:8080 \
#   PROXY_URL=http://127.0.0.1/backend \
#   FRONTEND_URL=http://127.0.0.1/ \
#   EVID=/opt/yinling/evidence/1.0.0-20261206-100000 \
#   bash scripts/release/verify-health.sh
#
# 可配置环境变量：
#   BASE_URL      后端直连地址，默认 http://127.0.0.1:8080
#   PROXY_URL     经 Nginx 的地址（留空则跳过），例如 http://127.0.0.1/backend
#   FRONTEND_URL  前端首页地址（留空则跳过），例如 http://127.0.0.1/
#   TIMEOUT       单次请求超时秒数，默认 5
#   RETRIES       最大重试次数，默认 12（约 60 秒）
#   INTERVAL      重试间隔秒数，默认 5
#   EVID          证据目录；为空时依次取 /opt/yinling/evidence/.current、./evidence/<时间戳>
#   CONTAINER     API 容器名，默认 yinling-api
#
# 退出码：
#   0 = 全部通过    1 = 存在失败项    2 = 证据目录不可写
# =============================================================================
set -uo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
PROXY_URL="${PROXY_URL:-}"
FRONTEND_URL="${FRONTEND_URL:-}"
TIMEOUT="${TIMEOUT:-5}"
RETRIES="${RETRIES:-12}"
INTERVAL="${INTERVAL:-5}"
CONTAINER="${CONTAINER:-yinling-api}"

# 证据目录：优先使用显式传入值，其次读取发布脚本写入的 .current
EVID="${EVID:-$(cat /opt/yinling/evidence/.current 2>/dev/null || true)}"
if [ -z "$EVID" ]; then
  EVID="$(pwd)/evidence/$(date +%Y%m%d-%H%M%S)"
fi
if ! mkdir -p "$EVID" 2>/dev/null; then
  echo "[FAIL] 证据目录不可写：$EVID"
  exit 2
fi

LOG="$EVID/02-health-summary.txt"
: > "$LOG"
rc=0

log() {
  # 同时输出到终端与证据文件，便于人工复核与归档
  printf '%s\n' "$*" | tee -a "$LOG"
}

# 轮询检查某个健康地址，成功返回 0
check_health() {
  local name="$1" url="$2" out="$3" code="" i body
  for ((i = 1; i <= RETRIES; i++)); do
    code=$(curl -sS -o "$out" -w '%{http_code}' --max-time "$TIMEOUT" "$url" 2>/dev/null || echo 000)
    if [ "$code" = "200" ] && grep -q '"status"[[:space:]]*:[[:space:]]*"UP"' "$out" 2>/dev/null; then
      log "[PASS] $name HTTP=$code 第 ${i} 次探测成功 URL=$url"
      return 0
    fi
    sleep "$INTERVAL"
  done
  log "[FAIL] $name HTTP=${code:-000} 连续 ${RETRIES} 次未通过 URL=$url"
  return 1
}

log "检查时间：$(date '+%F %T %Z')"
log "证据目录：$EVID"

# 1. 后端直连健康检查
check_health "后端直连" "$BASE_URL/actuator/health" "$EVID/01-health.json" || rc=1

# 2. 反向代理健康检查（可选）
if [ -n "$PROXY_URL" ]; then
  check_health "Nginx 反向代理" "$PROXY_URL/actuator/health" "$EVID/01-health-proxy.json" || rc=1
else
  log "[SKIP] 未配置 PROXY_URL，跳过反向代理检查"
fi

# 3. 数据库组件：进程存活不代表依赖可用，必须单独判定
if [ -f "$EVID/01-health.json" ] \
  && tr -d '\n' < "$EVID/01-health.json" | grep -Eq '"db"[[:space:]]*:[[:space:]]*\{[^}]*"status"[[:space:]]*:[[:space:]]*"UP"'; then
  log "[PASS] 数据库组件 UP"
else
  log "[FAIL] 数据库组件非 UP，请检查 DB_URL / 账号 / 连接数"
  rc=1
fi

# 4. 容器 healthcheck（无 docker 命令时降级为提示，不阻断）
if command -v docker >/dev/null 2>&1; then
  # 用 if 捕获退出码：Docker Desktop 的 WSL 转发脚本在未启用集成时会把提示打到 stdout
  if state=$(docker inspect --format '{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$CONTAINER" 2>/dev/null); then
    [ -n "$state" ] || state=""
  else
    state=""
  fi
  if [ -z "$state" ]; then
    log "[WARN] 无法读取容器 $CONTAINER 状态（Docker 不可用或容器未创建），跳过该子项"
  else
    running=${state%%|*}
    health=${state##*|}
    if [ "$running" = "running" ] && { [ "$health" = "healthy" ] || [ "$health" = "none" ]; }; then
      log "[PASS] 容器 $CONTAINER 运行中，健康状态=$health"
    else
      log "[FAIL] 容器 $CONTAINER 状态=$running，健康状态=$health"
      rc=1
    fi
  fi
else
  log "[WARN] 未找到 docker 命令，跳过容器健康状态检查"
fi

# 5. 前端首页（可选）
if [ -n "$FRONTEND_URL" ]; then
  home=$(curl -s -o /dev/null -w '%{http_code}' --max-time "$TIMEOUT" "$FRONTEND_URL" 2>/dev/null || echo 000)
  if [ "$home" = "200" ]; then
    log "[PASS] 前端首页 HTTP=$home URL=$FRONTEND_URL"
  else
    log "[FAIL] 前端首页 HTTP=$home URL=$FRONTEND_URL"
    rc=1
  fi
else
  log "[SKIP] 未配置 FRONTEND_URL，跳过首页检查"
fi

log "最终结论：$([ "$rc" -eq 0 ] && echo PASS || echo FAIL)"
echo "证据已写入：$EVID/01-health.json、$LOG"
exit "$rc"