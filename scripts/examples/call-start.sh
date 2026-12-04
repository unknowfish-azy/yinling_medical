#!/usr/bin/env bash
# =============================================================
# 启动器调用示例（Shell / bash 4+，Linux、macOS、Git Bash）
#
# 运行前提：
#   1. JDK 17+ 且 JAVA_HOME 正确
#   2. 已构建 target/yinling-medguard-1.0.0-SNAPSHOT.jar
#   3. 已完成 scripts/env 配置（数据库密码、JWT_SECRET）
#
# 用法：
#   chmod +x scripts/examples/call-start.sh
#   ./scripts/examples/call-start.sh                 # 基础调用
#   ENV_FILE=/etc/ylysh/prod.env ./scripts/examples/call-start.sh
#   ./scripts/examples/call-start.sh --async         # 异步调用
#   ./scripts/examples/call-start.sh --skip-db-check # 跳过数据库预检
# =============================================================
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
START="$ROOT/scripts/start-app.sh"
JAR="$ROOT/target/yinling-medguard-1.0.0-SNAPSHOT.jar"
HEALTH_URL="${HEALTH_URL:-http://127.0.0.1:8080/actuator/health}"

# ---------- 可选参数（全部可用环境变量覆盖） ----------
ENV_FILE="${ENV_FILE:-$ROOT/scripts/env}"   # 配置文件路径
STARTUP_TIMEOUT="${STARTUP_TIMEOUT:-120}"   # 等待健康检查的秒数
BUILD_FLAG=""                               # 传 --build 时自动打包
SKIP_DB_FLAG=""                             # 传 --skip-db-check 时跳过预检
ASYNC_MODE=0                                # 传 --async 时后台启动

for arg in "$@"; do
  case "$arg" in
    --async) ASYNC_MODE=1 ;;
    --build) BUILD_FLAG="--build" ;;
    --skip-db-check) SKIP_DB_FLAG="--skip-db-check" ;;
    *) echo "未知参数：$arg" >&2; exit 1 ;;
  esac
done

# ---------- 调用前环境检查 ----------
echo "[check] 启动脚本与产物"
[[ -x "$START" ]] || { echo "[错误] 缺少可执行脚本 $START，先执行 chmod +x scripts/start-app.sh" >&2; exit 2; }
[[ -f "$JAR" ]]   || echo "[警告] 未找到 jar（如传 --build 会在启动时自动打包）"
[[ -f "$ENV_FILE" ]] || { echo "[错误] 配置文件不存在：$ENV_FILE" >&2; exit 1; }
command -v java >/dev/null 2>&1 || { echo "[错误] 未找到 java" >&2; exit 2; }
echo "[check] java: $(java -version 2>&1 | head -n 1)"

# ---------- 结果校验函数 ----------
verify_health() {
  local retries=10
  while (( retries > 0 )); do
    if command -v curl >/dev/null 2>&1 && curl -fsS --max-time 2 "$HEALTH_URL" | grep -q '"status":"UP"'; then
      echo "[ok] 健康检查通过：$HEALTH_URL"
      return 0
    fi
    sleep 1; (( retries-- ))
  done
  echo "[错误] 健康检查未通过：$HEALTH_URL" >&2
  return 4
}

# ---------- 同步调用 + 退出码分支 ----------
run_sync() {
  "$START" --env-file "$ENV_FILE" --timeout "$STARTUP_TIMEOUT" $BUILD_FLAG $SKIP_DB_FLAG
  local code=$?
  case $code in
    0) echo "[ok] 启动成功"; verify_health ;;
    1) echo "[错误] 配置缺失或占位符未替换，请检查 $ENV_FILE" >&2; exit 1 ;;
    2) echo "[错误] JDK/jar/端口等依赖问题" >&2; exit 2 ;;
    3) echo "[错误] 数据库连不上或账号密码错误" >&2; exit 3 ;;
    4) echo "[错误] 进程启动失败，查看 logs/app-*.out.log" >&2; exit 4 ;;
    *) echo "[错误] 未知退出码：$code" >&2; exit $code ;;
  esac
}

# ---------- 异步调用：后台启动并立即返回 ----------
run_async() {
  local log="$ROOT/logs/call-start-$(date +%Y%m%d-%H%M%S).log"
  mkdir -p "$ROOT/logs"
  "$START" --env-file "$ENV_FILE" --timeout "$STARTUP_TIMEOUT" $BUILD_FLAG $SKIP_DB_FLAG >"$log" 2>&1 &
  local pid=$!
  echo "[async] 启动器 PID=$pid，输出：$log"
  echo "[async] 稍后用以下命令确认结果："
  echo "        tail -n 20 $log"
  echo "        curl -s $HEALTH_URL"
  # 可选：等待最多 5 秒做快速失败探测
  sleep 5
  if kill -0 "$pid" 2>/dev/null; then
    echo "[async] 启动器仍在运行（正常，健康检查最长 ${STARTUP_TIMEOUT}s）"
  else
    wait "$pid"; local code=$?
    echo "[async] 启动器已退出，退出码=$code"
    tail -n 20 "$log"
  fi
}

if [[ "$ASYNC_MODE" -eq 1 ]]; then run_async; else run_sync; fi

# ---------- 预期输出（成功） ----------
# ==> 1/8 加载环境变量
#     Java 17（...）
#     DB_OK MySQL 8.0.x / ylysh_db
# ==> 7/8 启动应用
#     服务已就绪：http://127.0.0.1:8080
# [ok] 启动成功
# [ok] 健康检查通过：http://127.0.0.1:8080/actuator/health