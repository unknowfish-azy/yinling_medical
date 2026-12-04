#!/usr/bin/env bash
# EDA 任务运行时自检：证明"创建→排队→执行→查询/取消"是真的异步闭环。
#
# 用法：
#   bash scripts/eda-smoke.sh
#   BASE=http://host:8080 DEMO_USER=wang DEMO_PASS=123456 bash scripts/eda-smoke.sh
#
# 不依赖 jq，字段提取用 python3；没有 python3 时只做粗匹配。

set -u
BASE="${BASE:-http://localhost:8080}"
DEMO_USER="${DEMO_USER:-wang}"
DEMO_PASS="${DEMO_PASS:-123456}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASS="${ADMIN_PASS:-123456}"
POLL_SECONDS="${POLL_SECONDS:-20}"

pass=0
fail=0

say() { printf '\n\033[1m%s\033[0m\n' "$*"; }
ok() { pass=$((pass + 1)); printf '  \033[32mPASS\033[0m %s\n' "$*"; }
ng() { fail=$((fail + 1)); printf '  \033[31mFAIL\033[0m %s\n' "$*"; }

json_field() {
  python3 - "$1" "$2" <<'PY' 2>/dev/null
import json, sys
data = json.loads(sys.argv[1])
for key in sys.argv[2].split('.'):
    if isinstance(data, list):
        data = data[int(key)]
    elif isinstance(data, dict):
        data = data.get(key)
    else:
        data = None
        break
print('' if data is None else data)
PY
}

post() { curl -s -X POST "$BASE$1" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d "$2"; }
get() { curl -s "$BASE$1" -H "Authorization: Bearer $TOKEN"; }

say "1. 登录家属账号"
LOGIN=$(curl -s -X POST "$BASE/api/auth/login" -H "Content-Type: application/json" \
  -d "{\"username\":\"$DEMO_USER\",\"password\":\"$DEMO_PASS\"}")
TOKEN=$(json_field "$LOGIN" data.token)
if [ -n "$TOKEN" ]; then ok "已获取令牌（长度 ${#TOKEN}）"; else
  ng "登录失败：$(echo "$LOGIN" | head -c 200)"; echo; exit 1
fi

say "2. 健康与就绪探针"
HZ=$(curl -s "$BASE/healthz")
READY=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/readyz")
[ "$(json_field "$HZ" status)" = "UP" ] && ok "/healthz 返回 UP" || ng "/healthz 异常：$(echo "$HZ" | head -c 160)"
[ "$READY" = "200" ] && ok "/readyz 返回 200" || ng "/readyz 返回 $READY（数据库或迁移未就绪）"

say "3. 创建任务"
KEY="smoke-$(date +%s)-$$"
CREATED=$(post "/api/eda/tasks" "{\"question\":\"她最近 14 天漏服了几次\",\"idempotencyKey\":\"$KEY\"}")
TASK_NO=$(json_field "$CREATED" data.taskNo)
if [ -z "$TASK_NO" ]; then
  ng "创建失败：$(echo "$CREATED" | head -c 300)"; echo; exit 1
fi
ok "任务已创建：$TASK_NO（状态 $(json_field "$CREATED" data.status)）"

say "4. 幂等：同 key 重复提交不产生第二条"
AGAIN=$(post "/api/eda/tasks" "{\"question\":\"她最近 14 天漏服了几次\",\"idempotencyKey\":\"$KEY\"}")
[ "$(json_field "$AGAIN" data.taskNo)" = "$TASK_NO" ] && ok "返回同一任务号" \
  || ng "产生了新任务：$(json_field "$AGAIN" data.taskNo)"

say "5. 轮询到终态（最多 ${POLL_SECONDS}s）"
STATUS=""
for _ in $(seq 1 "$POLL_SECONDS"); do
  DETAIL=$(get "/api/eda/tasks/$TASK_NO")
  STATUS=$(json_field "$DETAIL" data.status)
  case "$STATUS" in
    SUCCEEDED|FAILED|TIMEOUT|CANCELLED|WAITING_CONFIRMATION) break ;;
  esac
  sleep 1
done
echo "  终态：$STATUS"
if [ "$STATUS" = "SUCCEEDED" ]; then
  STEPS=$(json_field "$DETAIL" data.stepCount)
  EVENTS=$(python3 -c 'import json,sys;print(len(json.loads(sys.argv[1])["data"]["events"]))' "$DETAIL" 2>/dev/null || echo 0)
  [ "${STEPS:-0}" -ge 1 ] && ok "执行 ${STEPS} 步，事件 ${EVENTS} 条" || ng "步数为 0，任务可能空跑"
  SUMMARY=$(python3 -c 'import json,sys;print(json.loads(sys.argv[1])["data"]["result"]["summary"][:60])' "$DETAIL" 2>/dev/null)
  [ -n "$SUMMARY" ] && echo "      结论：$SUMMARY…"
elif [ "$STATUS" = "WAITING_CONFIRMATION" ]; then
  ok "停在人工确认，符合高风险护栏预期"
elif [ -n "$STATUS" ]; then
  ng "任务未成功：$STATUS（$(json_field "$DETAIL" data.errorText)）"
else
  ng "轮询超时，任务仍为 $STATUS"
fi

say "6. 取消语义：可取消则成功，不可取消要给出原因"
C2=$(post "/api/eda/tasks" '{"question":"她今天吃药了吗"}')
NO2=$(json_field "$C2" data.taskNo)
CANCEL=$(post "/api/eda/tasks/$NO2/cancel" '{}')
CODE=$(json_field "$CANCEL" code)
MSG=$(json_field "$CANCEL" message)
if [ "$CODE" = "0" ]; then
  ok "取消成功，状态 $(json_field "$CANCEL" data.status)"
elif echo "$MSG" | grep -qE "不可取消|状态已变化"; then
  ok "任务已结束或状态已变，接口明确拒绝：$MSG"
else
  ng "取消接口语义不明：$MSG"
fi

say "7. 越权：未绑定该老人的账号不能读这条任务"
# 用临时账号验证，避免依赖演示数据里的绑定关系（演示账号之间可能互相可见）
TMP_USER="smoke$(date +%s)"
TMP_TOKEN=$(json_field "$(curl -s -X POST "$BASE/api/auth/register" -H "Content-Type: application/json" \
  -d "{\"username\":\"$TMP_USER\",\"password\":\"123456\",\"nickname\":\"冒烟账号\"}")" data.token)
TOKEN="${TMP_TOKEN:-$TOKEN}"
DENIED=$(get "/api/eda/tasks/$TASK_NO")
if [ "$(json_field "$DENIED" code)" = "1" ]; then
  ok "已拒绝：$(json_field "$DENIED" message)"
else
  ng "越权未被拦截：$(echo "$DENIED" | head -c 200)"
fi

say "8. 管理端：指标、工具清单与门禁参数"
ALOGIN=$(curl -s -X POST "$BASE/api/admin/auth/login" -H "Content-Type: application/json" \
  -d "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASS\"}")
TOKEN=$(json_field "$ALOGIN" data.token)
if [ -z "$TOKEN" ]; then
  ng "管理端登录失败：$(echo "$ALOGIN" | head -c 160)"
else
  METRICS=$(get "/api/admin/eda/metrics")
  MIN=$(json_field "$METRICS" data.evolution.minSamples)
  [ -n "$MIN" ] && ok "门禁样本下限 ${MIN}，回滚次数 $(json_field "$METRICS" data.evolution.rollbackCount)" \
    || ng "指标缺失：$(echo "$METRICS" | head -c 200)"

  TOOLS=$(get "/api/admin/eda/tools")
  COUNT=$(python3 -c 'import json,sys;print(len(json.loads(sys.argv[1])["data"]))' "$TOOLS" 2>/dev/null || echo 0)
  [ "${COUNT:-0}" -ge 13 ] && ok "工具清单 ${COUNT} 个（含版本与风险等级）" \
    || ng "工具数量异常：$COUNT"
fi

printf '\n通过 %d 项，失败 %d 项\n' "$pass" "$fail"
[ "$fail" -eq 0 ] || exit 1
