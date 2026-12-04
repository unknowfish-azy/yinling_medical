#!/usr/bin/env bash
# MCP Server 自检脚本：证明 POST /api/agent/mcp 是可被外部平台调用的真 MCP，
# 而不是只导出一份工具清单。
#
# 用法：
#   bash scripts/mcp-smoke.sh                       # 默认 http://localhost:8080
#   BASE=http://host:8080 DEMO_USER=wang DEMO_PASS=123456 bash scripts/mcp-smoke.sh
#
# 不依赖 jq：只用 curl 取响应，用 python3 做字段提取（便携版自带 JDK，无 python 时退化为原样输出）。

set -u
BASE="${BASE:-http://localhost:8080}"
# 不要用 USERNAME / PASSWORD 这两个名字：Windows 上 USERNAME 是系统变量，会被自动继承
DEMO_USER="${DEMO_USER:-wang}"
DEMO_PASS="${DEMO_PASS:-123456}"
ELDER_ID="${ELDER_ID:-}"

pass=0
fail=0

say() { printf '\n\033[1m%s\033[0m\n' "$*"; }
ok() { pass=$((pass + 1)); printf '  \033[32mPASS\033[0m %s\n' "$*"; }
ng() { fail=$((fail + 1)); printf '  \033[31mFAIL\033[0m %s\n' "$*"; }

json_field() {
  # $1=json  $2=点号路径（如 result.isError）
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

rpc() {
  # $1=body  → 打印响应体
  curl -s -X POST "$BASE/api/agent/mcp" \
    -H "Authorization: Bearer $TOKEN" \
    -H "Content-Type: application/json" \
    -d "$1"
}

say "1. 登录获取令牌"
LOGIN=$(curl -s -X POST "$BASE/api/auth/login" -H "Content-Type: application/json" \
  -d "{\"username\":\"$DEMO_USER\",\"password\":\"$DEMO_PASS\"}")
TOKEN="${TOKEN:-$(json_field "$LOGIN" data.token)}"
if [ -n "$TOKEN" ]; then ok "已获取令牌（长度 ${#TOKEN}）"; else
  ng "登录失败：$(echo "$LOGIN" | head -c 200)"; echo; exit 1
fi

if [ -z "$ELDER_ID" ]; then
  ELDER_ID=$(json_field "$(rpc '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"elder.profile","arguments":{}}}')" result.structuredContent.data.elderId)
fi
echo "  使用老人 elderId=${ELDER_ID:-自动}"

say "2. initialize：版本协商与能力声明"
INIT=$(rpc '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"mcp-smoke","version":"1.0"}}}')
PROTO=$(json_field "$INIT" result.protocolVersion)
NAME=$(json_field "$INIT" result.serverInfo.name)
[ -n "$PROTO" ] && ok "协商到协议版本 $PROTO，服务名 $NAME" || ng "initialize 失败：$(echo "$INIT" | head -c 200)"

say "3. tools/list：工具数量与只读标注"
LIST=$(rpc '{"jsonrpc":"2.0","id":2,"method":"tools/list"}')
COUNT=$(json_field "$LIST" result.tools | grep -c '^' 2>/dev/null || echo 0)
COUNT=$(python3 -c 'import json,sys;print(len(json.loads(sys.argv[1])["result"]["tools"]))' "$LIST" 2>/dev/null || echo "$COUNT")
[ "${COUNT:-0}" -ge 13 ] && ok "导出 $COUNT 个工具" || ng "工具数量异常：$COUNT"

say "4. tools/call：只读工具真实执行"
ADH=$(rpc "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"record.adherence\",\"arguments\":{\"days\":14}}}")
IS_ERR=$(json_field "$ADH" result.isError)
TEXT=$(json_field "$ADH" result.content.0.text)
[ "$IS_ERR" = "False" ] && ok "record.adherence 执行成功" && echo "       $TEXT" \
  || ng "record.adherence 失败：$(echo "$ADH" | head -c 200)"

say "5. 写操作护栏：没有 confirm 不允许落库"
WO=$(rpc '{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"workorder.create","arguments":{"reason":"mcp-smoke 自检"}}}')
WO_ERR=$(json_field "$WO" result.isError)
WO_STATUS=$(json_field "$WO" result.structuredContent.status)
[ "$WO_ERR" = "True" ] && [ "$WO_STATUS" = "pending_confirmation" ] \
  && ok "已拦截，返回 pending_confirmation" \
  || ng "写操作没有被拦截，请立刻检查：$(echo "$WO" | head -c 200)"

say "6. 未知工具应返回 -32602 而不是 200 空结果"
NOPE=$(rpc '{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"not.a.tool","arguments":{}}}')
CODE=$(json_field "$NOPE" error.code)
[ "$CODE" = "-32602" ] && ok "未知工具返回 -32602" || ng "错误码异常：${CODE:-无}"

say "7. 通知不应有响应体（HTTP 202）"
HTTP=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/agent/mcp" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","method":"notifications/initialized"}')
[ "$HTTP" = "202" ] && ok "通知返回 202 空体" || ng "通知返回 $HTTP"

say "8. GET 应返回 405（本服务不提供 SSE）"
HTTP=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/api/agent/mcp" -H "Authorization: Bearer $TOKEN")
[ "$HTTP" = "405" ] && ok "GET 返回 405" || ng "GET 返回 $HTTP"

printf '\n通过 %d 项，失败 %d 项\n' "$pass" "$fail"
[ "$fail" -eq 0 ] || exit 1
