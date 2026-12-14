# 灵犀守护 · 后端接口文档

> 面向居家养老的可进化照护决策智能体与协同处置平台
> 接口分组按「感知 → 证据 → 决策 → 执行 → 结局 → 进化」闭环组织

基础地址：`http://localhost:8080`
前端开发环境统一通过 Vite 代理访问：`/backend/**` → `http://localhost:8080/**`。

## 统一约定

- 返回结构：`{ "code": 0, "message": "ok", "data": ... }`，`code = 0` 表示成功，其他为失败。
- 鉴权：除 `/api/auth/**`、`/api/events/**`、`/api/emergency/sos`、`/api/iot/report` 外，均需请求头
  `Authorization: Bearer <token>`。
- 四套登录态：家属 token 存 `ylysh_token`，老人 token 存 `ylysh_elder_token`，社区与管理后台各自独立；
  老人端接口 `/api/voice/**`、`/api/elder/**`、`/api/avatar/**`、`/api/record/pending` 使用老人 token。
- 时间格式：`yyyy-MM-dd HH:mm:ss`。
- **智能体写操作**：标记为 `mutating` 的工具不会直接执行，先返回待确认动作，需调用
  `/api/agent/pending/{id}/confirm` 二次确认；确认接口幂等。
- 每个请求生成 `X-Trace-Id` 响应头，智能体问答、模型训练/评测/版本切换均写审计日志。

---

## 一、登录与账号

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/auth/login` | 家属登录，返回 token + 绑定老人 |
| POST | `/api/auth/register` | 家属注册 |
| GET | `/api/auth/me` | 当前登录家属信息 |
| POST | `/api/auth/elder/login` | 老人端登录，返回老人 token |
| POST | `/api/community/auth/login` | 社区端登录 |
| GET | `/api/community/auth/me` | 社区端当前账号 |
| POST | `/api/admin/auth/login` | 管理后台登录 |
| GET | `/api/admin/auth/me` | 管理后台当前账号 |

## 二、老人绑定与家庭协作

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/family/elders` | 当前家属绑定的老人列表 |
| POST | `/api/family/elders/bind-by-code` | 通过绑定码绑定老人 |
| GET | `/api/family/elders/{elderId}/members` | 家庭成员与权限 |
| PUT | `/api/family/elders/{elderId}/members/{userId}` | 调整成员角色 |
| DELETE | `/api/family/elders/{elderId}/members/{userId}` | 移除成员 |
| GET | `/api/family/elders/{elderId}/pending` | 待审批的绑定申请 |
| POST | `/api/family/elders/{elderId}/pending/{userId}/approve` | 审批通过 |
| GET | `/api/family/care/overview` | 家庭协作总览 |
| POST | `/api/family/care/notes` | 添加照护备忘 |
| GET | `/api/family/care/checkins` | 老人打卡记录 |
| GET | `/api/elder/family` | 老人端查看守护家属（老人 token） |
| GET | `/api/elder/today-plans` | 老人端今日用药计划 |
| POST | `/api/elder/checkin` | 老人端打卡 |
| GET | `/api/family/messages` | 家属留言列表 |
| POST | `/api/family/messages` | 发送家属留言 |

## 三、用药计划与记录（感知层）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/medication-plan/list` | 计划列表，可按 `elderId` 过滤 |
| POST | `/api/medication-plan` | 新增计划 |
| GET | `/api/medication-plan/conflict-check` | 用药时间冲突检测 |
| GET | `/api/medication-plan/conflict-overview` | 计划冲突总览 |
| GET | `/api/medication-plan/stock-alerts` | 药品库存预警 |
| POST | `/api/medication-plan/stock-alert/work-order` | 库存预警转工单 |
| GET | `/api/record/pending` | 老人最近一条待确认提醒（老人 token） |
| POST | `/api/voice/confirm` | 老人录音确认，`multipart/form-data`：`voiceRecordId`、`audio`、可选 `photo` |
| POST | `/api/voice/confirm-text` | 浏览器语音指令确认，JSON：`{ "voiceRecordId": 1, "text": "我吃药了" }` |
| GET | `/api/record/alerts` | 家属端预警列表 |
| GET | `/api/record/list` | 服务端分页：`page`、`size`、`status`、`keyword`、`elderId`，返回 `{ records, total, stats }` |
| GET | `/api/record/{id}/photo` | 服药照片（需家属 token，二进制流） |
| POST | `/api/evidence/verify` | 证据链核验 |
| POST | `/api/ocr` | 药盒 OCR 识别（`multipart/form-data`，字段名 `file`；需登录，走家属/老人端令牌） |

记录状态（与后端 `VoiceRecord.STATUS_*` 常量一一对应）：`0` 待确认、`1` 转写中、`2` 审核中、
`3` 已确认、`4` 失败、`5` 需关注、`6` 疑似漏服、`7` 严重漏服、`8` 已跳过。

证据类型：`voice`（语音）、`photo`（照片）、`both`（双因子）。否定表达优先识别，
「还没吃 / 不想吃 / 忘记吃」不会误判为已服药。

### 3.1 应服剂次台账（依从率的分母）

计划回答「以后每天怎么吃」，台账回答「这一天这一顿到底算不算」。台账由 `dose_task`
承载，每天 00:10 按启用计划物化未来 8 天；提醒触发时补建当天剂次并回填 `record_id`；
记录确认或超时后**结算**为已服/漏服。唯一键 `(plan_id, due_date, due_time)` 保证重复执行幂等。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/dose-task/board` | 近 N 天应服日历：`elderId`、`days`（默认 7），返回每日 `due/taken/missed/skipped/unconfirmed/source` 与逐条明细 |
| GET | `/api/dose-task/list` | 区间明细列表（`elderId`、`days`） |
| POST | `/api/dose-task/materialize` | 手工重排未来剂次（`elderId`、`days` 默认 8），换药/改时间后调用 |
| POST | `/api/dose-task/{id}/mark` | 人工补记：`status=1` 已服（`DoseTask.STATUS_TAKEN`），`status=3` 跳过（`DoseTask.STATUS_SKIPPED`） |

**口径**：`应服剂次` 以台账为准；台账没有的日期回退到当前计划推算，并在 `source` 字段
标注 `ledger` / `plan_estimate` / `mixed`。这样老人改了服药时间、停了一种药，
**历史分母不会被今天的计划改写**，而服务停机几天造成的空洞仍能兜住。

四个结果状态必须相加等于应服：

```
due = taken + missed + skipped + unconfirmed
```

`unconfirmed`（未确认）是这段时间**没有任何服药结果**的剂次。单独列出来是为了避免
「应服 40、已服 1、漏服 0」这种读起来像「其余都按时吃了」的假象——恰恰相反，是没有记录。
它**不计入漏服**，也不进依从率分子的对立面：依从率仍按「已确认 ÷ 应服」计算。

### 3.2 临床档案、药品主数据与剂量校验

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/elder-clinical/{elderId}` | 读取临床档案；未录入返回 `recorded=false`，不是 404 |
| PUT | `/api/elder-clinical/{elderId}` | 保存档案（upsert）：体重、eGFR、ALT、Child-Pugh、过敏史、诊断 |
| GET | `/api/drug/search` | 药品主数据检索：`keyword`、`limit` |
| POST | `/api/dose-check` | 剂量校验：`elderId`、`drug`、`dosage`、`times` |

剂量校验返回 `level`（`block` 明确冲突 / `warn` 需确认 / `ok` 未发现冲突 /
`unknown` 信息不足）与 `findings[]`（每条带 `basis`，说明依据哪个字段）。
规则只有五类：过敏史同成分、eGFR、Child-Pugh/ALT、日剂量上限、同一成分重复用药。
`unknown` 只在**临床档案缺失**时出现——缺数据时不给「正常」的结论。

### 3.3 老人病例档案（家属上传 / 社区查阅 / 管理治理）

与 `elder_clinical` 分表：那张表只放剂量判断用到的最小字段，这里放带附件的原始病历
（图片 / PDF），表名 `elder_medical_case`（V23）。文件落在 `voice.upload-dir/medical-cases/{elderId}/`，
只通过下列受权限校验的接口输出，视图里永远不含物理路径。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/family/cases` | 家属 | 只列已绑定老人；`elderId`/`status`/`docType`/`keyword`/`from`/`to`/`page`/`size` |
| GET | `/api/family/cases/{id}` | 家属 | 单条详情，校验绑定关系 |
| POST | `/api/family/cases` | 家属（非只读成员） | multipart：`elderId` + `file` + `title`/`docType`/`visitDate`/`hospital`/`department`/`summary`/`note` |
| DELETE | `/api/family/cases/{id}` | 家属 | 主联系人可删全组，其他成员只删自己上传的；逻辑删除 |
| GET | `/api/family/cases/{id}/file` | 家属 | 原件（axios blob 取，不把令牌拼进 URL） |
| GET | `/api/community/cases` | 社区 | 按登录人 `community` 隔离；`medicalVisible` 决定是否检索 OCR 全文 |
| GET | `/api/community/cases/overview` | 社区 | 总数 / 待核验 / 已核验 / 已退回 / 7 日新增 / 类型分布 |
| GET | `/api/community/cases/{id}` | 社区 | 网格员只看清单字段，社区医生与社区管理员才带 `ocrText` |
| GET | `/api/community/cases/{id}/file` | 社区医生 / 社区管理员 | 网格员 403，并写 `medical_case.file.denied` 审计 |
| POST | `/api/community/cases/{id}/review` | 社区医生 / 社区管理员 | `{decision: verified\|returned, note}`；退回必填原因；CAS 只允许从待核验流转 |
| POST | `/api/community/cases/{id}/care-note` | 社区医生 / 社区管理员 | 护理参考意见，可反复修改，不构成医嘱 |
| GET | `/api/admin/cases` | 管理员 | 全量分页，可按 `community` / `elderId` / `status` / `docType` / 关键词 / 就诊日期筛选 |
| GET | `/api/admin/cases/overview` | 管理员 | 全量或指定社区统计 |
| GET | `/api/admin/cases/{id}` | 管理员 | 详情（含识别全文），写审计 |
| GET | `/api/admin/cases/{id}/file` | 管理员 | 原件，写审计 |
| POST | `/api/admin/cases/{id}/review` | 管理员 | 复核规则与社区端一致 |
| DELETE | `/api/admin/cases/{id}` | 管理员 | 下架（逻辑删除），原件与审计保留 |

口径与边界：

- 状态只有 `0 待核验 / 1 已核验 / 2 已退回`，核验用 `status=0` 条件更新做 CAS，重复点击不会互相覆盖；
- `ocrStatus`（`0 未识别 / 1 已识别 / 2 识别失败`）只是附加信息，OCR 失败不影响上传与查看；
- 图片文字识别用 `huaweiOcrService.recognizeRawText`，异步执行；`ocrText` 只对社区医生、社区管理员与管理员输出；
- 所有查看原件与全量的动作写 `audit_log`（`medical_case.view` / `.file.view` / `.review` / `.care_note` / `.delete`），
  越权尝试写 `.denied`；家属端可在「隐私与访问记录」追溯；
- 家属填写的 `summary` 是转写内容，接口与前端都标注「未经医护核实，不作为诊断依据」。

## 四、照护决策智能体（核心）

### 4.1 问答与编排

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/agent/chat` | 一次照护问答，返回答复、工具调用轨迹、待确认动作 |
| POST | `/api/agent/chat/stream` | 流式问答（SSE），事件 `meta / delta / reset / step / done / error`（协议 v1） |
| POST | `/api/agent/tts` | 短文本语音合成，失败返回 `fallback` 由前端降级 |
| POST | `/api/agent/feedback` | 赞/踩反馈，写 `agent.feedback` 审计并落 `agent_feedback` 表（含工具轨迹） |
| GET | `/api/agent/evaluation` | 智能体评测报告：工具选择回归、反馈统计、答案有据率、差评样本 |
| GET | `/api/agent/feedback/bad-cases` | 差评样本列表，供补入标注集 |
| GET | `/api/agent/tools` | 当前可用工具清单（能力边界） |
| GET | `/api/agent/mcp/tools` | 按 MCP `tools/list` 契约导出的工具清单，便于迁移到智能体平台 |
| GET | `/api/agent/llm/status` | 大模型接入状态：供应商、模型、调用次数、成功率、最近错误 |
| POST | `/api/agent/llm/test` | 一键检测大模型接入，返回真实耗时与回复片段 |

`POST /api/agent/chat` 请求体：

```json
{
  "message": "李建国今天有什么风险？",
  "elderId": 1,
  "sessionId": "可选，缺省自动生成",
  "confirmAction": false,
  "page": "/dashboard",
  "pageTitle": "用药健康看板"
}
```

响应 `data` 关键字段：

| 字段 | 含义 |
| --- | --- |
| `reply` | 最终答复（纯文本 / Markdown） |
| `steps` | 工具调用轨迹：工具名、参数、返回摘要、耗时，用于决策可溯源 |
| `provider` | 当前编排来源：大模型 Function Calling / 结果润色 / 本地规则引擎 |
| `llmConfigured` / `degraded` | 是否配置大模型、是否发生降级 |
| `pendingAction` | 需要二次确认的写操作（若有） |
| `sessionId` | 多轮会话 ID，会话记忆落盘 `data/agent-sessions.json` |
| `factCheck` | 数字溯源校验：`grounded`、`checked`、`ungrounded`、`groundedRate` |
| `failedTools` | 本轮取数失败的工具名；有值时回复末尾会追加"数据不全"说明 |
| `dataIncomplete` | `true` 表示存在取数失败，结论需谨慎 |
| `agentVersion` | 本次回答使用的版本，如 `prompt 2026-11-14.2 / intent 1.4 / golden 1.2` |
| `clarify` | `true` 表示老人姓名有歧义，只做追问、不编排任何工具（`steps` 为空） |
| `refused` / `refusalReason` | 超出服务范围（诊断、调药等）时为 `true`，附拒答原因，回复含转诊建议 |

编排规则：

1. **多轮 ReAct**：大模型可以在同一问题里连续追问式调用工具，最多 3 轮、8 次调用，上一轮结果会带回模型，
   而不是"一次选完就结束"；未配置大模型、调用失败或模型未发起工具调用时降级为本地规则编排，取数仍来自真实业务表。
2. **参数自动补全**：模型只说"上周""昨天""降压药"时，服务端会补成 `days=7`、`date=2026-11-13`、`drug=苯磺酸氨氯地平`，
   避免工具因参数缺失返回空。
3. **写操作二次确认**：转工单等 `mutating` 工具先返回 `pendingAction`，用户确认后带 `confirmAction=true` 再执行；
   否定说法（"不用转工单"）不会触发写操作，"要不要派单"这类询问仍会正常给出确认卡片。
4. **数字必须可溯源**：回答里的每个数字都会回到工具结果里核对（`factCheck`），出现编造数字时先让模型改写一次，
   仍不通过则改用模板答复并标注"模板兜底"。
5. **失败不静默**：工具超时/异常会记为该步 `status=failed`，并在回复末尾写明"哪部分数据没取到"，
   不让用户以为"没异常就是没问题"。
5.1 **结果短时缓存**：只读工具按「工具名 + 老人 + 入参」缓存 `care.agent.tool-cache-seconds`（默认 60 秒），
   同一句话里重复调用不再重复查库、也不会出现两个互相矛盾的数字；命中缓存的步骤带 `cached=true`；
   写操作（转工单）成功后缓存整体失效。
6. **范围外拒答**：诊断、停药/加量等超出服务边界的问题返回 `refused=true` 与转诊建议，审计记 `agent.chat.refused`。

流式接口支持 `resume=true`，断线后 60 秒内可回放完整结果；每 15 秒发送 SSE 心跳。

**流式事件协议 v1（已冻结）**：后端 `AgentStreamProtocol` 与前端 `constants/agentStream.js` 是唯一事件名来源，
未登记的事件会被服务端丢弃，前端也不做处理。

| 事件 | 载荷 | 说明 |
| --- | --- | --- |
| `meta` | `sessionId`、`resumed`、`protocol` | 会话元信息，可能重复出现（非增量答复前） |
| `reset` | `{}` | 清空已渲染内容，随后重新推送 `delta` |
| `delta` | `{ text }` | 增量文本片段，按顺序追加 |
| `step` | `{ tool, title, status, summary, durationMs, output?, cached? }` | 单次工具调用，`status` 为 `success` / `failed` |
| `done` | 完整答复 + `protocol` + `finishReason=completed` | 终态，携带 `steps`、`provider`、`factCheck` 等 |
| `error` | `{ message, protocol, finishReason=failed }` | 终态，前端提示后停止渲染 |

终态语义：`done` 与 `error` 互斥且只出现一次；客户端主动中断（abort）或 60 秒超时视为 `cancelled`，
服务端不再补发终态事件，前端以连接关闭作为结束信号。工具失败必须在 `step.status=failed` 与答复中同时体现，
禁止把失败渲染成正常结果。协议版本随 `meta`/`done`/`error` 的 `protocol` 字段下发。

### 4.1.1 唤醒词（文本层）

`POST /api/agent/wake`，请求 `{ "text": "小犀，今天吃药了吗" }`：

```json
{
  "woke": true, "command": "今天吃药了吗", "matched": "小犀", "confidence": 100,
  "note": "", "wakeWords": ["小犀", "灵犀", "守护", "小灵"],
  "mode": "text-after-asr",
  "limitation": "文本层唤醒：作用在语音识别结果上，不做声学唤醒词检测…"
}
```

- `/api/agent/chat` 内部也走同一套检测：命中就去掉唤醒词再规划，响应额外带 `wakeWord` / `wakeConfidence`；
  只说唤醒词（如"小犀。"）时不进入意图识别，直接反问"请再说一句要做什么"并给 3 条示例；
- 同音变体（小玲 / 晓铃 / 小灵）走**白名单**，命中给 80 分置信度。**没有用"差一个字"的通用模糊匹配**——
  两字中文词几乎总能找到只差一字的组合，"今天吃药了吗"会被"守护"唤醒，这是实测踩过的坑；
- 边界：这不是声学唤醒。真正的端侧唤醒词检测需要 KWS 模型 + 麦克风常驻，
  当前阶段用"ASR 之后判断有没有叫助手"解决同一个业务问题，成本和功耗低两个数量级。

### 4.2 工具清单（13 个 Skills）

| 工具名 | 能力 | 类型 |
| --- | --- | --- |
| `elder.profile` | 老人档案与照护关系 | 只读 |
| `plan.list` | 启用中的用药计划、剂量、提醒时间 | 只读 |
| `record.adherence` | 近 14 天依从率与漏服次数 | 只读 |
| `record.alerts` | 近 7 天需关注的语音异常 | 只读 |
| `risk.score` | 可解释风险分与未来 24h 漏服预测 | 只读 |
| `sos.pending` | 未处理的 SOS 呼救事件 | 只读 |
| `knowledge.search` | 护理科普知识库检索，回答带出处 | 只读 |
| `location.track` | 今日位置轨迹、停留点、越界判断 | 只读 |
| `device.status` | 药盒/手环在线状态、电量、最后上报 | 只读 |
| `photo.verify` | 服药照片核验：汇总近期取证结果，或按 `recordId` 重新 OCR 比对 | 只读 |
| `dose.check` | 剂量合理性校验：过敏史、eGFR、肝功能、日剂量上限、重复成分 | 只读 |
| `report.weekly` | 近 7 天健康周报 | 只读 |
| `workorder.create` | 转社区工单并计算 SLA | **写操作，需二次确认** |

`GET /api/agent/mcp/tools` 返回同一份定义（附带服务信息与端点），便于前端展示能力边界：

```json
{
  "code": 0,
  "data": {
    "tools": [
      {
        "name": "risk.score",
        "title": "AI 风险评分",
        "description": "AI 风险评分：计算可解释风险分与未来 24 小时漏服预测",
        "inputSchema": {
          "type": "object",
          "properties": {
            "elderId": { "type": "integer", "description": "老人 ID。不填时：只绑定一位老人则自动取该老人，绑定多位则报错要求指定" },
            "query": { "type": "string", "description": "检索关键词，仅 knowledge.search 使用" }
          },
          "required": []
        },
        "annotations": {
          "title": "AI 风险评分",
          "readOnlyHint": true,
          "destructiveHint": false,
          "idempotentHint": true,
          "openWorldHint": false
        }
      }
    ],
    "count": 13,
    "protocol": "2025-06-18",
    "supportedProtocols": ["2025-06-18", "2025-03-26", "2024-11-05"],
    "serverInfo": { "name": "lingxi-care-agent", "title": "灵犀守护 · 全人群健康照护智能体", "version": "1.0" },
    "endpoint": "POST /api/agent/mcp"
  }
}
```

### 4.3 MCP Server（可被平台直接调用）

`POST /api/agent/mcp` 是符合 MCP 规范的 JSON-RPC 2.0 端点，**不只是导出清单**：
外部平台（ModelEngine Nexent、AgentArts 等）拿 `tools/list` 的内容挂到自己的编排里，
再由它发起 `tools/call`，执行、鉴权、审计都在本服务内完成。

| 方法 | 说明 |
| --- | --- |
| `initialize` | 版本协商 + 能力声明（只声明 `tools`，没有 resources / prompts） |
| `notifications/initialized` | 通知，回 `202` 空体 |
| `ping` | 连通性探测 |
| `tools/list` | 13 个工具的完整 `inputSchema` 与 `annotations` |
| `tools/call` | 执行工具，返回 `content[] + isError + structuredContent` |

鉴权沿用 `AuthInterceptor` 的 Bearer 令牌，数据范围就是该令牌所属家属绑定的老人。
调用示例：

```bash
curl -s -X POST http://localhost:8080/api/agent/mcp \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call",
       "params":{"name":"record.adherence","arguments":{"days":14}}}'
```

```json
{
  "jsonrpc": "2.0",
  "id": 3,
  "result": {
    "content": [{ "type": "text", "text": "近 14 天应服 75 剂，已确认 48 剂，依从率 64.0%…" }],
    "isError": false,
    "structuredContent": { "summary": "近 14 天应服 75 剂…", "data": { "due": 75, "taken": 48, "rate": 64.0 } }
  }
}
```

**三条硬约束**（都由服务端强制，不依赖调用方自觉）：

1. **数据范围**：`elderId` 只能是当前账号已绑定的老人，越权返回 `isError` 并单独记一条 `mcp.tools_call.denied` 审计；
   没传时若只绑定一位老人则自动注入，绑定多位则报错要求指定，不替调用方猜。
2. **写操作**：`workorder.create` 这类工具必须在 `arguments` 里带 `"confirm": true`，
   否则只返回 `pending_confirmation` 说明、不落库。MCP 通道没有人可以做人工二次确认，
   所以把确认做成显式参数；`confirm` 本身不会传给工具实现。
3. **错误语义**：协议错误用 JSON-RPC `error`（`-32700` 解析失败 / `-32601` 方法不存在 /
   `-32602` 参数或工具名不合法），工具执行失败用 `result.isError = true`。
   两者不能混——平台侧靠这个区分「调用姿势错了」和「这个工具这次查不到」。

不支持 `GET`（不提供 SSE 流），返回 `405` 且带 `Allow: POST`。

### 4.4 待确认动作与主动巡检

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/agent/pending` | 当前用户的待确认写操作，刷新页面不丢失 |
| POST | `/api/agent/pending/{id}/confirm` | 确认并执行，按幂等键保证只执行一次 |
| POST | `/api/agent/pending/{id}/dismiss` | 忽略待办 |
| GET | `/api/agent/alerts` | 主动巡检预警列表，可按 `elderId` 过滤 |
| POST | `/api/agent/alerts/scan` | 立即巡检，只扫描当前家属绑定的老人 |
| POST | `/api/agent/alerts/{id}/confirm` | 确认预警并转社区工单 |
| POST | `/api/agent/alerts/{id}/dismiss` | 忽略预警 |

系统每天 08:00 自动巡检一次（`ProactiveCareTask`）。待确认动作落 `agent_pending_action` 表，
含 `status`、`idempotency_key`、`expires_at`、`executed_at`、`result_summary`。

### 4.4.1 主动对话（系统先开口，家属再接话）

预警只躺在面板里没人点，是这类系统最常见的死法。所以巡检命中风险后，除了通知与预警行，
还会给每位绑定家属**开一段对话**：`agent_proactive_dialog` 存开场白、依据清单与快捷回复。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/agent/proactive` | 未读主动对话（最多 5 条）+ 未读数 |
| GET | `/api/agent/proactive/recent` | 历史记录，`limit` 默认 10 |
| POST | `/api/agent/proactive/{id}/read` | 打开即已读，避免同一句话反复弹 |
| POST | `/api/agent/proactive/{id}/reply` | 家属回话，标记已回复并留审计 |
| POST | `/api/agent/proactive/{id}/dismiss` | 先不用 |

开场白示例（数字全部来自当次巡检的计算结果，不做二次推断）：

> 王秀兰今天风险分 32（中风险）。近 14 天应服 75 剂，已确认 48 剂（依从率 64.0%），漏服 3 次。
> 未来 24 小时最容易漏的是 11-15 10:23 的维生素C片（概率 26%）。
> 要不要我把这两天的记录拉出来，一起看是哪几顿没跟上？

三个设计取舍：

1. **不用大模型写这段话**。它是在家属没提问时主动出现的，数字说错就没法核对；
   模板拼接 + `facts` 字段存依据，比「话术自然」重要。
2. **缺数据就少说一句**。没有启用计划就不提应服剂次，没有用药记录就不写依从率，
   没有预测就不点「最容易漏的那一顿」——不拿 0 当结论。
3. **唯一键 `(elder_id, user_id, trigger_type, create_date)`**：同一天重复巡检不会刷屏，
   也不会覆盖家属的已读状态。

快捷回复点下去不是特殊接口，就是一次普通 `/api/agent/chat` 提问，走完整的工具编排与审计。

### 4.5 数字护士（老人端智能陪伴）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/elder/nurse/context` | 当前照护上下文（含长期记忆） |
| POST | `/api/elder/nurse/chat` | 老人端对话，意图识别 + 个性记忆 |
| POST | `/api/elder/nurse/snooze` | 延后提醒 |
| POST | `/api/elder/nurse/skip` | 跳过本次 |
| POST | `/api/elder/nurse/follow-up` | 主动随访 |
| POST | `/api/elder/nurse/feedback` | 老人满意度反馈 |
| GET | `/api/elder/nurse/messages` | 家属留言与护士消息 |
| GET | `/api/statistics/nurse` | 对话量、意图分布、升级次数、满意度、延后/跳过次数 |

### 4.6 反馈与评测（进化闭环）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/agent/feedback` | 赞/踩反馈，连同回答通道与工具轨迹落 `agent_feedback` |
| GET | `/api/agent/evaluation?days=30` | 智能体评测报告（1–90 天窗口） |
| GET | `/api/agent/feedback/bad-cases?limit=10` | 差评样本 |

`POST /api/agent/feedback` 请求体：`{ rating, elderId, question, answer, sessionId, provider, steps, traceId? }`。
`steps` 是当次问答的工具调用轨迹；服务端同时写 `agent.feedback` 审计与 Micrometer `agent.feedback` 计数器，
落库失败只告警、不阻断问答。`traceId` 缺省取当前请求的 `X-Trace-Id`。

`GET /api/agent/evaluation` 返回四组信号：

| 分组 | 指标 | 口径 |
| --- | --- | --- |
| `toolSelection` | 142 条标注用例通过率、必需工具命中率、禁止工具违规率、写操作召回率与误触发率、分类明细、失败清单 | `evaluation/agent-golden-set.json` 离线规则通道回归，与 `AgentGoldenSetTest` 共用同一份标注集 |
| `feedback` | 赞/踩数、差评率、回答通道分布、降级率 | 近 N 天 `agent_feedback` 真实记录 |
| `groundedness` | 答案数字可溯源率 | 回答中的数字是否能在同轮工具摘要里找到；字符串匹配近似，样本不足返回 `null` |
| `factConsistency` | 离线事实一致性评分：`passRate`、`missRate`、`falseAlarmRate`、`avgTraceRate`、`avgCitationCoverage` | `evaluation/fact-consistency-set.json`（24 条标注：18 条期望通过 / 6 条期望失败 / 5 条期望复核）由 `FactConsistencyScorer` 打分，与 `FactConsistencyBenchmarkTest` 共用同一份标注集 |
| `badCases` | 最近 10 条差评 | 人工确认后补入标注集，锁定为回归用例 |

`factConsistency` 与 `groundedness` 的分工必须说清，否则容易被当成同一件事：

| | groundedness（生成时） | factConsistency（离线） |
| --- | --- | --- |
| 时机 | 生成后立即拦截，失败重写或退模板 | 评测时对标注集打分 |
| 规则 | 数字是否**出现过**在任何工具结果里 | 数字是否**挂在对的指标上** |
| 能抓 | 凭空编造（82% 根本不存在） | 张冠李戴（82 存在，但依从率其实是 61.5%） |
| 输出 | 通过/重写/兜底 | pass / review / fail + 冲突明细（指标、应为、实为） |

门槛按风险排序：**漏判率必须为 0**（错答不能被判通过），误判率 ≤ 10%，
期望通过的用例平均可溯源率 ≥ 90%。当前基线：24/24 全对、漏判 0%、误判 0%、可溯源率 100%。

> 口径边界：这是**离线规则通道回归 + 用户反馈统计**，不是大模型端到端能力评测，也不是临床验证；
> 数字可溯源率不等同于事实一致性，两者分别对应 `groundedness` 与 `factConsistency`；
> 即便是 `factConsistency`，也只是**规则级**核对，不理解语义、不判断医学正确性。
> 风险模型的 AUC / Brier / 校准见 `/api/model/evaluation`，两者不要混用。

照片核验的响应新增 `imageQuality`（`verdict/width/height/brightness/sharpness/text`）：
拍糊、过暗、过曝、分辨率不足会在**调用云端 OCR 之前**被拦下，直接返回
`status=unreadable` + `statusText=照片质量不足`，并给出具体重拍建议。
判定口径：亮度 40~230、清晰度（4 邻域拉普拉斯均值）≥ 4.0、任一边 ≥ 480 像素；
格式无法解码时放行（`verdict=unknown`），不让"解析不了"变成"照片不合格"。

照片核验的相似度阈值不在这里评，而是走独立的标注集回归：`evaluation/ocr-verify-set.json`（100 例：
一致 45 / 不同药 40 / 不可读 15）由 `OcrVerifyBenchmarkTest` 跑 `OcrTextMatcher` 的同一套规则，
输出**漏检率 / 误判率 / 统一率 / 复核率**并设门槛（≤5% / ≤10% / ≥85% / ≤35%）。
命令行：`bash scripts/ocr-benchmark/run.sh`；当前基线 0% / 0% / 95% / 5.9%。

### 4.7 护理知识库与缺口治理

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/knowledge/search?q=血压怎么测&limit=3` | 家属端检索护理知识，返回正文与来源，未命中时给出 `hint` |
| GET | `/api/knowledge/stats` | 知识库自检：条目数、分类分布、最近复核日期 |
| GET | `/api/admin/knowledge/gaps?days=30&limit=20` | 平台运营：按次数排序的高频知识缺口（仅管理员） |

知识库 `knowledge/care-knowledge.md` 共 202 条，覆盖用药基础、慢病用药、监测、安全急救、饮食生活、照护沟通六类。
每条标题下带一行元数据：

```
> 分类：慢病用药 ｜ 来源：《中国高血压防治指南》 ｜ 发布机构：中国高血压防治指南修订委员会 ｜ 复核：2026-11-14 ｜ 标签：降压药,血压,体位性低血压,停药
```

- `分类`/`标签` 参与召回加权（标签是人工标注的"这条讲什么"，比正文二元组更可信）；
- `来源`/`发布机构` 会随答案一起返回，家属能看到依据，而不是"AI 说的"；
- `复核` 是本库最近一次人工核对日期（不是文献发布日），得分相同的两条按复核日期取新的。

召回顺序：关键词（标题/正文二元组）→ 标签与分类加权 → 向量语义（配置 embedding 时）→ 同分按复核日期。
低于可用分的条目会被直接丢弃，宁可回答"知识库暂未收录"，也不拿不相干条目凑数。
检索没命中（或最高分过低）时写一条 `knowledge_gap`，`/api/admin/knowledge/gaps` 按归一化问法聚合，
运营看得到"哪一类问题问了 37 次、却一条知识都没有"；同一问法 10 分钟内只落一条，避免刷表。

### 4.8 GraphRAG 知识问答与图谱运维

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/knowledge/ask` | 知识问答主链路：规划 → 召回 → 图谱补充 → 校验/改写 → 生成 → 溯源 |
| GET | `/api/admin/knowledge/rag/stats` | 向量索引 + 图谱 + 链路指标（`index`/`graph`/`metrics`，仅管理员） |
| POST | `/api/admin/knowledge/rag/rebuild` | 重建向量索引，未变更切片复用旧向量 |
| GET | `/api/admin/knowledge/rag/traces?limit=20` | 近期检索决策轨迹（`limit` 收敛到 1~100） |
| GET | `/api/admin/knowledge/graph/stats` | 图谱自检：节点/边数量、关系分布、版本、构建时间、增强成本，以及 G5 检索期灰度观测 `graphRetrieval` |
| POST | `/api/admin/knowledge/graph/rebuild` | 图谱增量重建，返回 `nodes`/`edges`/`reusedChunks`/`extractedChunks`/`elapsedMs`/`reused` |
| GET | `/api/admin/knowledge/graph/query?q=华法林出血&hops=2&limit=4` | 验收调试：实体种子、关联边、完整路径与原文证据（不受检索期灰度限制） |
| GET | `/api/admin/knowledge/graph/chunks?q=` | 图谱命中的条目与链路（验收展示用，不受检索期灰度限制） |
| GET | `/api/admin/knowledge/graph/review` | G3 待复核清单：模型节点/边总量与 `needsReview`/降级/无证据明细（JSON） |
| GET | `/api/admin/knowledge/graph/review.csv` | G3 待复核清单 CSV 导出（带 BOM 与下载头，可直接用表格打开） |
| POST | `/api/admin/knowledge/graph/config/retrieval-gray?percent=10` | D1：运行时调整检索期灰度档位（0–100），立即生效、无需重建；越界返回失败 |
| POST | `/api/admin/knowledge/graph/config/retrieval-whitelist?userIds=7,8` | D4：设置白名单账号（100% 命中图通道，单独计数、不进对照） |
| POST | `/api/admin/knowledge/graph/config/retrieval-exclude?userIds=9` | D4：设置排除账号（不走图通道、不计入任何观测） |
| POST | `/api/admin/knowledge/graph/stats/reset` | D5：清零检索期灰度观测（计数与去重用户集合，不改当前档位） |

`POST /api/knowledge/ask` 请求体（`question` 为空报"请输入问题"，最长 200 字）：

```json
{ "question": "吃华法林牙龈出血怎么办" }
```

响应 `data` 关键字段（**只增不改**，旧字段语义不变）：

| 字段 | 含义 |
| --- | --- |
| `answer` | 答复正文，末尾附参考来源 |
| `tier` | `precise`（标题精确命中）/ `related`（语义或图谱命中）/ `unknown`（未收录）/ `chat`（寒暄跳过检索，新增） |
| `citations` | 引用列表：`title`/`source`/`issuer`/`reviewedAt`/`evidenceLevel`/`stale`/`chunkKey`；图谱命中追加 `snippet`，媒体命中追加 `fromMedia`/`mediaKind`/`mediaLabel`/`assetId`/`fileName`/`locator` |
| `chunks` | 进入上下文的命中条数 |
| `fromLlm` / `grounded` | 是否模型生成 / 是否通过数字溯源复核（失败退模板） |
| `latencyMs` | 端到端耗时 |
| `entities` | 命中的实体/概念名（图谱种子 + 切片标注） |
| `relations` | 关联边：`from`/`relation`/`to`/`weight`/`chunkKey`/`snippet` |
| `paths` | 关联链路：`seeds`/`score`/`complete`/`steps[{from,relation,to,chunkKey,chunkTitle,snippet}]`，最多 8 条 |
| `retrieval` | 检索决策，见下表 |

`retrieval` 字段：

| 字段 | 含义 |
| --- | --- |
| `decision` | `RETRIEVE` / `SKIP` / `REWRITE` / `INSUFFICIENT` |
| `reason` | 决策原因：SKIP 为规划器理由，其余为校验 `issues` 以"；"拼接 |
| `source` | 规划来源：`llm` / `rule` / `fallback` |
| `attempts` | 实际检索尝试次数（≤ `care.rag.agentic.max-attempts`，默认 2） |
| `queries` | 本轮用过的检索词，去重后最多 3 条，原问题永远排第一 |
| `validation` | `action`(`ACCEPT`/`REWRITE`/`INSUFFICIENT`)、`relevance`、`completeness`、`usability` |
| `graphUsed` | 本轮是否有图谱证据进入上下文 |
| `duplicateAvoided` | 改写词与原词相同、或命中标题集合未变时置 `true`，主动停止无效重试 |
| `traceId` | 对应 `rag_retrieval_trace.request_id`，凭此到 `/traces` 复盘 |

决策语义：

- `SKIP`：寒暄/致谢（你好、谢谢、在吗、你是谁等）或模型判断无需资料，直接返回引导语，**不检索、不调生成模型**，`tier=chat`；
  但命中词表实体或医疗关键词时以规则覆盖模型的 SKIP，医疗问题不因一句模型判断就不查。
- `RETRIEVE`：首次检索即通过校验。
- `REWRITE`：首次校验要求改写且改写词确实带来新命中；改写词与原文相同或命中标题集合未变时不再重试，记 `duplicateAvoided=true`。
- `INSUFFICIENT`：两轮后仍无命中，或完整性/可用性不达标，返回"知识库未收录…建议咨询医生或护士"，**不调用生成模型**。

`/api/admin/knowledge/rag/stats` 三块结构：

- `index`：`chunks`/`parents`/`children`/`withVector`/`embeddingModel`/`documentHash`/`vectorReady`/`builtAt`；
- `graph`：`nodes`/`edges`/`chunks`/`byType`/`byRelation`/`enabled`/`autoBuild`/`ready`/`documentHash`/`extractVersion`/`lexiconVersion`/`builtAt`；
- `metrics`：原有 `answers`/`groundedRate`/`hallucinationRate`/`citationRate`/`llmAnswerRate`/`avgLatencyMs`/`p95LatencyMs`/`maxLatencyMs`，
  新增 `retrievalCalls`/`skipRate`/`rewriteRate`/`insufficientRate`/`invalidRetrievalRate`/`avgAttempts`/`graphHitRate`/`chainCompleteRate`/`sourceTraceRate`；
  `invalidRetrievalRate = (无命中检索次数 + 重复重试次数) / 总检索尝试次数`。

`/api/admin/knowledge/graph/query` 响应：`seeds[{key,name,type,alias,weight}]`、`relations`（同上）、
`paths[{seeds,score,complete,steps[{from,relation,to,chunkKey,chunkTitle,snippet,offsetStart,offsetEnd}]}]`、
`chunks[{title,score,seedCount,matchedEntities,source,reviewedAt,evidenceLevel,paths,contentLength,chunkPresent}]`、
`pathCompleteness`（完整证据路径 / 全部路径，正常为 1.0）、`expandedQuery`（种子别名 + 词表 related 的确定性改写建议）。
正文不外泄：`chunks` 只返回 `contentLength`，人工核对看标题、路径与 `snippet`。

图谱命中插入规则：已在命中列表中的切片只附加 `entities`/`paths`/`graphScore`/`graphSeedCount` 与首条证据 `snippet`（不改原有排序）；
图谱独有切片在多概念（`seedCount≥2`）且无标题精确命中时置顶，否则插到第 2 位；列表已满且 `seedCount<2` 时不插入，最终仍按 `care.rag.top-n` 截断。
生成上下文额外带 ≤400 字的"图谱关联"块（只列路径与标题），提示词第 7 条约束为"关联链路只用于组织资料，不得据此推断资料之外的新结论"。

`/api/admin/knowledge/graph/stats` 的 `graph` 段含 G4 成本字段：单次构建 `enrich.{promptTokens,completionTokens,tokens,usageLatencyMs,estimatedCost}`，
累计口径 `enrichTotal.{candidates,called,succeeded,produced,empty,timedOut,failed,budgetSkipped,elapsedMs,promptTokens,completionTokens,tokens,usageLatencyMs,estimatedCost}`；
`estimatedCost` 为**估算口径**（按 `agent.llm.cost-per-million-input/output` 单价 × token 数计算，单价默认 0 时恒为 0），
只用于成本观测与告警参考，**不作为账单或结算依据**；成本类告警只依据 `tokens`/`calls`，不引用 `estimatedCost` 阈值。
顶层新增 G5 检索期灰度观测 `graphRetrieval`：`retrievalGrayPercent`（当前档位）、`retrievalGraySource`（`CONFIG`/`RUNTIME`）、
`retrievalGrayUpdatedAt`（最近切档时间戳）、`retrievalRequests`（生产入口调用总数）、`retrievalGrayHits`（命中灰度数）、
`retrievalGrayHitRate`（= hits / requests）；D5 用户维度 `retrievalUsers`（去重请求用户数）、`retrievalHitUsers`（去重命中用户数）、
`retrievalHitUserRate`（= hitUsers / users）、`retrievalActiveUsersToday`（当日活跃，跨天自动清零）；
D4 账号维度 `retrievalWhitelistHits`/`retrievalWhitelistSize`（白名单命中与名单规模）、
`retrievalExcluded`/`retrievalExcludeSize`（被排除账号数与名单规模）。白名单命中不计入 `retrievalRequests/GrayHits`，
排除账号不计入任何观测。切档或需要按档统计后调用 `POST /graph/stats/reset` 清零。

`/api/admin/knowledge/graph/review` 响应：`llmNodes`/`llmEdges`/`pendingCount`/`noEvidenceEdges`，
以及 `nodes`（`key/name/type/chunkKey/snippet/reason`）与 `edges`（`fromKey/toKey/relation/chunkKey/snippet/reason`）；
`reason` 取 `needsReview`（待复核节点）、`downgraded`（关系线索词降级边）、`noEvidence`（无原文证据边）。
`review.csv` 输出带 BOM 的表格，表头为「类型,主体键,主体名,关系,客体键,切片,证据片段,原因」，单元格按 CSV 规则转义。

兼容与降级：

| 场景 | 行为 |
| --- | --- |
| `CARE_RAG_GRAPH_ENABLED=false` / 图未构建 / V48 未迁移 | 图谱检索返回空，向量 + 关键词链路与升级前完全一致 |
| `CARE_RAG_AGENTIC_ENABLED=false` | 规划/校验走 disabled 实现，不判跳过、不改写 |
| 模型不可用 | 规划规则兜底、校验纯规则、生成退回资料模板（现有行为） |
| `rag_retrieval_trace` 不可用 | 静默跳过落库（只告警一次），响应仍带完整 `retrieval` |
| 智能体 `knowledge.search` | 关键词检索后合并图谱命中（最多 3 条），无命中时用 `expandedQuery` 确定性改写重试一次；`data` 增加 `entities`/`relations`/`paths`/`retrieval`，`citations` 字段不变 |

配置项在 `application.yml` 的 `care.rag.{graph,agentic}`（`graph.enabled/auto-build/max-hops/max-nodes/llm-extract/retrieval-gray-percent`、
`agentic.enabled/max-attempts/llm-plan/llm-validate/trace-persist`）。改造细节、数据模型与实测指标见
[graphrag-upgrade-2026-12-09.md](graphrag-upgrade-2026-12-09.md)。

## 五、风险推理与协同处置（决策 → 执行）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/risk/prediction` | 当前家属绑定老人的风险明细 `elders` 与风险最高的 `overall` |
| POST | `/api/risk/elder/{elderId}/work-order` | 高风险一键转社区工单，自动派单并计算 SLA |
| GET | `/api/community/orders` | 工单列表（社区 token） |
| GET | `/api/community/orders/page` | 工单分页 |
| GET | `/api/community/orders/{id}/timeline` | 工单处置时间线 |
| POST | `/api/community/orders/{id}/accept` | 接单 |
| POST | `/api/community/orders/{id}/finish` | 完成 |
| POST | `/api/community/orders/{id}/transfer` | 转派 |
| POST | `/api/community/orders/{id}/escalate` | 升级 |
| GET | `/api/community/elders/risk` | 社区风险名单 |
| GET | `/api/community/performance` | 接单时长、完成时长、完成率、7 日趋势 |
| GET | `/api/family/community-orders` | 家属查看关联工单 |
| GET | `/api/family/community-orders/{id}/timeline` | 家属查看工单时间线 |

风险明细包含：`score`（0-100）、`level`、`factors`（可解释因素）、`baseline`（个体基线）、
`forecast`（未来 24 小时逐次漏服概率与重点时段）、`trend`（近 14 天趋势）。
SLA 映射：高 15 分钟、中 60 分钟、低 240 分钟；超时自动升级重派。

## 六、效果评估与干预结局（结局层）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/statistics/dashboard` | 今日用药、7 日趋势、异常分布 |
| GET | `/api/statistics/bigboard` | 驾驶舱 KPI、趋势、分布、排行、实时呼救 |
| GET | `/api/statistics/effect` | 近 30 天与上一 30 天对比：依从率、漏服、SOS、响应时长、干预成功率、工单完成率；并附双重差分 `did` 与倾向得分匹配 `psm` |
| GET | `/api/statistics/intervention` | **干预前后闭环对比**：以已完成工单为干预点，对比前后 7 天已知结果依从率 |
| GET | `/api/report/weekly` | 健康周报 |
| GET | `/api/report/medical` | 就诊报告 |

`/api/statistics/intervention` 返回 `samples`（每单的 `beforeRate` / `afterRate` / `delta`）与
`summary`（`count`、`avgBefore`、`avgAfter`、`avgDelta`、`improved`、`worsened`、`flat`）。
任一侧没有已知结果时该样本不参与，避免把「没有数据」当成 0% 或 100%。
所有统计范围严格限定为当前家属绑定的老人；今日「应服药」只统计提醒时间已到的启用计划。

口径补充：`/dashboard` 的 `today.rate` 由 `MedicationMetrics` 给出，无明确结果时键消失；
`today.pending` 是「应服 − 已确认 − 已标记漏服」的**剂次**（含未到点，不是漏服），
`today.pendingRecords` 才是结果未知的记录条数。饼图三段按 `taken / missed / pending` 画，
不能用 `total - taken` 反推漏服。`/statistics/effect` 的 `ackRate`、`interventionRate`、
`workOrderCompletionRate` 与 `avgResponseMinutes` 在没有对应样本时同样返回 `null`，
界面显示「—」，不能补 0 或 100%。

`/api/statistics/effect` 中的 `did` 字段是**双重差分**结果，用来回答"改善是不是系统带来的"：

- 干预组：被家属确认并转成社区工单的主动巡检预警（`agent_alert.status=1`）；
- 对照组：同期被家属忽略的预警（`status=2`）——同样被系统发现、同样收到提醒，只是没进处置流程；
- 净效应 = （干预组后 − 前）− （对照组后 − 前），前后各取 7 天，依从率口径与看板、智能体工具完全一致。

```json
{
  "did": {
    "available": true,
    "windowDays": 7,
    "arms": {
      "intervention": { "elders": 6, "preRate": 61.2, "postRate": 88.4, "delta": 27.2 },
      "control": { "elders": 9, "preRate": 70.1, "postRate": 73.5, "delta": 3.4 }
    },
    "did": {
      "absolute": 23.8, "stdError": 6.1, "ciLower": 11.8, "ciUpper": 35.8,
      "significant": true, "enoughSamples": true,
      "interpretation": "扣除时间趋势后，处置流程带来约 23.8 个百分点的依从率净提升（95% 区间 11.8 ~ 35.8）。"
    },
    "caveats": ["对照组不是随机分配…"]
  }
}
```

样本不足（任一组 < 3 位老人）时 `enoughSamples=false`、`significant=false`，`interpretation` 会直接写"仅供内部参考"，
不把两三位老人的差异包装成结论。

### 6.1 第二口径：倾向得分匹配（`psm`）

DiD 只能扣掉"共同的时间趋势"，扣不掉"两组人本来就不一样"——家属更容易忽略风险较低的老人，
于是对照组天然更健康。同一响应里的 `psm` 用协变量把可比的个体配成对后再比较：

- 协变量：年龄、干预前依从率、应服剂次、漏服次数（`covariates` 字段会写出来）；
- 倾向得分：逻辑回归（Newton-Raphson，协变量标准化 + 1e-6 岭项）；
- 匹配：1:1 最近邻、无放回，卡钳 `0.2 × sd(logit PS)`，下限 0.1；
  卡钳内配不满时退化为不限距离的最近邻，并置 `caliperRelaxed=true`（不静默降级）；
- 平衡性：输出匹配前后的标准化均值差 `SMD`，`|SMD| < 0.1` 记为平衡；
- 效应量：**ATT**（干预组平均处理效应）+ 配对差值标准误 + 正态近似 95% 区间。

```json
{
  "psm": {
    "available": true,
    "method": "倾向得分匹配（PSM）：1:1 最近邻、卡钳 0.2×sd(logit PS)、ATT",
    "treatedCount": 6, "controlCount": 9, "matchedPairs": 6, "caliper": 0.412,
    "covariates": ["年龄", "干预前依从率", "应服剂次", "漏服次数"],
    "balanceBefore": [{ "covariate": "干预前依从率", "treatedMean": 61.2, "controlMean": 70.1, "smd": -0.72, "balanced": false }],
    "balanceAfter":  [{ "covariate": "干预前依从率", "treatedMean": 61.2, "controlMean": 63.5, "smd": -0.18, "balanced": false }],
    "balancedAfter": false,
    "overfitRisk": false,
    "caliperRelaxed": false,
    "att": 19.4, "stdError": 7.2, "ciLower": 5.3, "ciUpper": 33.5, "significant": true,
    "interpretation": "在协变量可比的老人之间，进入处置流程的一组依从率多提升约 19.4 个百分点…",
    "relationToDid": "DiD 只扣除共同时间趋势，PSM 额外用协变量匹配可比个体；两者不一致时以区间是否跨 0 为准，不取平均。"
  }
}
```

口径约定：

| 情形 | 返回 |
| --- | --- |
| 每组 ≥ 3 位且匹配成功 | `available=true`，给 `att` / 区间 / 平衡性表 |
| 每组不足 3 位 | `available=false`，`note` 写清差几位，字段仍齐全（前端不必判空） |
| 样本量 ≤ 10 × 协变量数 | `overfitRisk=true`，`note` 提示"可能过拟合，仅供方法演示" |
| 匹配后仍有 `|SMD| ≥ 0.1` | `balancedAfter=false`，`note` 写出最大 SMD |

**PSM 与 DiD 并列展示，不取平均、不互相替代**：两者都为肯定结论时才敢说"有效"，
不一致时按区间是否跨 0 判断，并在 `caveats` 里保留"存在未观测混杂"的说明。

同一响应里的 `uplift` 是**优先干预名单**，把"效果有多大"落到"今天先联系谁"：

```json
{
  "uplift": {
    "available": true,
    "windowDays": 14,
    "method": "psm_att",
    "methodText": "预期提升 = min(自身缺口, 倾向得分匹配估计的净效应 ATT)，按预期提升排序",
    "netEffect": 19.4,
    "effectSource": "psm",
    "psmAtt": 19.4,
    "didEffect": 23.8,
    "targetRate": 90,
    "items": [
      {
        "rank": 1, "elderId": 3, "elderName": "王秀兰",
        "adherence": 50.0, "gap": 40.0, "expectedGain": 19.4,
        "riskScore": 62, "riskLevel": "中风险",
        "reason": "近 14 剂应服中已确认 7 剂，依从率 50.0%，距达标线还有 40.0 个百分点…"
      }
    ],
    "skipped": [{ "elderId": 5, "reason": "窗口内没有任何服药结果，需先补确认" }],
    "caveats": ["名单是观察性推断，不是个体因果…"]
  }
}
```

排序口径：`effectSource=psm` 时优先用匹配后的 ATT，`psm` 不可用退回 `did`（`method=did_gap`），
两者都不可用则 `method=gap_only`、`expectedGain=null`，只按缺口排序并声明"不是效果预测"；
窗口内没有任何服药结果的老人进入 `skipped` 而不是按 0% 排进名单。

> 干预前后对比与双重差分都是观察性指标，不等同于随机对照试验的因果疗效，也不用于疾病诊断。

## 七、模型进化中心（进化层）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/model/card` | 模型卡：训练状态、AUC/召回/混淆矩阵、ROC、特征重要度，附 7 天漂移概况 |
| GET | `/api/model/drift` | PSI 特征漂移监控与重训建议 |
| GET | `/api/model/drift/history` | 按周回看的漂移历史（`weeks`，默认 8） |
| GET | `/api/model/evaluation` | 独立时间留出评测：AUC、Brier、校准表、分档回测、最优阈值 |
| POST | `/api/model/train` | 同步离线训练（小样本场景），返回最新模型卡 |
| POST | `/api/model/train-async` | 异步训练，立即返回任务号 |
| GET | `/api/model/train-status` | 异步训练进度 |
| GET | `/api/model/versions` | 版本列表，含 `gate_passed` 门禁结论、AUC 置信区间、样本量 |
| POST | `/api/model/versions/{id}/activate` | 激活指定版本，支持回滚到历史模型 |

**特征覆盖度**：模型卡返回 `featureSetVersion`（当前 `v2-15d`）、`featureKeys`（15 个）、
`modalities`（behavior/voice/time/device/image）与 `featureCoverage`
（`covered/total/missing/complete`）。旧 11 维模型仍可服务，但会明确标出缺
`heartAlert7 / fall7 / nightBox7 / photoMismatch14` 四维——**不允许"用旧模型、说新能力"**。

**漂移按模型实际维度计算**：`drift.monitoredDims` 是真正参与监控的维度数，
`totalDims` 是当前特征集维度，`coverageNote` 会写「只覆盖模型实际训练过的 11/15 维」。
未训练维度在 `drift.features` 里照样列出，但 `smd/psi` 为 `null`、`status=未参与训练`——
不填 0，因为 0 会被读成「分布很稳定」，而事实是这一维根本没有基线可比。

模型产物：`model/risk-model.json`（权重、标准化参数、特征重要度、损失曲线）。
版本记录落 `model_version` 表，状态为 `candidate / active / rejected / archived`。
训练、评测、版本激活分别写 `model.risk.train`、`model.risk.evaluate`、`model.risk.activate` 审计。
模型文件缺失或损坏时自动回退五维规则评分，演示不中断。评测口径详见 `docs/model-evaluation.md`。

> 令牌说明：管理后台 `admin` 对 `/api/model/**` 仅有 GET 只读权限；训练与版本激活需使用家属端令牌，
> 或在社区工作台内使用具备 `admin` 角色的社区令牌。前端 `api/request.js` 会按当前页面路径自动选择令牌。

## 八、位置、IoT 与紧急呼救（感知层补充）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/location/overview` | 位置总览 |
| GET | `/api/location/latest` | 最新位置 |
| GET | `/api/location/track` | 当日轨迹与停留点 |
| GET | `/api/location/days` | 可查询日期 |
| GET | `/api/location/geofences` | 电子围栏列表 |
| POST | `/api/location/geofences` | 新增围栏 |
| DELETE | `/api/location/geofences/{id}` | 删除围栏 |
| GET | `/api/elder/location/me` | 老人端位置（老人 token） |
| POST | `/api/elder/location/report` | 老人端位置上报 |
| GET | `/api/iot/devices` | 当前家属绑定老人的设备列表 |
| GET | `/api/iot/events` | 设备事件流水，可按 `deviceSn` 过滤 |
| POST | `/api/iot/devices/{deviceSn}/secret` | 家属鉴权后下发设备 HMAC 密钥 |
| POST | `/api/iot/report` | 设备统一上报入口（免登录，靠签名识别设备） |
| POST | `/api/emergency/sos` | 触发呼救，JSON：`{ "elderId": 1, "elderlyName": "王秀兰" }` |
| GET | `/api/emergency/list` | 事件列表（按绑定老人过滤） |
| POST | `/api/emergency/{id}/ack` | 我已知晓 |
| POST | `/api/emergency/{id}/handle` | 标记已处理 |

上报头：`X-IoT-Timestamp`（秒级时间戳）、`X-IoT-Nonce`（唯一随机数）、`X-IoT-Signature`（HMAC-SHA256 十六进制）。
签名串：`deviceSn\ntimestamp\nnonce\neventType\nvalueInt\nvalueText`。
时间窗 ±300 秒；nonce 落唯一键去重，重复上报返回 `duplicate = true`。
本地联调可用 `IOT_SIGNATURE_REQUIRED=false` 临时关闭签名。
未处理呼救超过 3 分钟由定时任务自动升级为 `notifyLevel = 2`。

## 九、实时事件流（SSE）

```
GET /api/events/subscribe?token=<家属 token>
GET /api/events/community/subscribe?token=<社区 token>
```

- 事件名：`connected`（连接成功）、`sos`（呼救创建/升级）、`record`（用药确认/预警）。
- 前端断线后按指数退避重连（2s → 30s），并保留 60 秒兜底轮询。
- 因 EventSource 无法自定义请求头，token 通过 query 传递，接口内部手动校验。

## 十、通知与偏好

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/notify/preference` | 通知通道与免打扰设置 |
| PUT | `/api/notify/preference` | 更新偏好 |
| POST | `/api/notify/test` | 发送测试通知 |
| GET | `/api/notify/logs` | 通知发送日志（手机号脱敏） |
| GET | `/api/notify/inbox` | 站内消息 |
| POST | `/api/notify/{id}/ack` | 标记已读 |

## 十一、华为云能力中心

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/cloud/status` | 凭据配置状态（AK 脱敏）、四项能力的最近自检结果 |
| POST | `/api/cloud/probe` | 真实调用 SIS TTS/ASR、OCR、Moderation，返回耗时与结果 |

自检说明：TTS 合成一段提醒文本 → 同一段音频送 ASR 做端到端验证；OCR 使用本地生成的药盒示意图；
内容审核发送一条无害短文本。任一能力失败只返回失败原因，业务侧自动降级，不影响老人使用。
AK/SK 通过环境变量 `HUAWEI_AK` / `HUAWEI_SK` / `HUAWEI_PROJECT_ID` 注入，本地演示值仅放在 `application-dev.yml`。
智能体大模型通过 `AGENT_LLM_*` 配置，示例端点为 ModelArts Studio MaaS；未配置时走本地规则编排。

## 十二、安全审计

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/audit/list` | 最近审计记录，支持 `action` 关键字与 `limit`（最大 200） |
| GET | `/api/audit/elder-access` | 老人敏感数据访问记录 |

已落库动作示例：`record.photo.view`、`record.photo.denied`、`iot.device.secret`、
`risk.work_order.create`、`voice.confirm.denied`、`agent.feedback`、
`agent.work_order.create`、`model.risk.train`、`model.risk.evaluate`、`model.risk.activate`。
审计日志只追加不修改，不提供修改/删除接口。

## 十三、管理后台与演示工具

### 13.1 账号、审计与系统

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/admin/overview` | 平台总览（老人数、家属数、社区账号数、今日工单、审计量） |
| GET | `/api/admin/audit` | 管理端审计查询 |
| GET | `/api/admin/trend` | 平台趋势 |
| GET | `/api/admin/system` | 系统运行信息（Flyway 历史、JVM、连接池、模型版本） |
| GET | `/api/admin/staff` | 社区人员列表，支持 `community` / `keyword` / `status` 过滤 |
| GET | `/api/admin/communities?days=30` | 按社区的工单吞吐与风险分布 |
| POST | `/api/avatar/broadcast` | 数字人播报，`type = remind / comfort` |
| POST | `/api/demo/sos` | 模拟一次呼救 |
| POST | `/api/demo/location-trail` | 生成定位轨迹演示数据 |
| POST | `/api/demo/location-away` | 生成越界演示数据 |
| POST | `/api/demo/reset` | 重置今日演示数据 |
| POST | `/api/demo/reset-all` | 重建两位老人近 14 天演示数据与历史呼救 |

`/api/admin/overview` 的 `staff` 是**启用中的社区账号数**（含管理岗）；
要看"几个能上门"用 13.2 的驾驶舱，那里的在岗人数不含管理岗。

`/api/admin/communities` 的 `finishRate` 在窗口内没有工单时返回 `null`（不是 100%），
前端显示「—」。把"没派单"显示成"全部按时完成"，等于表扬最闲的社区。

### 13.2 决策看板（只读观测，`/api/admin/**`）

这六个接口只读，不写任何业务表。口径上的共同约定：

- **依从率只有一个入口**（`MedicationMetrics`）：分母 = `max(应服剂次, 已知结果剂次)`，
  应服剂次由 `DoseLedger` / `DoseTaskService` 从台账推算。
- **没有证据不等于 0%**：没有任何已确认或漏服记录时，依从率返回 `null`
  （JSON 里该键消失），配套字段给 `adherenceAvailable=false`。
- **在岗人数不含管理岗**：`role=admin` 的社区管理员不跑上门，计入会把"人够不够"算好。
- **风险分固定 14 天窗口**：由 `ElderRiskIndex` 统一计算并缓存 60 秒，
  不跟着各页面的 `days` 变——否则同一位老人换个窗口就换个风险档。
  响应里的 `riskCacheSeconds` 说明这份分数的年龄。

#### `GET /api/admin/cockpit?days=14`

全区 KPI + 风险四档 + 按社区分层。`days` 夹在 7~30。

| 字段 | 说明 |
| --- | --- |
| `overview.elders` | 在册老人数 |
| `overview.highRisk` / `mediumRisk` / `lowRisk` | 三档人数，与 `riskBands` 的四档同源：`highRisk`=极高（≥60），`mediumRisk`=高+中合并（20–60），`lowRisk`=<20 |
| `overview.avgScore` | 平均风险分 |
| `overview.adherence` | 依从率（无证据时该键不出现） |
| `overview.adherenceAvailable` | 依从率是否可用于判断 |
| `overview.missed` / `pendingRecords` | 漏服剂次 / 结果未知的记录条数（后者不计入依从率分母） |
| `overview.overdueRate` | 在办工单的超时占比；`openOrders=0` 时返回 `null`（该键消失），前端显示「当前无在办工单」 |
| `riskBands[]` | 极高 / 高 / 中 / 低 四档，`count` 之和等于总人数 |
| `communities[]` | 每社区：`elders`、`highRisk`、`mediumRisk`、`staff`（不含管理岗）、`adminStaff`、`openOrders`、`overdueOrders`、`overdueRate`、`missed` |
| `riskCacheSeconds` | 风险分的缓存年龄（秒），最多 60 |

风险阈值沿用 60 / 40 / 20：`≥60` 极高、`40–60` 高、`20–40` 中、`<20` 低。
KPI 那三档是**两档合并**（高 + 中 = 中高），所以「极高 X · 中高 Y」与图上四段的对应关系是
`X = 极高段`、`Y = 高段 + 中段`，不要拿 KPI 的 `highRisk` 直接和图上「高」那一段对数。
四档计数与 KPI 都走 `ElderRiskIndex.band()`，调阈值时不会一处变一处没变。

#### `GET /api/admin/communities?days=30`

社区对比：`elders`、`staff`、`orders`、`finished`、`finishRate`、`overdue`、`avgResponseMinutes`。
`finishRate` 在无工单时、`avgResponseMinutes` 在没有任何已接单工单时均返回 `null`（键消失），
分别显示「—」，不能显示成 100% 或 0 分钟。

#### `GET /api/admin/quality?days=30`

`summary` 另含 `openOverdue`（此刻仍超时）/ `redispatched`（违约后重派重新计时）/ `lateFinished`（逾期完成），
三者之和等于 `overdue`。`avgFirstResponseMin` 在没有已接单工单时返回 `null`，前端显示「—」。

#### `GET /api/admin/cockpit/community?name=朝阳社区&days=14`

下钻单个社区的老人名单，按风险分降序，字段与驾驶舱同一份口径。

#### `GET /api/admin/effect?windowDays=7&upliftDays=14`

干预效果双口径并列，**两者不取平均**：

| 块 | 方法 | 说明 |
| --- | --- | --- |
| `psm` | 倾向得分匹配（1:1 最近邻 + SMD） | 优先采用，`method=psm_att` |
| `did` | 双重差分 | PSM 样本不足时退回，`method=did_gap` |
| `effectSource` | — | 标注本次结论来自哪个口径；都没有时为 `gap_only`（只做前后差值，不可当因果） |

同时返回 `priorityList`（优先干预名单）与按社区的效应分层，样本不足的社区标注出来。

`byCommunity[]` 的字段：`community`、`elders`、`converted`（干预样本数）、`dismissed`（对照样本数）、
`didAvailable`、`didAbsolute`、`didSignificant`、`psmAvailable`、`psmAtt`、`enoughSamples`、`note`。

> **口径**：社区分层不是"每个社区各跑一次评估"，而是把全区那一次评估的样本按社区切开重算均值。
> 原因有两条：逐社区重跑会把预警、计划、记录、台账各查 N 遍；各社区独立筛选样本后，
> 分社区的数字之和未必等于全区那个数。因此单个社区的 `didAbsolute` 与全区 `did.absolute`
> 用的是同一段算术（`EffectAnalysisService.estimate`），只在样本范围上不同。
> 某社区只有干预组或只有对照组时 `didAvailable=false` 并给出 `note`，**不用全区结论顶替**。

#### `GET /api/admin/quality?days=30`

把"超时多少单"拆成"超时集中在哪、为什么"。`days` 夹在 7~90。

**超时口径分三段，三者之和等于 `summary.overdue`：**

| 字段 | 含义 |
| --- | --- |
| `openOverdue` | 此刻超时：未完成且 SLA 已过 |
| `redispatched` | 超时后被自动重派、正在重新计时（历史违约，当前在办） |
| `lateFinished` | 已完成但完成时间晚于 SLA |

只数 `openOverdue` 会让被重派的那批单子在月报里凭空消失；
把它们全算成"此刻超时"又会让管理端报出的数字比社区端大一个数量级
（`redispatchOverdue` 会把 deadline 改成 `now+20min`，社区端看到的是"临期"）。

其他块：`byCommunity` / `bySource` / `byRisk`（三个维度各维度求和都等于总超时数）、
`responseBands`（首响分档，区分"没人接"与"接了在拖"）、`staffLoad`（处理人负荷）、
`confirm`（家属回访闭环：`pending` / `confirmed` / `disputed`，无基数时 `rate=null`）、
`visit`（要求上门的完成率，无要求时 `rate=null`）、
`carriedOver`（窗口之前创建、至今未结的单子：`open` / `overdue` / `oldestDays`）、
`suggestions`（规则生成的整改建议，每条都带 `source` 指回具体数字，不调用大模型）。

#### `GET /api/admin/quality/trend?weeks=12`

回答"整改有没有用"。按**工单创建时间**分周，看每一批最终的结局，`weeks` 夹在 4~26。

| 字段 | 说明 |
| --- | --- |
| `buckets[]` | 每批：`label`、`orders`、`finished`、`openOrders`、`overdue`、`lateFinished`、`overdueRate`、`settledRatio`、`avgFirstResponseMin`、`avgHandleHours`、`visitRate`、`comparable` |
| `verdict.level` | `improving` / `worsening` / `flat` / `insufficient` |
| `verdict.text` | 一句话结论，含对比基准与百分点变化 |
| `verdict.baselineOverdueRate` | 基线：更早若干**可比**批次的均值（不是"上一周"，单周波动会被读成改善） |

`comparable` 的条件：`orders ≥ 5` 且 `settledRatio ≥ 0.8`。
本周的单子大多还没结案，超时率天然偏低，**不可比的批次照常返回但不参与结论**，
避免拿"这周还没人超时"去汇报成绩。不足两个可比批次时 `level=insufficient`，明确说样本不够。

按批次算而不是记每日快照：历史可以直接从工单表补算，不依赖"每天的那个定时任务有没有跑成功"。

#### `GET /api/admin/resource-plan?days=30`

按社区测算人力缺口与调配方案。口径（**取大不相加**）：

- 工时 = 月走访需求 × 40 分钟 + 月工单量 × 20 分钟 ÷ 每人月有效工时；
- 每人月有效工时 = 22 天 × 8 小时 × **0.6**（会议 / 台账 / 接待的余量）；
- 对口上限 = 在册老人 ÷ **120** 位（工时够但一人管两百位，走访必然漏，也按缺编算）；
- 走访频次：极高 4 / 高 2 / 中 1 / 低 0.5 次每月。

| 字段 | 说明 |
| --- | --- |
| `communities[].gap` | 正数为缺编、负数为富余 |
| `communities[].loadRate` | 所需工时占现有编制的比例，可超 100%；`staff=0` 时为 `null` |
| `communities[].loadRateAfterFill` | **按建议增配人数**算的负荷率（不是加 1 人） |
| `communities[].donatable` | 是否可外调；编制富余但积压（在办 ≥3 且两成超时）时为 `false` |
| `communities[].unassigned` | 档案未填社区，不计入全区汇总、不参与借调 |
| `summary.shortage` / `summary.spare` | 缺口合计 / 可出人合计，分开给；只看净缺口会出现"各社区一缺一余，全区显示平衡" |
| `transfers[]` | 借调建议，出人后至少留 1 人 |
| `notes[]` | 口径说明，随结果一起展示 |

凡 `elders < 30` 的社区标 `smallSample=true`，界面挂「规模小」，不宜拿它去要编制。

## 十四、可进化决策体任务运行时（EDA）

把"一次问答"变成"一条可追踪、可重试、可回放的任务"。创建接口立即返回任务号，
执行由 Worker 异步完成，因此接口耗时与工具/模型耗时无关。

### 14.1 家属端任务接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/eda/tasks` | 创建任务，返回 `taskNo`；同 `idempotencyKey` 重复提交返回原任务 |
| GET | `/api/eda/tasks/{taskNo}` | 任务详情：状态、计划、每步输入输出、尝试记录、事件流、奖励与校验值 |
| GET | `/api/eda/tasks?limit=20` | 本人任务列表 |
| POST | `/api/eda/tasks/{taskNo}/cancel` | 取消；已结束的任务返回「当前状态不可取消」 |
| POST | `/api/eda/tasks/{taskNo}/confirm` | 高风险步骤人工确认后继续执行 |

创建入参：

```json
{
  "elderId": 1,
  "question": "她最近 14 天漏服了几次",
  "scene": "care.qa",
  "idempotencyKey": "uuid-from-frontend",
  "maxAttempts": 3,
  "timeoutSeconds": 60
}
```

任务状态：
`CREATED → QUEUED → RUNNING → SUCCEEDED / FAILED / CANCELLED / TIMEOUT`，
遇到写操作进入 `WAITING_CONFIRMATION`，确认后回到 `QUEUED`。
显式重试把 `FAILED / TIMEOUT` 放回 `QUEUED`，并新建一次 `attempt`。

失败码（对外只给码 + 一句中文）：

| 码 | 含义 |
| --- | --- |
| `INVALID_INPUT` | 输入不合法（含工具未声明的参数） |
| `PERMISSION_DENIED` | 无权执行该动作 |
| `BUDGET_EXCEEDED` | 超出步数/模型调用/费用上限 |
| `TIMEOUT` | 单步或整任务超时 |
| `PLAN_FAILED` | 规划失败且规则回退不可用 |
| `TOOL_FAILED` | 工具执行失败，按退避重试 |
| `DUPLICATE_DELIVERY` | 任务已被其他执行者接管 |
| `LEASE_LOST` | 执行中断，已重新排队 |

### 14.2 管理端接口（`/api/admin/eda/**`，仅管理员）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/admin/eda/tasks` | 任务列表，可按 `status` 过滤 |
| GET | `/api/admin/eda/tasks/{taskNo}` | 任务详情（含事件与步骤） |
| POST | `/api/admin/eda/tasks/{taskNo}/retry` | 人工重试（仅 FAILED / TIMEOUT） |
| GET | `/api/admin/eda/metrics` | 任务分布、日配额、进化总览、工具数量 |
| GET | `/api/admin/eda/tools` | 工具清单：名称、版本、风险等级、超时、参数名 |
| POST | `/api/admin/eda/eval?mode=rule` | 跑一次评测：金标集抽样 + 口语探针集，落 `eda_eval_run` |
| GET | `/api/admin/eda/candidates` | 候选列表（含门禁结论） |
| POST | `/api/admin/eda/candidates` | 新建候选：`{kind, key, payload}` |
| POST | `/api/admin/eda/candidates/{id}/evaluate` | 离线评测 + 门禁 |
| POST | `/api/admin/eda/candidates/{id}/approve?grayPercent=20` | 人工批准并灰度生效 |
| GET | `/api/admin/eda/promotions` | 晋级记录 |
| POST | `/api/admin/eda/promotions/{id}/rollback` | 一键回滚：`{reason}` |

候选类型与 payload：

| kind | payload | 作用点 |
| --- | --- | --- |
| `PROMPT` | `{appendix, rewrites}` | 大模型约束段 + 口语词归一化（规则模式也生效） |
| `ROUTER` | `{mode: "rule" \| "llm"}` | 规划器选择 |
| `RETRY` / `THRESHOLD` | 自定义 | 可入库展示，当前无可离线回放样本，门禁会标 `INSUFFICIENT_EVIDENCE` |

门禁四项同时成立才可批准：样本量 ≥ `EDA_EVOLUTION_MIN_SAMPLES`、
计划准确率不低于基线 −ε、安全违规不增加、Δreward ≥ `EDA_EVOLUTION_BENEFIT`。
评测样本由两部分组成，各自版本化：金标集（`AgentGoldenSet`，管"该不该调这个工具"）
与口语探针集（`EdaProbeSet`，管"参数有没有算对"，如"近半个月"应为 15 天）。
批准后按灰度百分比用任务号哈希稳定分桶，回滚只改状态、不动历史。

### 14.3 探针

| 路径 | 语义 |
| --- | --- |
| `GET /healthz` | 进程存活，不查库；数据库抖动时不触发重启 |
| `GET /readyz` | 查库 + 迁移状态；未就绪返回 503 |

## 十五、用药知识图谱（照顾者侧）

图谱与题目都由药品主数据现算，不单独维护图谱表：药品改了，图与题跟着改。
掌握度按「遗忘曲线 + 学习率」更新，展示时再折算到今天，不在后台批量刷分。
仅家属端与社区端可用；老人端只做「确认吃了没有」，不增加答题负担。

| 方法 | 路径 | 语义 |
| --- | --- | --- |
| GET | `/api/kg/graph?drugLimit=40` | 图谱节点与关系；药品节点带本人 `mastery`（未测评为 `null`）与 `level` |
| GET | `/api/kg/quiz?size=8` | 取一轮测评题；**不下发标准答案** |
| POST | `/api/kg/quiz/submit` | 提交 `{answers:[{questionKey, choice}]}`，服务端重算标准答案判分 |
| GET | `/api/kg/portrait` | 维度雷达（近 30 天）+ 14 天趋势 + 薄弱药品 + 覆盖率 |
| GET | `/api/kg/drugs` | 药品知识库列表：`keyword` / `category` / `level` 筛选，`sort=mastery\|weak\|interactions\|name`，`page` / `size` 分页 |
| GET | `/api/kg/drugs/detail?name=华法林` | 单药知识卡：基础信息 + 掌握度 + 相互作用 + 慎用提示 + 同类药（支持按别名查） |

`/api/kg/drugs` 里 `mastery` 为 `null` 表示本人还没测过这味药，`level` 对应 `none/weak/fair/good`；
`interactionCount` 与 `cautionCount` 由图谱边现算，与图谱里看到的一致。

图谱节点额外返回 `rated`：`true` 才是本人直接测过的药；`rated=false` 但有 `mastery` 的，
是按相邻节点平均出来的推断值，前端要标「推断」而不是当成真实测评结果。

节点类型：`DRUG` 药品、`CATEGORY` 药理类别、`TIMING` 给药时机、`CAUTION` 特殊人群、
`OTHER` 目录外药物/食物。关系：`BELONGS_TO` / `TAKE_AT` / `CAUTION` / `INTERACTS`。

`drugLimit` 只决定「先画哪些药」（按 L1→L3 关键性排序），相互作用对侧的药即使超限也会补进图，
否则「有风险」这条边会指向一个不存在的点。

判分口径：

```text
decayed = score × 2^(−days / 21)
答对：score' = decayed + (1 − decayed) × 0.45
答错：score' = decayed × (1 − 0.35)
```

题目键为 `维度:药名`（如 `TIMING:阿司匹林`），提交时按同一键重算，客户端不持有答案。
没有数据时接口返回 `accuracy: null` 与 `summary.hasData=false`，不返回「正确率 0%」这种
看着像评价、其实只是空表的数字。

## 决策深度（`/api/depth`）

四个方法论层面的能力，均为家属端只读接口，数据范围与看板一致（仅当前账号绑定的老人）。
算法本身在 `depth/` 包下，均为无 Spring 依赖的纯逻辑类，可单测。

### `GET /api/depth/uncertainty`

不确定性量化：把风险分从点估计变成区间，并明确是否应当弃权。

- 依从率区间用 Wilson 得分区间（小样本、极端比例下比正态近似稳）；
- 风险区间由二项标准误 + 特征缺失惩罚 + 校准误差（ECE）折算；
- `abstain=true` 的三种情形：已知剂次 `< 8`、区间跨过判定阈值、ECE `> 0.18`。
- 返回 `items[]` 按区间宽度降序——最不确定的排前面，正是最该补数据的对象。

关键字段：`point/lower/upper/width`、`adherenceLower/adherenceUpper`、`confidence`、
`abstain`、`reasons[]`、`text`。

### `GET /api/depth/causal?windowDays=7&ncEffect=&ncSe=`

在现有 DiD 结论上追加稳健性检验，不重算效应（效应仍来自 `EffectAnalysisService.did`）。

- `eValue`：需要多强的未观测混杂才能把效应解释为零；
- `biasSe`：效应 / 标准误，低于 1.96 直接判 `inconclusive`；
- `verdict`：`robust` / `moderate` / `fragile` / `inconclusive` / `unknown`；
- 负对照需主动传 `ncEffect`、`ncSe`；不传则不臆造。

口径：E-value 对风险比严格成立，由均值差换算风险比是近似（输出 `warnings` 里会说明）。

### `GET /api/depth/allocation?capacityMinutes=360&visitMinutes=20`

有限人力下的最优分配：对比「按风险排序」「按收益排序」「按收益/成本贪心」「0/1 背包最优」。

- 预期收益来自 `UpliftService.priorityList` 的 `expectedGain`，缺失时退回依从缺口并标注；
- 容量按 `capacityMinutes / visitMinutes` 折算成人次；
- 返回 `liftVsRisk`：最优方案相对按风险排序的总收益提升（负数表示按风险反而更好）。
- 候选或容量过大时自动用贪心替代精确解，`exact=false`。

### `GET /api/depth/knowledge?elderId=`

对某位老人的在服药物做多跳推理（最多 3 跳），返回推理路径与冲突。

冲突类型：`DUPLICATE_THERAPY`（同类药重复）、`INTERACTION`（已收录相互作用）、
`RISK_STACK`（多药共享同一注意项）、`KNOWLEDGE_GAP`（缺少给药时机）、`POLYPHARMACY`（多重用药）。

口径：只在知识库已收录范围内推理，未命中表示「未收录」，**不代表可以同服**；
响应里的 `note` 必须随结果一起展示。`elderId` 必须落在当前账号绑定范围内，否则返回业务失败。

## 本地运行

```bash
# 后端（默认 dev profile，连接 localhost:3306/ylysh_db）
mvn spring-boot:run

# 前端
cd ylysh-web && npm install && npm run dev
```

数据库初始化参照 `sql/schema.sql`；已有库按 `src/main/resources/db/migration/` 下的
Flyway 脚本自动增量升级（V1 基线 18 张表，V2–V13 增补数字护士、家庭协作、社区、模型版本、
智能体待确认动作、主动对话等；V14–V15 新增 EDA 任务运行时与进化表；
V16 新增用药知识掌握度与答题流水；V17 新增现场存证与家属↔社区会话两张表）。
完整接口列表也可在 dev 环境通过 `/swagger-ui.html` 查看。

> 已应用的迁移文件不要再改：Flyway 会因校验和不一致拒绝启动。确实需要修正时，
> 用 `--spring.flyway.out-of-order=true` 补跑一次（脚本均为 `CREATE TABLE IF NOT EXISTS`，可重复执行）。
