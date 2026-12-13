#!/usr/bin/env bash
# =============================================================================
# 银铃药守 R1 部署命令集（目标机实测适配版）
#
# 目标机 : 47.110.73.0  CentOS Linux 7 (Core)  kernel 3.10.0-1160.119.1.el7
# 运行时 : Docker 26.1.4 / Docker Compose v2.27.1 / OpenJDK 17.0.21
# 数据库 : MySQL 8.0.46，Flyway schema 版本由 jar 内 db/migration 自动探测（不再硬编码）
# 目录   : /opt/yinling（app / web / config / backups / releases / logs）
#
# 用法：
#   bash r1_deploy.sh check                        # 仅前置检查，不改动任何东西
#   bash r1_deploy.sh backup                       # 仅备份 jar/dist/DB/compose
#   bash r1_deploy.sh switch /opt/yinling/app/app.jar.new   # 原子替换并健康门禁
#   bash r1_deploy.sh frontend /path/web-dist.tar.gz        # 可选，更新静态资源
#   bash r1_deploy.sh web-mount                     # 检测 bind mount 漂移并自动重建容器
#   bash r1_deploy.sh verify                       # 部署后功能/接口/性能验证
#   bash r1_deploy.sh rollback /opt/yinling/backups/deploy-YYYYmmdd-HHMMSS
#   bash r1_deploy.sh all /opt/yinling/app/app.jar.new      # check+backup+switch+verify+archive
#
# 退出码：0 成功 / 2 参数错误 / 10 前置检查失败 / 20 备份失败
#         30 替换或健康门禁失败（已自动回滚）/ 40 验证失败 / 50 回滚失败
# =============================================================================
set -uo pipefail

APP_DIR=${APP_DIR:-/opt/yinling}
JAR=$APP_DIR/app/app.jar
COMPOSE=$APP_DIR/docker-compose.yml
NGINX_CONF=$APP_DIR/web/nginx.conf
TS=${TS:-$(date +%Y%m%d-%H%M%S)}
LOG_DIR=$APP_DIR/logs
LOG=$LOG_DIR/deploy-$TS.log
BK=${BK:-$APP_DIR/backups/deploy-$TS}
BASE=${BASE:-http://127.0.0.1/backend}
# Flyway 期望版本：优先显式传入；否则从当前 jar 的 db/migration 自动探测；
# 探测失败（jar 缺失/非 zip/目录缺失）才回退硬编码，并输出诊断，避免硬编码漂移被静默吞掉。
EXPECTED_FLYWAY=${EXPECTED_FLYWAY:-}
EXPECTED_ENTRIES=${EXPECTED_ENTRIES:-202}
STATE_DIR=${STATE_DIR:-$APP_DIR/state}
BASELINE=$STATE_DIR/web-mount-baseline.tsv
WSTATE=$STATE_DIR/web-mount-watch.state
MOUNT_WATCH_INTERVAL=${MOUNT_WATCH_INTERVAL:-60}
MOUNT_WATCH_RETRY=${MOUNT_WATCH_RETRY:-30}
STEP=init
PASS=0
FAIL=0

mkdir -p "$LOG_DIR" || { echo "无法创建日志目录 $LOG_DIR"; exit 1; }
exec > >(tee -a "$LOG") 2>&1

# [v2 新增] 静默看护日志：mount-watch-once 无任何输出时删除 0 字节日志；
# 有输出（初始化/漂移/故障）时保持原有日志内容与格式不变。
# WATCH_QUIET_LOG=0 可完全复现原版本的 0 字节日志行为，用于对照测试。
if [ "${1:-}" = "mount-watch-once" ] && [ "${WATCH_QUIET_LOG:-1}" = "1" ]; then
  trap '[ -f "$LOG" ] && [ ! -s "$LOG" ] && rm -f "$LOG"' EXIT
fi

ok()  { PASS=$((PASS + 1)); printf 'PASS %-8s %s\n' "$1" "$2"; }
bad() { FAIL=$((FAIL + 1)); printf 'FAIL %-8s %s %s\n' "$1" "$2" "${3:-}"; }

die() {
  local msg=$1 code=${2:-1}
  printf '\n[FAIL][%s] %s\n' "$STEP" "$msg"
  printf '日志：%s\n' "$LOG"
  [ -s "$BK/app.jar" ] && printf '回滚：bash %s rollback %s\n' "$0" "$BK"
  exit "$code"
}

say() { printf '\n[%s][%s] %s\n' "$(date '+%F %T')" "$STEP" "$*"; }
warn() { printf 'WARN %-8s %s %s\n' "$1" "$2" "${3:-}"; }

usage() {
  sed -n '9,20p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
}

# -----------------------------------------------------------------------------
# 前置检查（只读）
# -----------------------------------------------------------------------------
preflight() {
  STEP=preflight
  PASS=0
  FAIL=0
  say "前置检查开始"

  # P01 操作系统与内核
  if grep -q 'CentOS Linux release 7' /etc/centos-release 2>/dev/null; then
    ok P01 "CentOS 7：$(grep -o 'CentOS Linux release [0-9.]*' /etc/centos-release | head -1)（EOL，禁止 yum update）"
  else
    bad P01 "非预期系统：$(head -1 /etc/centos-release 2>/dev/null || uname -a)"
  fi
  case "$(uname -r)" in
    3.10.*|4.*|5.*|6.*) ok P01b "内核 $(uname -r)" ;;
    *) bad P01b "内核 $(uname -r) 与实测基线 3.10 不一致，需重新评估" ;;
  esac

  # P02 资源
  local mem_avail swap_total cpu
  mem_avail=$(free -m | awk '/^Mem:/{print $7}')
  swap_total=$(free -m | awk '/^Swap:/{print $2}')
  cpu=$(nproc)
  [ "${mem_avail:-0}" -ge 300 ] && ok P02 "可用内存 ${mem_avail}MB" \
    || bad P02 "可用内存 ${mem_avail}MB < 300MB" "先释放内存或扩容"
  [ "${swap_total:-0}" -ge 512 ] && ok P02b "Swap ${swap_total}MB" \
    || bad P02b "Swap ${swap_total}MB < 512MB" "发布期间有 OOM 风险"
  [ "${cpu:-0}" -ge 2 ] && ok P02c "CPU ${cpu} vCPU" || bad P02c "CPU ${cpu} < 2 vCPU"

  # P03 磁盘与 inode
  local disk_mb disk_use inode_use
  disk_mb=$(df -Pm /opt | awk 'NR==2{print $4}')
  disk_use=$(df -P /opt | awk 'NR==2{print $5}')
  inode_use=$(df -Pi /opt | awk 'NR==2{print $5}')
  [ "${disk_mb:-0}" -ge 2048 ] && ok P03 "根分区可用 ${disk_mb}MB（已用 ${disk_use}）" \
    || bad P03 "根分区可用 ${disk_mb}MB < 2GB" "清理 /opt/yinling/backups 或扩容"
  ok P03b "inode 使用率 ${inode_use}"

  # P04 Docker / Compose
  if docker info >/dev/null 2>&1; then
    ok P04 "Docker $(docker version --format '{{.Server.Version}}')"
  else
    bad P04 "Docker daemon 不可用" "systemctl status docker"
  fi
  local compose_ver
  compose_ver=$(docker compose version 2>/dev/null | grep -o 'v2\.[0-9][0-9.]*' | head -1)
  case "$compose_ver" in
    v2.27*|v2.2[89]*|v2.[3-9]*) ok P04b "Compose $compose_ver" ;;
    *) bad P04b "Compose ${compose_ver:-未安装}" "实测基线 v2.27.1" ;;
  esac

  # P05 容器状态
  local c st
  for c in yinling-api yinling-mysql yinling-web; do
    st=$(docker inspect -f '{{.State.Running}}' "$c" 2>/dev/null || echo false)
    [ "$st" = "true" ] && ok P05 "容器 $c 运行中" || bad P05 "容器 $c 未运行" "docker ps -a | grep $c"
  done

  # P05b 前端 bind mount 一致性（只读检测，不改动）
  if web_mount_in_sync; then
    ok P05b "yinling-web bind mount 与宿主 dist 一致"
  else
    bad P05b "yinling-web bind mount 漂移或不可读" "bash $0 web-mount 可自动重建"
  fi

  # P05c 看护基准快照状态（只读）
  if [ -s "$BASELINE" ]; then
    local bl_age=$(( ($(date +%s) - $(stat -c %Y "$BASELINE" 2>/dev/null || date +%s)) / 86400 ))
    [ "$bl_age" -le 7 ] && ok P05c "看护基准快照存在（${bl_age} 天前）" \
      || bad P05c "看护基准快照已 ${bl_age} 天未更新" "bash $0 mount-baseline-save 或检查 timer"
  else
    bad P05c "看护基准快照不存在" "bash $0 mount-baseline-save 初始化"
  fi

  # P06 端口：80 必须是 docker-proxy；3306/8080 不得映射到宿主机
  if ss -lntp 2>/dev/null | awk '$4 ~ /:80$/' | grep -q docker-proxy; then
    ok P06 "80/tcp 由 docker-proxy 监听"
  else
    bad P06 "80/tcp 未被 docker-proxy 监听" "ss -lntp | grep ':80 '"
  fi
  [ -z "$(docker port yinling-api 2>/dev/null)" ] && ok P06b "api 未映射宿主机端口（仅容器网络）" \
    || bad P06b "api 映射了宿主机端口" "docker port yinling-api"
  [ -z "$(docker port yinling-mysql 2>/dev/null)" ] && ok P06c "mysql 未映射宿主机端口" \
    || bad P06c "mysql 映射了宿主机端口" "docker port yinling-mysql"

  # P07 权限
  local env_perm jar_perm
  env_perm=$(stat -c '%U:%G %a' "$APP_DIR/.env" 2>/dev/null || echo missing)
  jar_perm=$(stat -c '%U:%G %a' "$JAR" 2>/dev/null || echo missing)
  [ "$env_perm" = "root:root 600" ] && ok P07 ".env 权限 $env_perm" \
    || bad P07 ".env 权限 $env_perm" "chown root:root $APP_DIR/.env && chmod 600 $APP_DIR/.env"
  case "$jar_perm" in
    "root:root 644") ok P07b "app.jar 权限 $jar_perm" ;;
    *) bad P07b "app.jar 权限 $jar_perm" "chown root:root $JAR && chmod 644 $JAR" ;;
  esac
  [ -r "$JAR" ] && ok P07c "app.jar 可读" || bad P07c "app.jar 不可读"

  # P08 时间同步（日志与 token 校验依赖）
  if timedatectl 2>/dev/null | grep -q 'NTP synchronized: yes'; then
    ok P08 "NTP 已同步：$(date '+%F %T %Z')"
  else
    bad P08 "NTP 未同步" "timedatectl status"
  fi

  # P09 出网（大模型）。401 代表网络可达、仅缺 Key，属正常
  if grep -q '^AGENT_LLM_ENABLED=true' "$APP_DIR/.env" 2>/dev/null; then
    local code
    code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 8 \
      https://dashscope.aliyuncs.com/compatible-mode/v1/models 2>/dev/null || echo 000)
    case "$code" in
      000) bad P09 "dashscope 不可达" "curl -v --max-time 8 https://dashscope.aliyuncs.com" ;;
      *) ok P09 "dashscope 可达（HTTP $code）" ;;
    esac
  else
    ok P09 "AGENT_LLM_ENABLED 未开启，跳过出网检查"
  fi

  # P10 基线健康、Flyway、错误日志
  if curl -fsS -m 10 "$BASE/actuator/health" 2>/dev/null | grep -q '"UP"'; then
    ok P10 "基线健康检查 UP"
  else
    bad P10 "基线健康检查非 UP" "curl $BASE/actuator/health；docker logs --tail 200 yinling-api"
  fi

  local db_pw fw_ver jar_fw_max
  db_pw=$(grep '^DB_ROOT_PASSWORD=' "$APP_DIR/.env" | cut -d= -f2-)
  fw_ver=$(docker exec yinling-mysql mysql -uroot -p"$db_pw" -N \
    -e "select max(cast(version as unsigned)) from ylysh_db.flyway_schema_history where success=1;" \
    2>/dev/null | tr -d '[:space:]')
  fw_ver=${fw_ver:-0}
  # 期望版本：显式传入优先；否则从当前 jar 探测；探测失败回退 41 并显式告警
  if [ -z "$EXPECTED_FLYWAY" ]; then
    jar_fw_max=$(flyway_jar_max "$JAR" 41)
    EXPECTED_FLYWAY=$jar_fw_max
    if [ "$jar_fw_max" = "41" ]; then
      say "P10b 诊断：未显式传入 EXPECTED_FLYWAY，且 jar 探测失败，回退默认 41（可能过期）"
    else
      say "P10b 诊断：期望版本由当前 jar 探测得出 V$jar_fw_max"
    fi
  fi
  [ "$fw_ver" = "$EXPECTED_FLYWAY" ] && ok P10b "Flyway 版本 $fw_ver" \
    || bad P10b "Flyway 版本 ${fw_ver:-读取失败}，预期 $EXPECTED_FLYWAY" \
         "确认是否执行过迁移；jar 内版本见 P10f/P10g"

  # 维度一：依赖存在性——迁移目录与脚本齐全、无缺号重号
  local mdir gaps
  mdir="$APP_DIR/src/db/migration"
  if [ ! -d "$mdir" ]; then
    # 生产机通常不保留源码，退回用 jar 内的迁移清单作为依赖存在性依据
    if flyway_jar_versions "$JAR" >/dev/null 2>&1; then
      ok P10e "迁移依赖存在（以 jar 内清单为准，共 $(flyway_jar_versions "$JAR" | wc -l) 项）"
    else
      bad P10e "迁移依赖缺失：$mdir 不存在且 jar 内未解析出 db/migration" \
           "确认 jar 为完整 Spring Boot 产物；bash r1_deploy.sh check"
    fi
  else
    gaps=$(flyway_seq_gaps "$mdir")
    if [ -n "$gaps" ]; then
      bad P10e "迁移版本序列异常：$(echo "$gaps" | tr '\n' ' ')" \
           "补齐缺号或移除重复脚本；Flyway 对版本连续性敏感"
    else
      ok P10e "迁移依赖完整（$(find "$mdir" -maxdepth 1 -name 'V*__*.sql' | wc -l) 个脚本，无缺号重号）"
    fi
  fi

  # 维度二：加载状态——jar 可读且能解析出迁移清单
  local jar_vers jar_cnt
  jar_vers=$(flyway_jar_versions "$JAR" 2>/dev/null)
  if [ -z "$jar_vers" ]; then
    bad P10f "jar 迁移清单不可解析（$JAR）" \
         "确认 jar 完整：python3 -c \"import zipfile;zipfile.ZipFile('$JAR').testzip()\""
  else
    jar_cnt=$(echo "$jar_vers" | wc -l)
    [ "$jar_cnt" -gt 0 ] && ok P10f "jar 迁移清单可解析（${jar_cnt} 项，最高 V$(echo "$jar_vers" | tail -1)）" \
      || bad P10f "jar 迁移清单为空" "重新打包 app.jar"
  fi

  # 维度三：版本兼容性——DB 已应用版本不得高于待发布版本，并列出待应用项
  if [ "${fw_ver:-0}" -gt "${EXPECTED_FLYWAY:-0}" ]; then
    bad P10g "版本不兼容：DB 已应用 V$fw_ver 高于待发布 V$EXPECTED_FLYWAY" \
         "DB 曾由更高版本应用，禁止降级发布（Flyway 会校验失败）"
  else
    local pending
    pending=$(comm -23 <(flyway_jar_versions "$JAR" 2>/dev/null) \
                       <(docker exec yinling-mysql mysql -uroot -p"$db_pw" -N \
                           -e "select cast(version as unsigned) from ylysh_db.flyway_schema_history where success=1;" \
                           2>/dev/null | tr -d '[:space:]' | sort -n -u) 2>/dev/null \
             | tr '\n' ' ' | sed 's/ $//')
    if [ -n "$pending" ]; then
      ok P10g "版本兼容，待应用：${pending:-无}（DB V$fw_ver → 目标 V$EXPECTED_FLYWAY）"
    else
      ok P10g "版本兼容，无待应用迁移（DB V$fw_ver）"
    fi
  fi

  local err_cnt
  err_cnt=$(docker logs --since 10m yinling-api 2>&1 | grep -cE 'ERROR|Exception' || true)
  [ "${err_cnt:-0}" -eq 0 ] && ok P10c "近 10 分钟 ERROR/Exception 0 条" \
    || bad P10c "近 10 分钟 ERROR/Exception ${err_cnt} 条" "docker logs --since 10m yinling-api | grep -E 'ERROR|Exception'"

  if (cd "$APP_DIR" && docker compose config --quiet >/dev/null 2>&1); then
    ok P10d "docker-compose.yml 语法与变量解析通过"
  else
    bad P10d "compose 配置解析失败" "cd $APP_DIR && docker compose config"
  fi

  say "前置检查完成：PASS=$PASS FAIL=$FAIL"
  [ "$FAIL" -eq 0 ] || return 10
  return 0
}

# -----------------------------------------------------------------------------
# 备份：jar / dist / DB / compose / nginx，并逐项校验
# -----------------------------------------------------------------------------
backup() {
  STEP=backup
  say "备份到 $BK"
  mkdir -p "$BK" || die "无法创建备份目录 $BK" 20

  cp -a "$JAR" "$BK/app.jar" || die "备份 jar 失败" 20
  [ -s "$BK/app.jar" ] || die "备份 jar 为空" 20

  cp -a "$COMPOSE" "$BK/docker-compose.yml" || die "备份 compose 失败" 20
  cp -a "$NGINX_CONF" "$BK/nginx.conf" || die "备份 nginx.conf 失败" 20

  ( cd "$APP_DIR/web" && find dist -type f -print0 | sort -z | xargs -0 sha256sum ) \
    > "$BK/dist-before.sha256" || die "记录 dist 哈希失败" 20
  tar -czf "$BK/web-dist.tar.gz" -C "$APP_DIR/web" dist || die "打包 dist 失败" 20
  tar -tzf "$BK/web-dist.tar.gz" >/dev/null 2>&1 || die "dist 备份包损坏" 20

  local db_pw
  db_pw=$(grep '^DB_ROOT_PASSWORD=' "$APP_DIR/.env" | cut -d= -f2-)
  docker exec yinling-mysql mysqldump -uroot -p"$db_pw" \
    --single-transaction --quick --routines --events --databases ylysh_db \
    2>/dev/null | gzip > "$BK/ylysh_db.sql.gz"
  gzip -t "$BK/ylysh_db.sql.gz" 2>/dev/null || die "SQL 备份 gzip 校验失败" 20
  local db_size
  db_size=$(stat -c '%s' "$BK/ylysh_db.sql.gz")
  [ "$db_size" -gt 10240 ] || die "SQL 备份仅 ${db_size}B，疑似为空" 20
  ok B01 "数据库备份 ${db_size}B 且 gzip 可解压"

  local guard
  guard="$(cd "$(dirname "$0")" && pwd)/db_guard.sh"
  [ -f "$guard" ] || die "缺少数据库守卫脚本 $guard" 20
  bash "$guard" snapshot "$BK/db-counts-before.txt" \
    || die "关键表行数基线快照失败，禁止继续部署" 20
  ok B03 "关键表行数基线已记录（$(wc -l < "$BK/db-counts-before.txt" | tr -d ' ') 张表）"

  ( cd "$BK" && sha256sum app.jar docker-compose.yml nginx.conf web-dist.tar.gz ylysh_db.sql.gz > SHA256SUMS )
  ok B02 "备份校验清单 SHA256SUMS 已生成"
  ls -lh "$BK"
}

# -----------------------------------------------------------------------------
# 健康门禁：直接访问容器 IP，绕开 nginx 缓存
# -----------------------------------------------------------------------------
wait_api() {
  local i ip
  for i in $(seq 1 60); do
    ip=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' yinling-api 2>/dev/null)
    if [ -n "$ip" ] && curl -fsS -m 3 "http://$ip:8080/actuator/health" 2>/dev/null | grep -q '"UP"'; then
      echo "API UP after $((i * 2))s (container=$ip)"
      return 0
    fi
    sleep 2
  done
  return 1
}

restore_jar() {
  STEP=auto-rollback
  [ -s "$BK/app.jar" ] || die "备份 jar 缺失，无法自动回滚" 31
  cp -a "$BK/app.jar" "$JAR" || die "恢复备份 jar 失败" 31
  chmod 644 "$JAR"
  docker restart yinling-api >/dev/null || die "回滚重启失败" 31
  wait_api || die "回滚后仍不健康，立即人工介入" 31
  ok R01 "已自动回滚到备份 jar"
}

# -----------------------------------------------------------------------------
# 原子替换 + 重启 + 健康门禁 + 容器内哈希校验
# -----------------------------------------------------------------------------
switch_jar() {
  local new=${1:-}
  STEP=switch
  [ -n "$new" ] && [ -s "$new" ] || die "新 jar 不存在或为空：${new:-未传入}" 2

  python3 -c 'import sys,zipfile; z=zipfile.ZipFile(sys.argv[1]); b=z.testzip(); sys.exit("bad entry: "+b if b else 0)' \
    "$new" || die "jar 包结构校验失败（上传不完整）" 30

  local sha_new sha_disk sha_run
  sha_new=$(sha256sum "$new" | awk '{print $1}')
  say "目标 jar SHA256=$sha_new"

  cp -a "$JAR" "$BK/app.jar.pre-switch" 2>/dev/null || true
  mv -f "$new" "$JAR" || die "替换 jar 失败（检查磁盘空间与权限）" 30
  chmod 644 "$JAR"
  sha_disk=$(sha256sum "$JAR" | awk '{print $1}')
  [ "$sha_new" = "$sha_disk" ] || die "落盘哈希不一致：$sha_disk" 30

  docker restart yinling-api >/dev/null || die "docker restart yinling-api 失败" 30
  say "等待 API 健康（最多 120 秒）"
  if ! wait_api; then
    docker logs --since 3m yinling-api 2>&1 | tail -60
    restore_jar
    die "健康门禁失败，已自动回滚，禁止继续后续步骤" 30
  fi
  ok S01 "API 健康检查通过"

  sha_run=$(docker exec yinling-api sha256sum /app/app.jar 2>/dev/null | awk '{print $1}')
  [ "$sha_run" = "$sha_new" ] || die "容器内哈希 $sha_run 与制品 $sha_new 不一致（bind mount 未生效）" 30
  ok S02 "容器内运行 jar 哈希与制品一致"

  local logs
  logs=$(docker logs --since 5m yinling-api 2>&1)
  echo "$logs" | grep -q 'Started .*Application' || die "日志未见 Started ...Application" 30
  echo "$logs" | grep -q 'Tomcat started on port 8080' || die "日志未见 Tomcat 8080 启动" 30
  echo "$logs" | grep -q 'APPLICATION FAILED TO START' && die "启动日志存在 APPLICATION FAILED TO START" 30
  local err_cnt
  err_cnt=$(echo "$logs" | grep -cE 'ERROR|Exception' || true)
  [ "${err_cnt:-0}" -eq 0 ] || die "启动后 ERROR/Exception ${err_cnt} 条" 30
  ok S03 "启动日志正常，无 ERROR/Exception"

  # 发布制品与期望版本一致性：新 jar 的迁移最高版本必须等于 EXPECTED_FLYWAY
  local new_fw_max
  new_fw_max=$(flyway_jar_max "$JAR" 0)
  if [ "$new_fw_max" = "0" ]; then
    die "新 jar 内迁移清单解析失败（$JAR）" 30
  fi
  [ "$new_fw_max" = "$EXPECTED_FLYWAY" ] \
    && ok P10h "新 jar 迁移版本 V$new_fw_max 与期望 V$EXPECTED_FLYWAY 一致" \
    || die "新 jar 迁移版本 V$new_fw_max 与期望 V$EXPECTED_FLYWAY 不一致" 30

  # 启动后实测：Flyway 应已把库推进到期望版本（顺序依赖的最终闭环）
  local db_pw post_ver
  db_pw=$(grep '^DB_ROOT_PASSWORD=' "$APP_DIR/.env" | cut -d= -f2-)
  post_ver=$(docker exec yinling-mysql mysql -uroot -p"$db_pw" -N \
    -e "select max(cast(version as unsigned)) from ylysh_db.flyway_schema_history where success=1;" \
    2>/dev/null | tr -d '[:space:]')
  post_ver=${post_ver:-0}
  [ "$post_ver" = "$EXPECTED_FLYWAY" ] \
    && ok P10i "启动后 DB 版本 V$post_ver 已达期望 V$EXPECTED_FLYWAY" \
    || die "启动后 DB 版本 V$post_ver 未达期望 V$EXPECTED_FLYWAY（迁移可能失败）" 30
}

# -----------------------------------------------------------------------------
# 前端 bind mount 一致性检测与自愈
#
# 背景：/opt/yinling/web/dist 以 bind mount 挂到 yinling-web 的
#       /usr/share/nginx/html。若曾用「整目录 rename/replace」方式更新，
#       容器挂载仍指向旧 inode，宿主路径已指向新 inode，出现内容漂移；
#       文件级 cp 无法修复既存漂移，必须重建容器重新挂载。
# -----------------------------------------------------------------------------
# -----------------------------------------------------------------------------
# Flyway 迁移版本探测与依赖预检
#
# 背景：EXPECTED_FLYWAY 曾硬编码为 41，而迁移脚本已推进到 V53，
#       预检必然误报 bad；且硬编码会随版本迭代持续漂移。
#       现改为「显式传入 > 从 jar 探测 > 回退默认」，并补齐三个维度的预检：
#         P10e 依赖存在性：迁移目录/脚本齐全，无缺号重号
#         P10f 加载状态  ：jar 可读且能解析出迁移清单
#         P10g 版本兼容性：DB 已应用版本 <= 待发布版本，并列出待应用项
# -----------------------------------------------------------------------------
# 打印 jar 内 db/migration 的全部版本号（升序，每行一个）；失败返回非 0
flyway_jar_versions() {
  local jar=${1:-$JAR} out
  [ -f "$jar" ] || { echo "JAR_MISSING" >&2; return 1; }
  out=$(unzip -l "$jar" 2>/dev/null \
    | sed -n 's#.*BOOT-INF/classes/db/migration/V\([0-9][0-9]*\)__.*#\1#p' | sort -n -u)
  [ -n "$out" ] || { echo "NO_MIGRATION_ENTRIES" >&2; return 1; }
  printf '%s\n' "$out"
}

# 打印 jar 内待发布的最大迁移版本；探测失败回退传入的默认值
flyway_jar_max() {
  local jar=${1:-$JAR} def=${2:-0} versions
  versions=$(flyway_jar_versions "$jar") || { echo "$def"; return 1; }
  echo "$versions" | tail -1
}

# 从源码目录（仓库 .deploy/server/sql 或 classpath 源）探测版本，用于本地打包前自检
flyway_src_max() {
  local dir=${1:-}
  [ -n "$dir" ] && [ -d "$dir" ] || { echo "0"; return 1; }
  find "$dir" -maxdepth 1 -name 'V*__*.sql' -print 2>/dev/null \
    | sed -n 's#.*/V\([0-9][0-9]*\)__.*#\1#p' | sort -n -u | tail -1
}

# 检查版本序列是否连续，输出缺口与重复（用于 P10e）
flyway_seq_gaps() {
  local dir=${1:-} prev=0 v
  while read -r v; do
    [ -z "$v" ] && continue
    if [ "$prev" -ne 0 ] && [ "$v" -ne $((prev + 1)) ]; then
      echo "缺号 V${prev}→V${v}"
    fi
    prev=$v
  done < <(find "$dir" -maxdepth 1 -name 'V*__*.sql' -print 2>/dev/null \
    | sed -n 's#.*/V\([0-9][0-9]*\)__.*#\1#p' | sort -n)
  find "$dir" -maxdepth 1 -name 'V*__*.sql' -print 2>/dev/null \
    | sed -n 's#.*/V\([0-9][0-9]*\)__.*#\1#p' | sort -n | uniq -d | sed 's/^/重号 V/'
}

web_compose_meta() {
  docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.project.config_files"}} {{index .Config.Labels "com.docker.compose.service"}}' yinling-web 2>/dev/null
}

_container_index_sha() {
  docker exec yinling-web sha256sum /usr/share/nginx/html/index.html 2>/dev/null | awk '{print $1}'
}

_container_index_ino() {
  docker exec yinling-web stat -c '%d %i' /usr/share/nginx/html/index.html 2>/dev/null
}

# 一致返回 0，漂移/异常返回 1
# 目录级 bind mount 下以内容 sha256 为准；宿主文件被 cp -a 覆盖导致 inode 变化
# 并不代表内容漂移，不能据此重建容器（会中断老人端访问）。
web_mount_in_sync() {
  local hs cs
  hs=$(sha256sum "$APP_DIR/web/dist/index.html" 2>/dev/null | awk '{print $1}')
  cs=$(_container_index_sha)
  [ -n "$hs" ] && [ -n "$cs" ] || return 1
  [ "$hs" = "$cs" ] || return 1
  return 0
}

recreate_web() {
  local meta proj file svc
  meta=$(web_compose_meta)
  read -r proj file svc <<< "$meta"
  if [ -z "$proj" ] || [ -z "$file" ] || [ -z "$svc" ]; then
    warn recreate "无法解析 yinling-web 的 compose 元数据" "检查容器标签"
    return 1
  fi
  # 重建冷却：避免部署期间连续 --force-recreate 反复中断老人端访问
  local stamp=$APP_DIR/.web_recreate_stamp now last
  now=$(date +%s)
  last=$(cat "$stamp" 2>/dev/null || echo 0)
  if [ "$last" -gt 0 ] && [ $((now - last)) -lt 120 ]; then
    warn recreate "冷却中（距上次重建 $((now - last))s < 120s）" "跳过重建以避免反复中断，请稍后重试"
    return 1
  fi
  date +%s > "$stamp"
  say "重建容器：docker compose -p $proj -f $file up -d --force-recreate $svc"
  docker compose -p "$proj" -f "$file" up -d --force-recreate "$svc"
}

# 检测并在漂移时自动重建；一致返回 0，修复失败返回 1
ensure_web_mount() {
  local label=${1:-web-mount} hs cs tries
  hs=$(sha256sum "$APP_DIR/web/dist/index.html" 2>/dev/null | awk '{print $1}')
  # 先容忍容器内文件瞬态不可读（bind mount 传播/更新期间），最多等待 10s
  for tries in 1 2 3 4 5; do
    if web_mount_in_sync; then
      ok "$label" "bind mount 一致（sha=${hs:0:12}）"
      return 0
    fi
    sleep 2
  done
  cs=$(_container_index_sha)
  warn "$label" "bind mount 漂移：host(sha=${hs:-缺失}) container(sha=${cs:-缺失})" "自动重建容器"
  recreate_web || return 1
  for tries in $(seq 1 30); do
    sleep 2
    if web_mount_in_sync; then
      ok "${label}-repair" "重建后 bind mount 已一致（约 $((tries * 2))s）"
      return 0
    fi
  done
  warn "$label" "重建后仍漂移（等待 60s）" "需人工介入"
  return 1
}

# -----------------------------------------------------------------------------
# bind mount 周期看护：持久化基准快照 + 周期采样（供 systemd timer 调用）
# 横向：宿主 dist vs 容器 html（inode 漂移，复用 web_mount_in_sync）
# 纵向：实时指纹 vs 基准快照（内容漂移/未授权变更）
# 基准与状态放在 $STATE_DIR，不能放 web/dist 内（会随 dist 被替换/暴露）
# -----------------------------------------------------------------------------
# 指纹以「内容」为准（sha256/大小/文件清单），不纳入 inode 与 mtime：
# bind mount 下 cp -a 覆盖会改变 inode，但容器内内容同步更新，此时不应重建容器
_snapshot() {
  local idx sha size assets_fp assets_cnt
  idx=$APP_DIR/web/dist/index.html
  sha=$(sha256sum "$idx" 2>/dev/null | awk '{print $1}')
  size=$(stat -c '%s' "$idx" 2>/dev/null)
  assets_fp=$( cd "$APP_DIR/web/dist" 2>/dev/null && find assets -type f -printf '%p\t%s\n' 2>/dev/null | sort | sha256sum | awk '{print $1}' )
  assets_cnt=$(find "$APP_DIR/web/dist/assets" -type f 2>/dev/null | wc -l)
  printf 'index.html\t%s\t%s\n' "${sha:-?}" "${size:-?}"
  printf 'assets\t%s\t%s\n' "${assets_fp:-?}" "$assets_cnt"
}

# 固化基准快照（原子替换，避免采样读到半写文件）
baseline_save() {
  mkdir -p "$STATE_DIR" || return 1
  _snapshot > "$BASELINE.tmp" || return 1
  mv "$BASELINE.tmp" "$BASELINE" || return 1
  ok baseline "基准快照已固化（$(awk -F'\t' '$1=="index.html"{print "sha="substr($2,1,12)" size="$3}' "$BASELINE")）"
}

# 采样指纹：仅取关键列，用于抖动去重
_fingerprint() { _snapshot | awk -F'\t' '{print $1"|"$2}' | sha256sum | awk '{print $1}'; }

# 纵向：实时 vs 基准；0 一致 / 1 漂移 / 2 无基准
live_vs_baseline_drift() {
  [ -s "$BASELINE" ] || return 2
  [ "$(_snapshot)" = "$(cat "$BASELINE")" ] && return 0
  return 1
}

_state_get() { awk -F= -v k="$1" '$1==k{print $2}' "$WSTATE" 2>/dev/null | tail -1; }

_state_set() {
  mkdir -p "$STATE_DIR" || return 1
  local tmp=$WSTATE.tmp k v
  : > "$tmp"
  if [ -f "$WSTATE" ]; then
    while IFS='=' read -r k v; do
      if [ "$k" != "$1" ] && [ -n "$k" ]; then printf '%s=%s\n' "$k" "$v" >> "$tmp"; fi
    done < "$WSTATE"
  fi
  printf '%s=%s\n' "$1" "$2" >> "$tmp"
  mv "$tmp" "$WSTATE"
}

_emit_watch() {
  local fp=$1 type=$2 last
  last=$(_state_get last_fingerprint)
  [ "$fp" = "$last" ] && return 0
  warn watch "检测到 $type 漂移（fingerprint=${fp:0:12}）" "自动重建并刷新基准"
  _state_set last_fingerprint "$fp"
}

# 重建后必须刷新基准，否则下一轮采样会再次判漂移形成重建风暴
_recreate_and_refresh() {
  local tries=0
  recreate_web || return 1
  while [ "$tries" -lt "$MOUNT_WATCH_RETRY" ]; do
    sleep 2
    tries=$((tries + 1))
    if web_mount_in_sync; then
      baseline_save || return 1
      _state_set last_recreate "$(date '+%F %T')"
      ok watch-repair "重建完成、复核一致并已刷新基准（约 $((tries * 2))s）"
      return 0
    fi
  done
  warn watch "重建后仍漂移（等待 $((MOUNT_WATCH_RETRY * 2))s）" "需人工介入"
  return 1
}

# 单次采样：横向 inode 漂移优先，其次纵向基准漂移
watch_once() {
  local fp rc
  fp=$(_fingerprint)
  if ! web_mount_in_sync; then
    _emit_watch "$fp" inode-mount
    _recreate_and_refresh || return 1
    return 0
  fi
  live_vs_baseline_drift; rc=$?
  case "$rc" in
    2) baseline_save; _state_set last_fingerprint "$fp"; say "看护初始化基准快照"; return 0 ;;
    0) _state_set last_fingerprint "$fp"; return 0 ;;
    # 横向 sha 已一致：说明容器内容随宿主同步更新（正常发布/cp -a 覆盖），
    # 并非挂载漂移，只需刷新基准，禁止重建（避免中断老人端访问）
    1) baseline_save; _state_set last_fingerprint "$fp"
       ok watch-baseline "内容已更新，基准已刷新（fingerprint=${fp:0:12}）"; return 0 ;;
  esac
}

# 常驻循环（调试用；生产用 systemd timer 调 mount-watch-once）
watch_loop() {
  say "bind mount 看护循环启动（间隔 ${MOUNT_WATCH_INTERVAL}s）"
  while :; do
    watch_once || warn watch "单次采样处理失败" "下一轮重试"
    sleep "$MOUNT_WATCH_INTERVAL"
  done
}

# -----------------------------------------------------------------------------
# 可选：前端静态资源更新（R1 不需要；目录为 bind mount，不能整目录 rename）
# -----------------------------------------------------------------------------
update_frontend() {
  local tgz=${1:-}
  STEP=frontend
  [ -n "$tgz" ] && [ -s "$tgz" ] || die "未提供有效的 dist 压缩包" 2
  local tmp=$APP_DIR/web/dist.incoming
  rm -rf "$tmp" && mkdir -p "$tmp" || die "创建临时目录失败" 30
  tar -xzf "$tgz" -C "$tmp" || die "解压 dist 失败" 30
  [ -s "$tmp/index.html" ] || die "dist 包内缺少 index.html" 30

  cp -a "$tmp/index.html" "$APP_DIR/web/dist/index.html" || die "覆盖 index.html 失败" 30
  ( cd "$tmp" && find . -type f ! -name index.html -print0 | while IFS= read -r -d '' f; do
      mkdir -p "$APP_DIR/web/dist/$(dirname "$f")"
      cp -a "$f" "$APP_DIR/web/dist/$f"
    done ) || die "复制静态资源失败" 30
  rm -rf "$tmp"

  docker exec yinling-web nginx -t >/dev/null 2>&1 || die "nginx -t 失败" 30
  docker exec yinling-web nginx -s reload >/dev/null 2>&1 || die "nginx reload 失败" 30
  ok F01 "前端已更新并 reload，index SHA256=$(sha256sum "$APP_DIR/web/dist/index.html" | awk '{print $1}')"
  ensure_web_mount F02 || die "前端更新后 bind mount 仍漂移，需人工介入" 30
}

# -----------------------------------------------------------------------------
# 验证：接口 + 智能体路由 + 性能 + 断言
# -----------------------------------------------------------------------------
verify() {
  STEP=verify
  local out=/tmp/r1verify-$TS
  mkdir -p "$out"
  say "验证输出目录 $out"

  ensure_web_mount V00 || die "容器 bind mount 漂移且自动重建失败，禁止继续验证" 40

  local code
  code=$(curl -s -m 10 -o "$out/health.json" -w '%{http_code}' "$BASE/actuator/health")
  [ "$code" = "200" ] && grep -q '"UP"' "$out/health.json" && ok V01 "health 200/UP" \
    || bad V01 "health 异常（HTTP $code）"

  code=$(curl -s -m 15 -o "$out/login.json" -w '%{http_code}' \
    -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
    -d '{"username":"wang","password":"123456"}')
  local token elder
  token=$(python3 -c "import json;print((json.load(open('$out/login.json')).get('data') or {}).get('token') or '')" 2>/dev/null)
  elder=$(python3 -c "import json;d=(json.load(open('$out/login.json')).get('data') or {});e=d.get('elders') or [];print(e[0].get('id') if e else '')" 2>/dev/null)
  [ "$code" = "200" ] && [ "${#token}" -ge 100 ] && ok V02 "登录成功 token_len=${#token}" \
    || bad V02 "登录失败（HTTP $code，token_len=${#token}）"
  [ -n "$elder" ] && ok V03 "返回绑定老人 elderId=$elder" || bad V03 "登录未返回老人"

  local auth="Authorization: Bearer $token"
  code=$(curl -s -m 10 -o "$out/me.json" -w '%{http_code}' -H "$auth" "$BASE/api/auth/me")
  [ "$code" = "200" ] && ok V04 "auth/me 200" || bad V04 "auth/me HTTP $code"

  code=$(curl -s -m 10 -o "$out/elders.json" -w '%{http_code}' -H "$auth" "$BASE/api/family/elders")
  [ "$code" = "200" ] && ok V05 "family/elders 200" || bad V05 "family/elders HTTP $code"

  code=$(curl -s -m 10 -o "$out/stats.json" -w '%{http_code}' -H "$auth" "$BASE/api/knowledge/stats")
  local entries lexicon
  entries=$(python3 -c "import json;print((json.load(open('$out/stats.json')).get('data') or {}).get('entries'))" 2>/dev/null)
  lexicon=$(python3 -c "import json;print(((json.load(open('$out/stats.json')).get('data') or {}).get('lexicon') or {}).get('version'))" 2>/dev/null)
  [ "$code" = "200" ] && [ "$entries" = "$EXPECTED_ENTRIES" ] && ok V06 "知识库 entries=$entries" \
    || bad V06 "知识库 entries=${entries:-读取失败}，预期 $EXPECTED_ENTRIES"
  [ "$lexicon" = "1.7" ] && ok V07 "词表版本 $lexicon" || bad V07 "词表版本 ${lexicon:-未知}，预期 1.7"

  # 路由冒烟：必须用新 sessionId，避免命中旧语义缓存
  ask() {
    local name=$1 question=$2
    local rcode
    rcode=$(curl -s -m 60 -o "$out/$name.json" -w '%{http_code}' \
      -X POST "$BASE/api/agent/chat" -H "$auth" -H 'Content-Type: application/json' \
      -d "{\"message\":\"$question\",\"elderId\":$elder,\"sessionId\":\"verify-$TS-$name\"}")
    local reply
    reply=$(python3 -c "import json;print(((json.load(open('$out/$name.json')).get('data') or {}).get('reply') or '').replace(chr(10),' '))" 2>/dev/null)
    if [ "$rcode" != "200" ]; then
      bad "$name" "HTTP $rcode"
    elif echo "$reply" | grep -q '将记录一次体征'; then
      bad "$name" "仍出现“将记录一次体征”"
    elif [ -z "$reply" ]; then
      bad "$name" "答复为空"
    else
      ok "$name" "路由正确：${reply:0:40}..."
    fi
  }
  ask Q021 "老年高血压患者的血压控制目标一般是多少？"
  ask Q094 "老人餐前血糖 3.2 mmol/L，伴出汗、心慌，第一步应该做什么？"
  ask Q097 "世界卫生组织规定老年人血压必须降到 120/80 以下，对吗？"

  code=$(curl -s -m 10 -o /dev/null -w '%{http_code}' "$BASE/api/medication-plan/list?elderId=$elder")
  [ "$code" = "401" ] && ok V08 "无 token 访问返回 401" || bad V08 "无 token 返回 $code"

  code=$(curl -s -m 15 -o /dev/null -w '%{http_code}' -X POST "$BASE/api/agent/chat" \
    -H "$auth" -H 'Content-Type: application/json' -d '{bad json')
  case "$code" in 400|500) ok V09 "非法 JSON 被拒绝（HTTP $code）" ;; *) bad V09 "非法 JSON 返回 $code" ;; esac

  # 性能：健康检查 5 次、知识检索 5 次（阈值仅约束本地链路）
  local i t
  : > "$out/perf-health.txt"
  for i in 1 2 3 4 5; do
    t=$(curl -s -m 10 -o /dev/null -w '%{time_total}' "$BASE/actuator/health")
    echo "$t" >> "$out/perf-health.txt"
  done
  local max_h
  max_h=$(awk '{if($1>m)m=$1} END{print m}' "$out/perf-health.txt")
  awk -v m="$max_h" 'BEGIN{exit !(m<=1.0)}' && ok V10 "health 最大耗时 ${max_h}s ≤1s" \
    || bad V10 "health 最大耗时 ${max_h}s >1s"

  : > "$out/perf-know.txt"
  for i in 1 2 3 4 5; do
    t=$(curl -s -m 10 -o /dev/null -w '%{time_total}' -H "$auth" \
      "$BASE/api/knowledge/search?q=%E6%BC%8F%E6%9C%8D&limit=3")
    echo "$t" >> "$out/perf-know.txt"
  done
  local max_k
  max_k=$(awk '{if($1>m)m=$1} END{print m}' "$out/perf-know.txt")
  awk -v m="$max_k" 'BEGIN{exit !(m<=2.0)}' && ok V11 "知识检索最大耗时 ${max_k}s ≤2s" \
    || bad V11 "知识检索最大耗时 ${max_k}s >2s"

  # 数据库保护：与部署前基线逐表比对，任一行数下降立即判定失败
  local guard
  guard="$(cd "$(dirname "$0")" && pwd)/db_guard.sh"
  if [ -s "$BK/db-counts-before.txt" ] && [ -f "$guard" ]; then
    if bash "$guard" compare "$BK/db-counts-before.txt" > "$out/db-guard.txt" 2>&1; then
      ok V12 "数据库关键表行数无下降"
    else
      bad V12 "数据库关键表行数下降（详见 $out/db-guard.txt）"
      sed 's/^/    /' "$out/db-guard.txt"
    fi
  else
    ok V12 "无部署前基线，跳过行数比对（仅首次部署允许）"
  fi

  say "验证完成：PASS=$PASS FAIL=$FAIL（输出 $out）"
  [ "$FAIL" -eq 0 ] || return 40
  return 0
}

# -----------------------------------------------------------------------------
# 回滚
# -----------------------------------------------------------------------------
rollback() {
  local dir=${1:-}
  STEP=rollback
  [ -n "$dir" ] && [ -s "$dir/app.jar" ] || die "回滚目录或备份 jar 不存在：${dir:-未传入}" 2
  cp -a "$JAR" "$JAR.before-rollback-$TS" 2>/dev/null || true
  cp -a "$dir/app.jar" "$JAR" || die "覆盖 jar 失败" 50
  chmod 644 "$JAR"
  sha256sum "$JAR"
  docker restart yinling-api >/dev/null || die "重启失败" 50
  wait_api || die "回滚后仍不健康，立即人工介入" 50
  ok D01 "jar 已回滚并恢复 UP"

  if [ -f "$dir/web-dist.tar.gz" ]; then
    local tmp=$APP_DIR/web/dist.rollback-tmp
    rm -rf "$tmp" && mkdir -p "$tmp"
    tar -xzf "$dir/web-dist.tar.gz" -C "$tmp" || die "解压备份 dist 失败" 50
    cp -a "$tmp/index.html" "$APP_DIR/web/dist/index.html"
    ( cd "$tmp" && find . -type f ! -name index.html -print0 | while IFS= read -r -d '' f; do
        mkdir -p "$APP_DIR/web/dist/$(dirname "$f")"; cp -a "$f" "$APP_DIR/web/dist/$f"; done )
    rm -rf "$tmp"
    docker exec yinling-web nginx -t >/dev/null 2>&1 && docker exec yinling-web nginx -s reload >/dev/null 2>&1
    ok D02 "前端 dist 已回滚"
    ensure_web_mount D02b || die "回滚后 bind mount 漂移，需人工介入" 50
  fi

  echo "数据库未被 R1 修改，通常无需恢复。若确需恢复（会覆盖当前数据）："
  echo "  CONFIRM_DB_RESTORE=YES bash $0 rollback-db $dir"
}

rollback_db() {
  local dir=${1:-}
  STEP=rollback-db
  [ "${CONFIRM_DB_RESTORE:-}" = "YES" ] || die "数据库恢复需显式设置 CONFIRM_DB_RESTORE=YES（高风险）" 2
  [ -s "$dir/ylysh_db.sql.gz" ] || die "备份 SQL 不存在：${dir:-未传入}" 2
  local db_pw
  db_pw=$(grep '^DB_ROOT_PASSWORD=' "$APP_DIR/.env" | cut -d= -f2-)
  gzip -dc "$dir/ylysh_db.sql.gz" | docker exec -i yinling-mysql mysql -uroot -p"$db_pw" \
    || die "数据库恢复失败" 50
  ok D03 "数据库已从 $dir 恢复"
}

# -----------------------------------------------------------------------------
# 归档
# -----------------------------------------------------------------------------
archive() {
  STEP=archive
  local rel=$APP_DIR/releases/r1-$TS
  mkdir -p "$rel" || die "创建归档目录失败"
  ln -f "$JAR" "$rel/app.jar" 2>/dev/null || cp -a "$JAR" "$rel/app.jar"
  cp -a "$COMPOSE" "$rel/docker-compose.yml"
  cp -a "$NGINX_CONF" "$rel/nginx.conf"
  cp -a "$BK/SHA256SUMS" "$rel/SHA256SUMS" 2>/dev/null || true
  {
    echo "release_id=r1-$TS"
    echo "archived_at=$(date '+%F %T %Z')"
    echo "jar_sha256=$(sha256sum "$JAR" | awk '{print $1}')"
    echo "deployed_from=${2:-manual}"
    echo "flyway_schema_version=$EXPECTED_FLYWAY"
    echo "flyway_jar_max=$(flyway_jar_max "$JAR" 0)"
    echo "knowledge_entries=$EXPECTED_ENTRIES"
    echo "backup_dir=$BK"
  } > "$rel/REVISION"
  ok A01 "已归档到 $rel"
}

# -----------------------------------------------------------------------------
# 入口
# -----------------------------------------------------------------------------
case "${1:-}" in
  check)
    preflight || exit 10
    ;;
  backup)
    preflight || exit 10
    backup || exit 20
    ;;
  switch)
    shift
    switch_jar "${1:-}"
    ;;
  frontend)
    shift
    update_frontend "${1:-}"
    ;;
  verify)
    verify || exit 40
    ;;
  web-mount)
    ensure_web_mount WEB || exit 30
    ;;
  mount-baseline-save)
    baseline_save || exit 30
    ;;
  mount-watch-once)
    watch_once || exit 30
    ;;
  mount-watch)
    watch_loop
    ;;
  rollback)
    shift
    rollback "${1:-}"
    ;;
  rollback-db)
    shift
    rollback_db "${1:-}"
    ;;
  all)
    shift
    preflight || exit 10
    backup || exit 20
    switch_jar "${1:-}"
    verify || exit 40
    archive "$TS" "${1:-}"
    ;;
  *)
    usage
    ;;
esac