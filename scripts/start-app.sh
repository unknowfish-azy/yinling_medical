#!/usr/bin/env bash
# =============================================================
# 银铃药守 · 生产式启动器（Linux / macOS）
#
# 用法：
#   ./scripts/start-app.sh                      # 读取 scripts/env 或根目录 .env
#   ./scripts/start-app.sh --env-file /etc/ylysh/prod.env
#   ./scripts/start-app.sh --build              # 缺少 jar 时先打包
#   ./scripts/start-app.sh --skip-db-check      # 跳过数据库预检（不推荐）
#
# 首次使用：chmod +x scripts/start-app.sh
# 退出码：0=成功 1=配置错误 2=依赖/端口错误 3=数据库校验失败 4=启动失败
# =============================================================
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
LOG_DIR="$ROOT/logs"
JAR="$ROOT/target/yinling-medguard-1.0.0-SNAPSHOT.jar"
TOOL="$SCRIPT_DIR/tools/DbCheck.java"

ENV_FILE=""
ENV_NAME=""
DO_BUILD=0
SKIP_DB_CHECK=0
STARTUP_TIMEOUT=120

info() { printf '\033[36m==> %s\033[0m\n' "$1"; }
ok()   { printf '\033[32m    %s\033[0m\n' "$1"; }
warn() { printf '\033[33m    %s\033[0m\n' "$1"; }
fail() { printf '\033[31m    [错误] %s\033[0m\n' "$1"; exit "$2"; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --env-file) ENV_FILE="${2:-}"; shift 2 ;;
    --env) ENV_NAME="${2:-}"; shift 2 ;;
    --build) DO_BUILD=1; shift ;;
    --skip-db-check) SKIP_DB_CHECK=1; shift ;;
    --timeout) STARTUP_TIMEOUT="${2:-120}"; shift 2 ;;
    -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
    *) fail "未知参数：$1" 1 ;;
  esac
done

is_placeholder() {
  [[ -z "${1:-}" ]] && return 0
  [[ "$1" =~ ^(change-?me|replace.*|your[-_\ ].*|placeholder|<.*>|请.*|todo)$ ]]
}

load_env_file() {
  local file="$1"
  [[ -f "$file" ]] || return 1
  while IFS= read -r line || [[ -n "$line" ]]; do
    line="${line%$'\r'}"
    [[ -z "${line// }" || "$line" =~ ^[[:space:]]*# ]] && continue
    [[ "$line" != *=* ]] && continue
    local key="${line%%=*}"
    local value="${line#*=}"
    key="$(echo "$key" | xargs)"
    value="$(echo "$value" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//")"
    # 已存在的环境变量优先（容器/CI 可覆盖）
    if [[ -z "${!key+x}" ]]; then export "$key=$value"; fi
  done < "$file"
  return 0
}

port_open() {
  local host="$1" port="$2"
  if command -v nc >/dev/null 2>&1; then
    nc -z -w 2 "$host" "$port" >/dev/null 2>&1
  else
    (exec 3<>"/dev/tcp/$host/$port") >/dev/null 2>&1
  fi
}

find_driver() {
  local dir="$HOME/.m2/repository/com/mysql"
  [[ -d "$dir" ]] || return 1
  find "$dir" -name 'mysql-connector-j-*.jar' -o -name 'mysql-connector-java-*.jar' 2>/dev/null \
    | grep -v -E 'sources|javadoc' | head -n 1
}

http_health() {
  local url="$1"
  if command -v curl >/dev/null 2>&1; then
    curl -fsS --max-time 2 "$url" 2>/dev/null | grep -q '"status":"UP"'
  elif command -v wget >/dev/null 2>&1; then
    wget -qO- --timeout=2 "$url" 2>/dev/null | grep -q '"status":"UP"'
  else
    return 2
  fi
}

# ---------------- 1. 加载环境变量 ----------------
info "1/8 加载环境变量"
if [[ -n "$ENV_FILE" ]]; then
  [[ -f "$ENV_FILE" ]] || fail "指定的环境文件不存在：$ENV_FILE" 1
  load_env_file "$ENV_FILE"
  ok "已加载 $ENV_FILE"
elif [[ -n "$ENV_NAME" ]]; then
  ENV_CANDIDATE="$SCRIPT_DIR/env.$ENV_NAME"
  [[ -f "$ENV_CANDIDATE" ]] || fail "未找到 $ENV_CANDIDATE，请先执行 cp scripts/env.$ENV_NAME.example scripts/env.$ENV_NAME 并填写" 1
  load_env_file "$ENV_CANDIDATE"
  export DEPLOY_ENV="${DEPLOY_ENV:-$ENV_NAME}"
  ok "已加载 $ENV_CANDIDATE（DEPLOY_ENV=$DEPLOY_ENV）"
elif load_env_file "$SCRIPT_DIR/env"; then
  ok "已加载 $SCRIPT_DIR/env"
elif load_env_file "$ROOT/.env"; then
  ok "已加载 $ROOT/.env"
else
  warn "未找到 scripts/env 或 .env，仅使用当前 shell 环境变量"
fi

PROFILE="${APP_PROFILE:-prod}"
# dev/eval 默认 8081：与 application-dev.yml、application-eval.yml、前端 vite 代理同一口径
if [[ "$PROFILE" == *dev* || "$PROFILE" == *eval* ]]; then
  DEFAULT_PORT=8081
else
  DEFAULT_PORT=8080
fi
SERVER_PORT="${SERVER_PORT:-$DEFAULT_PORT}"

# ---------------- 2. 配置校验 ----------------
info "2/8 校验配置（profile=$PROFILE port=$SERVER_PORT）"
DB_URL="${DB_URL:-}"
if [[ -z "$DB_URL" ]]; then
  for key in DB_HOST DB_NAME DB_USERNAME DB_PASSWORD; do
    if is_placeholder "${!key:-}"; then fail "缺少或未替换配置项 $key（参考 scripts/env.example）" 1; fi
  done
  DB_PORT="${DB_PORT:-3306}"
  DB_PARAMS="${DB_PARAMS:-useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true}"
  DB_URL="jdbc:mysql://${DB_HOST}:${DB_PORT}/${DB_NAME}?${DB_PARAMS}"
else
  is_placeholder "${DB_USERNAME:-}" && fail "缺少 DB_USERNAME" 1
  is_placeholder "${DB_PASSWORD:-}" && fail "缺少 DB_PASSWORD" 1
fi
if [[ "$PROFILE" == "prod" ]]; then
  if [[ -z "${JWT_SECRET:-}" || ${#JWT_SECRET} -lt 32 ]] || is_placeholder "$JWT_SECRET"; then
    fail "JWT_SECRET 必须是 ≥32 位且非占位符的随机字符串（prod 必填）" 1
  fi
fi
export LOG_FILE="${LOG_FILE:-$LOG_DIR/yinling-medguard.log}"
ok "数据源已组装（密码不打印）"

# ---------------- 3. Java ----------------
info "3/8 检查 Java 运行时"
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/java}"
JAVA_BIN="${JAVA_BIN:-$(command -v java || true)}"
[[ -x "$JAVA_BIN" ]] || fail "未找到 java，请安装 JDK 17 并设置 JAVA_HOME" 2
JAVA_VERSION_LINE="$("$JAVA_BIN" -version 2>&1 | head -n 1)"
JAVA_MAJOR="$(printf '%s' "$JAVA_VERSION_LINE" | sed -E 's/.*"([0-9]+).*/\1/')"
[[ "$JAVA_MAJOR" =~ ^[0-9]+$ ]] || fail "无法解析 Java 版本：$JAVA_VERSION_LINE" 2
[[ "$JAVA_MAJOR" -ge 17 ]] || fail "需要 JDK 17+，当前：$JAVA_VERSION_LINE" 2
ok "Java $JAVA_MAJOR（$JAVA_BIN）"

# ---------------- 4. jar ----------------
info "4/8 检查应用产物"
if [[ ! -f "$JAR" ]]; then
  [[ "$DO_BUILD" -eq 1 ]] || fail "未找到 $JAR，请先 mvn -DskipTests package 或加 --build" 2
  command -v mvn >/dev/null 2>&1 || fail "未找到 Maven，无法自动打包" 2
  warn "正在打包（首次较慢）..."
  (cd "$ROOT" && mvn -q -B -DskipTests package) || fail "Maven 打包失败" 2
fi
ok "jar：$JAR"

# ---------------- 5. 端口 ----------------
info "5/8 检查端口"
if port_open 127.0.0.1 "$SERVER_PORT"; then
  fail "端口 $SERVER_PORT 已被占用，请先停止旧实例" 2
fi
ok "端口 $SERVER_PORT 空闲"

# ---------------- 6. 数据库预检 ----------------
info "6/8 数据库连通性与凭据校验"
if [[ "$SKIP_DB_CHECK" -eq 1 ]]; then
  warn "已跳过数据库预检（--skip-db-check）"
else
  DB_HOST_RESOLVED="${DB_HOST:-}"
  if [[ -z "$DB_HOST_RESOLVED" && "$DB_URL" =~ jdbc:mysql://([^:/]+) ]]; then
    DB_HOST_RESOLVED="${BASH_REMATCH[1]}"
  fi
  DB_PORT_RESOLVED="${DB_PORT:-3306}"
  if [[ -n "$DB_HOST_RESOLVED" ]] && ! port_open "$DB_HOST_RESOLVED" "$DB_PORT_RESOLVED"; then
    fail "无法连接数据库 ${DB_HOST_RESOLVED}:${DB_PORT_RESOLVED}（检查网络/防火墙/服务状态）" 3
  fi
  DRIVER="$(find_driver || true)"
  if [[ -z "$DRIVER" ]]; then
    warn "未在 ~/.m2 找到 MySQL 驱动，跳过凭据校验（启动时由 Flyway 校验）"
  else
    DB_OUTPUT="$(DB_CHECK_PASSWORD="$DB_PASSWORD" "$JAVA_BIN" -cp "$DRIVER" "$TOOL" "$DB_URL" "$DB_USERNAME" 2>&1)"
    DB_CODE=$?
    if [[ $DB_CODE -ne 0 ]]; then
      fail "数据库凭据校验失败：$(printf '%s' "$DB_OUTPUT" | tail -n 1)" 3
    fi
    ok "$(printf '%s' "$DB_OUTPUT" | tail -n 1)"
  fi
fi

# ---------------- 7. 启动 ----------------
info "7/8 启动应用"
mkdir -p "$LOG_DIR"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT_LOG="$LOG_DIR/app-$STAMP.out.log"
ERR_LOG="$LOG_DIR/app-$STAMP.err.log"
# shellcheck disable=SC2086
nohup "$JAVA_BIN" ${JAVA_OPTS:-} -jar "$JAR" \
  "--spring.profiles.active=$PROFILE" "--server.port=$SERVER_PORT" \
  >"$OUT_LOG" 2>"$ERR_LOG" &
APP_PID=$!
echo "$APP_PID" > "$LOG_DIR/app.pid"
ok "PID=$APP_PID，日志：$OUT_LOG"

cleanup_fail() {
  if kill -0 "$APP_PID" 2>/dev/null; then kill "$APP_PID" 2>/dev/null; sleep 2; kill -9 "$APP_PID" 2>/dev/null; fi
  fail "$1" 4
}

# ---------------- 8. 健康检查 ----------------
info "8/8 等待健康检查（最多 $STARTUP_TIMEOUT 秒）"
HEALTH_URL="http://127.0.0.1:$SERVER_PORT/actuator/health"
DEADLINE=$(( $(date +%s) + STARTUP_TIMEOUT ))
HEALTHY=0
while [[ $(date +%s) -lt $DEADLINE ]]; do
  kill -0 "$APP_PID" 2>/dev/null || break
  if http_health "$HEALTH_URL"; then HEALTHY=1; break; fi
  if grep -q "Started YlyshApplication" "$OUT_LOG" 2>/dev/null; then HEALTHY=1; break; fi
  sleep 2
done

if [[ $HEALTHY -ne 1 ]]; then
  warn "服务未在预期时间内就绪，最近日志："
  tail -n 40 "$OUT_LOG" 2>/dev/null | sed 's/^/    /'
  tail -n 20 "$ERR_LOG" 2>/dev/null | sed 's/^/    /'
  cleanup_fail "启动失败，已终止进程"
fi

ok "服务已就绪：http://127.0.0.1:$SERVER_PORT"
ok "健康检查：$HEALTH_URL"
ok "停止服务：kill \$(cat $LOG_DIR/app.pid)"
exit 0