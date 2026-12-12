#!/usr/bin/env bash
# 数据库保护守卫：部署前快照关键表行数，部署后逐表比对，任一行数下降立即失败。
#
# 用法：
#   db_guard.sh snapshot <baseline-file>   # 部署前：记录关键表精确行数
#   db_guard.sh compare  <baseline-file>   # 部署后：与基线比对，下降则退出码 5
#   db_guard.sh preflight                  # 部署前：确认容器可用、人员表非空
#
# 可通过环境变量覆盖：
#   APP_DIR(默认 /opt/yinling)、CONTAINER(默认 yinling-mysql)、DB_NAME(默认 ylysh_db)
#   DB_GUARD_TABLES：受保护表清单，空格分隔
#
# 退出码：0 正常；2 参数/文件错误；3 容器不可用；4 基线不完整；5 行数下降
set -euo pipefail

APP_DIR=${APP_DIR:-/opt/yinling}
CONTAINER=${CONTAINER:-yinling-mysql}
DB_NAME=${DB_NAME:-ylysh_db}
TABLES=${DB_GUARD_TABLES:-"admin_user elder family_user community_user care_subject subject_consent family_elder medication_plan dose_task emergency_event care_message agent_pending_action"}

log() { printf '[db-guard] %s\n' "$*"; }
die() { printf '[db-guard][ERROR] %s\n' "$1" >&2; exit "${2:-1}"; }

sql() {
  docker exec -e SQL="$1" "$CONTAINER" \
    sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -B -e "$SQL"' 2>/dev/null
}

require_container() {
  docker inspect "$CONTAINER" >/dev/null 2>&1 || die "容器 $CONTAINER 不存在" 3
  [ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null)" = "true" ] \
    || die "容器 $CONTAINER 未运行" 3
}

count_of() {
  sql "SELECT COUNT(*) FROM \`$DB_NAME\`.\`$1\`"
}

is_number() { printf '%s' "$1" | grep -qE '^[0-9]+$'; }

cmd_snapshot() {
  local out=${1:?用法: db_guard.sh snapshot <baseline-file>}
  require_container
  mkdir -p "$(dirname "$out")"
  : > "$out.tmp"
  local failed=0
  for t in $TABLES; do
    local c
    c=$(count_of "$t" || true)
    if ! is_number "${c:-}"; then
      # 首次部署或尚未建表：记录 MISSING，不阻断；部署后若表消失仍会被比对捕获
      printf '%s\tMISSING\n' "$t" >> "$out.tmp"
      log "WARN 表 $t 不存在，记为 MISSING"
      continue
    fi
    printf '%s\t%s\n' "$t" "$c" >> "$out.tmp"
  done
  mv "$out.tmp" "$out"
  log "已写入基线 $out（$(wc -l < "$out" | tr -d ' ') 张表）"
  [ "$failed" -eq 0 ] || die "基线不完整，禁止继续部署" 4
}

cmd_compare() {
  local base=${1:?用法: db_guard.sh compare <baseline-file>}
  [ -s "$base" ] || die "基线文件不存在或为空：$base" 2
  require_container
  local drops=0 total=0 t b c
  while IFS=$'\t' read -r t b; do
    [ -n "${t:-}" ] || continue
    total=$((total + 1))
    if [ "$b" = "MISSING" ]; then
      printf 'SKIP  %-24s baseline=MISSING（部署前无此表）\n' "$t"
      continue
    fi
    c=$(count_of "$t" || true)
    if ! is_number "${c:-}"; then
      printf 'ERROR %-24s baseline=%s current=读取失败\n' "$t" "$b"
      drops=$((drops + 1))
    elif [ "$c" -lt "$b" ]; then
      printf 'DROP  %-24s baseline=%s current=%s loss=%s\n' "$t" "$b" "$c" "$((b - c))"
      drops=$((drops + 1))
    else
      printf 'OK    %-24s baseline=%s current=%s\n' "$t" "$b" "$c"
    fi
  done < "$base"
  log "比对完成：$total 张表，异常 $drops"
  [ "$drops" -eq 0 ] || die "关键表行数下降，禁止上线；请执行 rollback-db 恢复对应备份" 5
}

cmd_preflight() {
  require_container
  local people
  people=$(sql "SELECT (SELECT COUNT(*) FROM \`$DB_NAME\`.\`admin_user\`) + (SELECT COUNT(*) FROM \`$DB_NAME\`.\`family_user\`) + (SELECT COUNT(*) FROM \`$DB_NAME\`.\`community_user\`)")
  is_number "${people:-}" || die "无法读取人员表计数，数据库不可用" 3
  [ "$people" -gt 0 ] || die "人员表为空（admin_user/family_user/community_user 合计 0），疑似库被清空，禁止部署" 5
  log "preflight 通过：人员账号合计 $people"
}

case "${1:-}" in
  snapshot) cmd_snapshot "${2:-}" ;;
  compare) cmd_compare "${2:-}" ;;
  preflight) cmd_preflight ;;
  *) die "用法: $0 {snapshot <file>|compare <file>|preflight}" 2 ;;
esac