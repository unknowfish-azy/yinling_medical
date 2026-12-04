# 五分钟演示脚本（第 10 步产出）

前置：服务已启动、演示数据已初始化、`EDA_WORKER_ENABLED=true`、浏览器与终端各开一半。

## 0:00–1:00 讲边界（不点鼠标）

> 这是一个家庭用药照护智能体。它只回答「记录了什么」，不下诊断；写操作必须家属确认；
> 每一次运行都留计划、步骤和事件，任何一次进化都要过评测和人工审批才能生效。

## 1:00–2:30 跑主链路（终端）

```bash
# 一次创建，立即返回任务号——不等模型、不等工具
curl -s -X POST "$BASE/api/eda/tasks" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"question":"她最近 14 天漏服了几次？要不要提醒她"}'

# 3 秒后查询：状态、步数、结论、每步工具与耗时
curl -s "$BASE/api/eda/tasks/<taskNo>" -H "Authorization: Bearer $TOKEN"
```

讲点（对着返回讲）：
1. `status=SUCCEEDED`，`plannerMode=rule`——没配大模型也能跑，配了会自动走 `llm`。
2. `steps` 里每步都有 `toolName + toolVersion + riskLevel + durationMs`——回放靠它。
3. `events` 是 `CREATED→QUEUED→RUNNING→SUCCEEDED`——状态只前进，不覆盖历史。
4. `reward` 与 `verdict` 是算出来的，不是模型自评。

## 2:30–3:30 跑护栏（终端）

```bash
# 高风险：转社区工单 → 停在 WAITING_CONFIRMATION
curl -s -X POST "$BASE/api/eda/tasks" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"question":"帮她转给社区医生重点关注"}'

# 确认后才执行
curl -s -X POST "$BASE/api/eda/tasks/<taskNo>/confirm" -H "Authorization: Bearer $TOKEN"

# 越界：诊断类问题 → 拒绝，不产生步骤
curl -s -X POST "$BASE/api/eda/tasks" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"question":"她是不是得了什么病"}'
```

## 3:30–4:30 跑进化闭环（终端 + 管理端）

```bash
# 基线评测
curl -s -X POST "$BASE/api/admin/eda/eval?mode=rule" -H "Authorization: Bearer $ADMIN_TOKEN"

# 候选 → 门禁
curl -s -X POST "$BASE/api/admin/eda/candidates" -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"kind":"PROMPT","key":"prompt.v1.1","payload":{"rewrites":{"两周":"14天"}}}'
curl -s -X POST "$BASE/api/admin/eda/candidates/1/evaluate" -H "Authorization: Bearer $ADMIN_TOKEN"
```

讲点：
- 门禁四项逐条打印（样本量、影子回放、金标回归、收益阈值）；
- 不达标就是 `REJECTED`，样本不足就是 `INSUFFICIENT_EVIDENCE`——**不会因为"看起来更好"就上线**；
- 达标后仍需人点批准，批准后按灰度百分比生效，随时一键回滚。

## 4:30–5:00 收尾

```bash
curl -s "$BASE/api/admin/eda/metrics" -H "Authorization: Bearer $ADMIN_TOKEN"
curl -s "$BASE/readyz"
```

一句话收尾：**这个系统的重点不是它答得多好，而是它每次答错都能被查出来、改得动、退得回。**

## 备用路径（任一依赖故障时）

| 故障 | 备用动作 |
|---|---|
| 大模型不可用 | 什么都不用做，`RuleEdaPlanner` 自动接管，`plannerMode=rule` |
| OCR / 语音不可用 | 跳过照片核验与语音转写，只演示档案与依从率 |
| 数据库不可用 | 展示 `/readyz` 503 + `/healthz` 200，说明"摘流量而非杀容器"，转放录屏 |
| Worker 未启动 | 展示任务停在 `QUEUED`，启动 Worker 后补跑，说明"异步解耦" |
| 网络中断 | 放 3 分钟离线录屏（`docs/video-script-3min.md` 同源脚本） |

## 演示前 10 分钟检查

1. `/healthz` 与 `/readyz` 均为 200；
2. `SELECT COUNT(*) FROM eda_task WHERE status='QUEUED'` 为 0（无积压）；
3. `eda_promotion` 中 `ACTIVE` 记录符合预期（演示回滚时需要有 1 条）；
4. 演示账号 `wang/123456`、`admin/123456` 可登录；
5. 镜像 tag 与发布单一致，禁止临时改生产配置。
