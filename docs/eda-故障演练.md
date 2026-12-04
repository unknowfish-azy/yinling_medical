# 故障演练手册（第 9 步产出）

原则：**每次只注入一种故障**，先记录"预期现象"，再执行，最后记录"实际现象"。不通过的项进修复清单，不带着已知缺陷冻结版本。

准备：`BASE=http://localhost:8080`，家属令牌存 `TOKEN`，管理端令牌存 `ADMIN_TOKEN`。

## 演练 1：Worker 停机不丢任务

```bash
# 1) 关掉 worker（compose 环境）
docker compose stop worker

# 2) 连续提交 3 条任务
for q in "她今天吃药了吗" "最近 14 天漏服几次" "她的药剂量合适吗"; do
  curl -s -X POST "$BASE/api/eda/tasks" -H "Authorization: Bearer $TOKEN" \
    -H 'Content-Type: application/json' -d "{\"question\":\"$q\"}"
done
# 3) 观察状态
curl -s "$BASE/api/eda/tasks" -H "Authorization: Bearer $TOKEN"
```

预期：全部停在 `QUEUED`，`stepCount=0`；重启 worker 后 30 秒内变为 `SUCCEEDED`。
通过标准：无一条丢失、无一条重复执行（`attempts` 各只有 1 条 `attempt_no=1`）。

## 演练 2：Worker 执行中被杀（租约回收）

```bash
# 演示环境把任务时长调长，便于在 RUNNING 时杀进程
docker compose restart worker
```

预期：被杀任务在 `RUNNING` 直到租约（默认 120 秒）过期，随后看门狗写一条
`RUNNING -> QUEUED（租约过期回收）` 事件并把该 attempt 标为 `FAILED/LEASE_LOST`，
重新排队后由新 Worker 继续。
通过标准：任务最终进入终态，事件表能完整讲出「谁在哪一步被中断」。

## 演练 3：数据库短暂不可用

```bash
docker compose stop mysql
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/readyz"   # 期望 503
curl -s "$BASE/healthz"                                    # 期望仍为 UP
docker compose start mysql
```

预期：`/healthz` 仍 200（不触发重启风暴），`/readyz` 503（摘流量）；恢复后 10 秒内回 200。
通过标准：数据库恢复后，`QUEUED` 任务被继续消费，没有产生 `FAILED` 堆积。

## 演练 4：工具超时与重试

```bash
# 把单步超时压到 1ms，制造必然超时
EDA_TOOL_TIMEOUT_MS=1 docker compose up -d worker
```

预期：任务失败码为 `TIMEOUT`，按退避（2s/4s）重试至 `max_attempts`，
最终状态 `TIMEOUT`；`eda_task_step` 中有 `status=TIMEOUT` 的步骤。
通过标准：重试次数与配置一致（默认 3 次），事件表有 3 条 `-> QUEUED`（前两次）与 1 条 `-> TIMEOUT`。

## 演练 5：重复投递不双跑

```bash
# 同一幂等键并发提交 20 次
for i in $(seq 1 20); do
  curl -s -X POST "$BASE/api/eda/tasks" -H "Authorization: Bearer $TOKEN" \
    -H 'Content-Type: application/json' \
    -d '{"question":"她今天吃药了吗","idempotencyKey":"dup-20261117"}' &
done; wait
```

预期：只产生 1 条任务；20 个响应返回同一个 `taskNo`。
通过标准：`SELECT COUNT(*) FROM eda_task WHERE idempotency_key='dup-20261117'` = 1，
且该任务 `attempt_count` 与实际 attempt 行数一致。

## 演练 6：进化版本退化自动/手动回滚

```bash
curl -s -X POST "$BASE/api/admin/eda/promotions/1/rollback" -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H 'Content-Type: application/json' -d '{"reason":"演练：候选导致计划准确率下降"}'
```

预期：`eda_promotion.status=ROLLED_BACK`、`eda_candidate.status=ROLLED_BACK`，
新提交任务 `configVersion` 回到 `baseline`。
通过标准：回滚后 1 分钟内新建任务的 `configVersion` 均为 `baseline`，无需重启。

## 演练记录表

| 场景 | 执行时间 | 预期 | 实际 | 结论 | 遗留问题 |
|---|---|---|---|---|---|
| Worker 停机 | | 任务不丢 | | | |
| 执行中被杀 | | 租约回收 | | | |
| 数据库抖动 | | 探针语义正确 | | | |
| 工具超时 | | 退避重试 | | | |
| 重复投递 | | 只跑一次 | | | |
| 版本回滚 | | 回到基线 | | | |

> 记录表由执行人填写。未填写的行不得在验收材料中声称"已演练"。
