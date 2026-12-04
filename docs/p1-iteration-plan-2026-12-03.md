# P1 迭代详细任务规划方案

> 上游依据：[deepseek-reasoning-upgrade-2026-12-03.md](./deepseek-reasoning-upgrade-2026-12-03.md) 中明确标注为 P1 的建议项。
> 迭代代号：P1-REASONING-2026-12
> 迭代周期：10 个工作日（D1–D10），2 名后端并行，QA / PM / OPS 按阶段投入。
> 工时口径：1 人日 = 8 小时；估算用于排期，不作为对外交付承诺。
> 本文所有配置项、阈值、接口路径、验收标准均已定稿，执行阶段不再二次决策。

---

## 一、P1 建议项清单与排序

### 1.1 P1 条目溯源

上游文档中带 P1 标记的建议共 7 项，分为 3 个工作流：

| P1 编号 | 建议项 | 上游位置 | 工作流 |
| --- | --- | --- | --- |
| P1-1 | 压力触发压缩：token 估算 + 阈值 + 结构化摘要 | §7 P1.1、§3 #5 | A 长程上下文 |
| P1-2 | 先裁后摘：工具结果分级裁剪 + 上下文工具预算 | §7 P1.2、§3 #5 | A 长程上下文 |
| P1-3 | 重复调用升级提醒（第 3/5 次） | §7 P1.3、§3 #6 | B 循环韧性 |
| P1-4 | 工具 guidance 绑定可见性 | §7 P1.4、§3 #7 | C 工具可见性 |
| P1-5 | 未被消费的输入退回队列（失败补偿与重试） | §2.1 "后续 P1 的直接改造点" | B 循环韧性 |
| P1-6 | 未派发 / 未结算的工具调用补结果 | §2.1 "后续 P1 的直接改造点" | B 循环韧性 |
| P1-7 | 请求派生前置拦截（pre-step 等价能力） | §2.1 "后续 P1 的直接改造点" | B 循环韧性 |

### 1.2 价值 / 复杂度 / 依赖评估

评分：业务价值 1–5，实现复杂度 1–5（越高越难），依赖指必须先行完成的 P1 项。

| P1 | 业务价值 | 复杂度 | 依赖 | 可独立上线 | 综合排序 |
| --- | ---: | ---: | --- | --- | ---: |
| P1-3 重复调用升级提醒 | 4 | 2 | 无 | 是 | 1 |
| P1-4 工具 guidance 绑定 | 3 | 1 | 无 | 是 | 2 |
| P1-2 工具结果分级裁剪 | 4 | 2 | 无（接入依赖 P1-1a） | 是 | 3 |
| P1-7 请求前置拦截 | 4 | 2 | 无 | 是 | 4 |
| P1-1 压力触发压缩 | 5 | 4 | 无 | 是 | 5 |
| P1-6 未派发工具补结果 | 4 | 2 | P1-2 的消息装配 | 是 | 6 |
| P1-5 失败输入补偿与重试 | 3 | 3 | P1-7 的拦截结果 | 是 | 7 |

排序原则：先做低复杂度、可独立验证的快速收益项；再做上下文与压缩；最后做涉及异常路径与状态存储的韧性项。所有项都带独立开关，可单独回退。

### 1.3 迭代目标

| 目标 | 量化口径 |
| --- | --- |
| 长会话不丢关键上下文 | 12 轮、每轮 800 字的会话，压缩后估算 token ≤ 压缩前 60%，摘要四段齐全 |
| 工具结果不挤爆上下文 | 单工具观察值不超过该工具上限；整轮工具观察总量 ≤ 12000 字；完整数据仍在响应 `steps/evidence` |
| 循环可自愈 | 同一调用第 3/5 次出现建议性提醒；第 6 次仍由 `MAX_ROUNDS` 兜底 |
| 失败不丢问题 | 未产出答复的失败请求 100% 记录待重试项；重试最多 2 次；成功即清除 |
| 工具调用配对完整 | 任何失败路径下，`assistant.tool_calls` 中每个 id 都有对应 `tool` 消息 |
| 非法输入不进入模型 | 空问题、超长、纯注入指令在 preflight 阶段拒绝，0 次 LLM 调用 |
| 可见性一致 | 未下发的工具，其 guidance 不出现在任何模型输入中 |

---

## 二、任务拆解

> 任务编号 T01–T14；每个任务均包含输入、输出、实现要点、验收标准、工时、角色、依赖。
> 所有新增配置默认值均为最终值，不再在开发中调整。
> 合计 15.5 人日（按任务工时相加）。角色负载：BE1 约 5.5 人日、BE2 约 7.0 人日、QA 约 2.75 人日、PM 约 1.0 人日、OPS 约 0.5 人日；T01/T14 为多人协作，存在少量重叠。

### T01 基线固化与测试夹具

| 项 | 内容 |
| --- | --- |
| 目标 | 固化改造前基线，建立本轮评测与回归的统一入口 |
| 输入 | 当前分支代码、`docs/evaluation/baseline-report.json`、662 条测试基线 |
| 实现要点 | 1. 运行 `scripts/agent-baseline/run.ps1` 生成基线；2. 记录 commit、测试数、9 项门禁值；3. 准备 12 轮长会话、5 工具重复、4 类非法输入的测试夹具 |
| 输出 | 基线记录写入本文附录 A；测试夹具进入 `src/test/resources/p1/`；详细任务清单见 [T01 开发任务清单](./t01-baseline-fixtures-tasks-2026-12-03.md) |
| 验收标准 | 1. 基线 9 项门禁 `failedGates=0`；2. 全量测试 662 通过、2 跳过；3. 夹具可被单测直接读取，不依赖网络与数据库 |
| 工时 | 0.5 人日 |
| 角色 | QA 主责，BE1/BE2 配合 |
| 依赖 | 无 |
| 完成定义 | 基线文件与夹具提交，TL 确认 |

### T02 P1-3 重复调用升级提醒

| 项 | 内容 |
| --- | --- |
| 目标 | 模型连续用相同参数调用同一工具时，在第 3、5 次给出建议性提醒，不阻断合法重试 |
| 输入 | `toolName`、规范化参数签名、本请求内重复计数 |
| 实现要点 | 1. 新增纯类 `AgentRepeatCallGuard`：`record(signature)` 返回 `Optional<String>`，阈值固定 `[3,5]`；2. 计数按请求隔离（每次 `chat` 新建），成功/失败调用都计数；3. `CareAgentService.runWithTools` 在重复观察结果之后追加一条 `system` 消息；4. 提醒文案固定见 2.1；5. 不影响 `AgentToolCallGuard` 现有的结果复用逻辑 |
| 输出 | `AgentRepeatCallGuard.java`；`CareAgentService` 注入点；单测 `AgentRepeatCallGuardTest`（5 条） |
| 验收标准 | 1. 第 2 次重复无提醒；2. 第 3 次恰好 1 条提醒；3. 第 5 次再 1 条；4. 第 6 次不再新增；5. 新请求计数归零；6. 提醒不改变工具结果、不阻断调用 |
| 工时 | 1.0 人日 |
| 角色 | BE2 |
| 依赖 | 无 |
| 开关 | `care.agent.guard.repeat-reminder-enabled=true` |
| 完成定义 | 单测 + 代码评审通过 |

**2.1 提醒文案（定稿）**

- 第 3 次：`你已连续第 3 次用相同参数调用 {tool}。先检查上一次结果，再决定是否换方法或直接收尾。`
- 第 5 次：`同一调用已重复 5 次且没有新结果。不要再用相同参数调用；改用其他工具或参数，或基于现有证据回答并说明缺什么。`

### T03 P1-2 工具结果分级裁剪策略

| 项 | 内容 |
| --- | --- |
| 目标 | 按工具类型设定观察值上限，避免单条大结果挤占上下文 |
| 输入 | 工具名、原始结果文本 |
| 实现要点 | 1. 新增 `AgentObservationPolicy`，按前缀匹配上限：`photo.` 1200、`report.` 2000、`knowledge.` 2500、`record./alert./sos.` 3000、`workorder./task./plan.` 2500、默认 4000 字；2. 超限时截断并追加固定标记；3. 标记格式：`…（工具结果已裁剪：原 N 字 → 上限 M 字；完整数据见响应 evidence/steps）`；4. 未超限原样返回 |
| 输出 | `AgentObservationPolicy.java`；单测 `AgentObservationPolicyTest`（6 条） |
| 验收标准 | 1. `photo.` 20000 字 → ≤1200；2. `knowledge.` 3000 字 → ≤2500；3. 默认 10000 字 → ≤4000；4. 低于上限原样返回；5. 标记含原始长度与上限；6. 完整结果不被修改（`results` 与 `evidence` 保持原值） |
| 工时 | 1.0 人日 |
| 角色 | BE2 |
| 依赖 | 无 |
| 开关 | `care.agent.tool-prune.enabled=true` |
| 完成定义 | 单测 + 评审通过 |

### T04 P1-2 接入工具消息与"先裁后摘"

| 项 | 内容 |
| --- | --- |
| 目标 | 将分级裁剪接入 ReAct 工具消息，并增加整轮工具观察预算 |
| 输入 | `ToolCallOutcome`、本轮所有工具消息 |
| 实现要点 | 1. `ToolCallOutcome` 增加 `toolName` 字段（同步更新全部构造点）；2. `toolMessage` 改为 `toolMessage(toolName, callId, content)`，先过 `AgentObservationPolicy`；3. 整轮工具观察预算 `care.agent.context.tool-observation-budget=12000`；4. 超预算时，从最早的非关键观察开始替换为 `{"truncated":true,"tool":"...","note":"上下文预算不足，完整数据见 evidence"}`；5. 关键工具 `sos.pending`、`record.alerts`、`risk.score` 永不丢弃；6. 优先保留最近 3 条观察完整 |
| 输出 | `CareAgentService` 改动；`ToolCallOutcome` 扩展；单测 `AgentToolObservationBudgetTest`（4 条） |
| 验收标准 | 1. 5 个工具各 5000 字 → 模型上下文工具总量 ≤12000；2. 每个 `tool_call_id` 仍有消息；3. 关键工具内容不被替换；4. 最近 3 条完整；5. 响应 `steps/evidence` 数据不变 |
| 工时 | 1.0 人日 |
| 角色 | BE2 |
| 依赖 | T03 |
| 开关 | 同 T03 |
| 完成定义 | 单测 + 评审通过 |

### T05 P1-4 工具 guidance 绑定可见性

| 项 | 内容 |
| --- | --- |
| 目标 | 工具被下发时才携带其使用约束；未下发时约束不出现在模型输入中 |
| 输入 | 本轮 `selected` 工具名集合 |
| 实现要点 | 1. 新增 `AgentToolGuidance`，固定 4 条映射（见 2.2）；2. `toolSchemas` 仅在工具被选中时，把 guidance 追加到 `function.description` 末尾；3. 单条 guidance ≤200 字；4. 不新增系统提示段落，不改 `AgentPrompt` 版本 |
| 输出 | `AgentToolGuidance.java`；`toolSchemas` 改动；单测 `AgentToolGuidanceTest`（4 条） |
| 验收标准 | 1. 选中 `knowledge.search` 时 description 含来源约束；2. 未选中时全请求不含该文本；3. `workorder.create` 选中时含二次确认约束；4. 单条 guidance 长度 ≤200；5. 现有 schema 字段名不变 |
| 工时 | 1.0 人日 |
| 角色 | BE2 |
| 依赖 | 无 |
| 开关 | `care.agent.tool-guidance.enabled=true` |
| 完成定义 | 单测 + 评审通过 |

**2.2 guidance 文案（定稿）**

| 工具 | guidance |
| --- | --- |
| `knowledge.search` | `回答必须带来源与复核日期；标注内容较早时提示家属核对最新指南；不得把科普当个体诊断。` |
| `workorder.create` | `仅在用户明确要求转社区工单时调用；调用后必须等待二次确认，不得自行执行。` |
| `record.adherence` | `只陈述记录本身（已确认 N 剂 / 未收到结果），不得替老人下结论说没吃药。` |
| `report.weekly` | `只引用报告中的数字；报告缺失的指标直接说没查到，不得用其他指标代替。` |

### T06 P1-1a Token 估算器与预算配置

| 项 | 内容 |
| --- | --- |
| 目标 | 提供确定、可测试的上下文 token 估算，作为压缩触发依据 |
| 输入 | 文本（问题、答复、摘要） |
| 实现要点 | 1. 新增 `AgentTokenEstimator`，公式见 2.3；2. 每条消息固定 12 token 结构开销；3. `CareThresholds` 增加 4 个配置：`max-tokens=6000`、`trigger-ratio=0.8`、`retain-turns=3`、`summary-max-chars=600`；4. 触发阈值 = `floor(6000 × 0.8) = 4800` |
| 输出 | `AgentTokenEstimator.java`；`AgentContextBudgetTest`（6 条） |
| 验收标准 | 1. 100 个汉字估算 67+12=79；2. 100 个 ASCII 字符估算 25+12=37；3. 中英混合按分段计算；4. 空文本返回 12；5. 阈值固定 4800；6. 估算为纯函数、无共享状态 |
| 工时 | 1.0 人日 |
| 角色 | BE1 |
| 依赖 | 无 |
| 开关 | 无（纯计算） |
| 完成定义 | 单测 + 评审通过 |

**2.3 估算公式（定稿）**

```text
estimate(text) = ceil(cjkChars / 1.5) + ceil(otherChars / 4) + 12
estimateTurn(question, answer) = estimate(question) + estimate(answer)
estimateHistory(turns, summary) = estimate(summary) + Σ estimateTurn(turn)
```

### T07 P1-1b 结构化摘要生成

| 项 | 内容 |
| --- | --- |
| 目标 | 被裁掉的旧问答压缩为四段结构化摘要，不引入新事实 |
| 输入 | 被裁掉的 `Turn` 列表、已有摘要 |
| 实现要点 | 1. 新增 `AgentSummaryComposer`；2. 固定四段：`主诉求`、`关键事实`、`待办`、`下一步`；3. 只做原文摘录，不生成新句子；4. `关键事实` 取含数字/药名/指标的答复，最多 3 条；5. `待办` 取含"建议/需要/请/记得"的句子，最多 3 条；6. 总长 ≤600 字；7. 无内容段写 `（无）` |
| 输出 | `AgentSummaryComposer.java`；单测 `AgentSummaryComposerTest`（8 条） |
| 验收标准 | 1. 四段标题齐全；2. 每条内容都是输入原文子串；3. 总长 ≤600；4. 9 轮样本压缩后保留关键数字；5. 重复压缩结果稳定（同一输入同输出）；6. 空输入返回四段 `（无）` |
| 工时 | 1.5 人日 |
| 角色 | BE1 |
| 依赖 | T06 |
| 完成定义 | 单测 + PM 抽检 10 条通过 |

### T08 P1-1c 记忆压缩接入与回归

| 项 | 内容 |
| --- | --- |
| 目标 | 在会话记忆达到 token 压力时触发压缩，保留最近 3 轮原文 |
| 输入 | `AgentMemoryStore.remember` 的现有轮次 |
| 实现要点 | 1. 保留现有 `MAX_TURNS=6` 硬上限；2. 新增压力触发：`estimateHistory > 4800` 时，保留最新 3 轮，其余交给 `AgentSummaryComposer`；3. 摘要与历史同一锁内更新；4. 摘要失败时回退旧的 `appendSummary`，不丢历史；5. 落盘结构不变，重启可恢复 |
| 输出 | `AgentMemoryStore` 改动；`AgentMemoryStoreTest` 新增 4 条 |
| 验收标准 | 1. 6 条短轮次不触发压缩；2. 6 条 800 字轮次触发，压缩后保留 3 轮；3. 摘要四段齐全；4. 压缩后估算 token ≤压缩前 60%；5. 落盘重启后摘要与轮次一致；6. 摘要异常时历史不丢 |
| 工时 | 1.0 人日 |
| 角色 | BE1 |
| 依赖 | T06、T07 |
| 开关 | `care.agent.context.compaction-enabled=true` |
| 完成定义 | 单测 + 评审通过 |

### T09 P1-7 请求前置拦截链

| 项 | 内容 |
| --- | --- |
| 目标 | 在解析老人、规划工具、调用模型之前拦截明确非法输入 |
| 输入 | 原始请求体（question、sessionId、role、confirmAction） |
| 实现要点 | 1. 新增 `AgentPreflight`，按固定顺序执行 5 项检查（见 2.4）；2. 返回 `Decision(allow, code, sanitizedQuestion)`；3. `chat` 与 `streamChat` 在 `resolve` 之前调用；4. 拒绝时不查库、不调模型、不写会话记忆；5. 拒绝响应沿用统一 `Result` 结构，`code` 为下述枚举；6. 指标 `preflightRejected` 计数 |
| 输出 | `AgentPreflight.java`；`CareAgentService` 接入；`AgentPreflightTest`（8 条） |
| 验收标准 | 1. 空问题 → `EMPTY_QUESTION`；2. 501 字 → `QUESTION_TOO_LONG`；3. 纯注入指令 → `PROMPT_INJECTION`；4. 会话 ID 超 64 字 → `SESSION_ID_TOO_LONG`；5. 正常照护问题 → 放行；6. 拒绝路径 0 次 LLM 调用；7. 拒绝路径不写记忆 |
| 工时 | 1.5 人日 |
| 角色 | BE1 |
| 依赖 | 无 |
| 开关 | `care.agent.preflight.enabled=true` |
| 完成定义 | 单测 + 接口回归通过 |

**2.4 Preflight 检查顺序（定稿）**

| 顺序 | 检查 | 拒绝码 | 说明 |
| ---: | --- | --- | --- |
| 1 | question 为空或去空白后为空 | `EMPTY_QUESTION` | 不进入解析 |
| 2 | question 长度 > 500 | `QUESTION_TOO_LONG` | 与 `MESSAGE_MAX_LENGTH` 一致 |
| 3 | `AgentInputSanitizer.containsInjection(question)` 为真，且 `neutralize(question)` 去除 `[已过滤]` 与标点后剩余有效字符 <6 | `PROMPT_INJECTION` | 仅纯指令拒绝；夹带正常问题则放行并保留现有 `inputGuardLine` 防护 |
| 4 | sessionId 长度 >64 | `SESSION_ID_TOO_LONG` | 防御性校验 |
| 5 | role 不在已注册角色内 | `ROLE_INVALID` | 未传时按默认角色放行 |

### T10 P1-5 失败输入补偿与重试

| 项 | 内容 |
| --- | --- |
| 目标 | 未产出答复的失败请求不丢问题，可在 10 分钟内重试 |
| 输入 | 失败前的 question、elderId、page、role、sessionId |
| 实现要点 | 1. 新增进程内 `AgentPendingTurnStore`：key=`userId:sessionId`，TTL 600 秒，最多 2 次重试；2. 仅在"尚未输出任何答复文本"时保存（同步：`finalizeReply` 前；流式：首个 delta 前）；3. 成功答复后清除；4. 新增接口 `GET /api/agent/turn/pending` 与 `POST /api/agent/turn/retry`；5. 重试先消费再执行，避免并发重复；6. 超过 2 次返回 `RETRY_EXHAUSTED` 并清除；7. 不新增数据库表 |
| 输出 | `AgentPendingTurnStore.java`；`CareAgentService` 接入；`AgentController` 两个接口；`AgentPendingTurnStoreTest`（6 条） |
| 验收标准 | 1. 失败保存、成功清除；2. 重试只消费一次；3. TTL 到期不可重试；4. 第 3 次重试返回 `RETRY_EXHAUSTED`；5. 已输出部分流式文本的失败不保存；6. 不同 `userId` 隔离 |
| 工时 | 1.5 人日 |
| 角色 | BE2 |
| 依赖 | T09 |
| 开关 | `care.agent.pending-retry.enabled=true` |
| 完成定义 | 单测 + 接口契约测试通过 |

### T11 P1-6 未派发 / 未结算工具调用补结果

| 项 | 内容 |
| --- | --- |
| 目标 | 任何失败路径下都保证 `tool_calls` 与 `tool` 消息成对，避免下一轮请求非法 |
| 输入 | 本轮 assistant 的 `tool_calls`、已结算的 callId 集合、已派发但无结果的 callId 集合 |
| 实现要点 | 1. 新增纯类 `AgentToolReplay`：`completeMissing(calls, settled, dispatched)` 返回需追加的错误消息；2. 已派发未结算 → `{"error":"TOOL_OUTCOME_UNKNOWN"}`；3. 未派发 → `{"error":"TOOL_NOT_STARTED"}`；4. `runWithTools` 与流式版本在 `finally` 中调用；5. 同时补 `steps` 轨迹状态 `unknown/not_started`；6. 不自动重试有副作用的调用 |
| 输出 | `AgentToolReplay.java`；`CareAgentService` 两个通道接入；`AgentToolReplayTest`（5 条） |
| 验收标准 | 1. 3 个调用、1 个已派发无结果、1 个未派发 → 补齐 2 条错误消息；2. 每个 callId 恰好 1 条 tool 消息；3. 错误码正确；4. 不抛出异常；5. 轨迹记录状态；6. 原成功结果不被覆盖 |
| 工时 | 1.0 人日 |
| 角色 | BE2 |
| 依赖 | T04 |
| 开关 | 无（失败路径兜底，默认启用） |
| 完成定义 | 单测 + 评审通过 |

### T12 评测集与新增用例

| 项 | 内容 |
| --- | --- |
| 目标 | 用离线用例覆盖本轮 7 个 P1 项，防止"只改代码、不证明能力" |
| 输入 | `AgentGoldenSet`、`AgentToolSelectorTest` 现有数据 |
| 实现要点 | 新增 20 条：5 条长会话压缩、5 条重复调用、5 条 guidance 选工具、5 条 preflight 非法输入；标注 `p1=true`；不改既有 142/190 条期望 |
| 输出 | 标注集版本递增；评测脚本识别 `p1` 分组 |
| 验收标准 | 1. JSON 校验通过；2. 所有工具名在注册表存在；3. 离线可跑，不依赖 LLM；4. 既有分组指标不下降 |
| 工时 | 1.5 人日 |
| 角色 | QA 主责，PM 审核医学措辞 |
| 依赖 | T02–T11 的接口形态确定 |
| 完成定义 | 数据集提交 + 基线运行通过 |

### T13 全量回归与性能验证

| 项 | 内容 |
| --- | --- |
| 目标 | 证明改造无回退、时延可控 |
| 输入 | 全部改动、T12 数据集 |
| 实现要点 | 1. 后端全量 `mvn -o test`；2. 基线 `scripts/agent-baseline/run.ps1`；3. 12 轮长会话压测（进程内，不走网络）；4. 记录 P50/P95、压缩次数、裁剪次数、preflight 拒绝数 |
| 输出 | 回归报告写入本文附录 B |
| 验收标准 | 1. 0 失败、2 跳过（OCR 环境跳过）；2. `failedGates=0`；3. 核心指标较基线下降 ≤2pp；4. 离线问答 P95 ≤3000ms 且较基线增幅 ≤10%；5. 压缩单次 CPU ≤5ms |
| 工时 | 1.0 人日 |
| 角色 | QA 主责，BE1/BE2 修复 |
| 依赖 | T01–T12 |
| 完成定义 | 报告签字 |

### T14 文档、配置与上线准备

| 项 | 内容 |
| --- | --- |
| 目标 | 让运维可按文档上线与回退 |
| 输入 | 最终代码、配置、开关 |
| 实现要点 | 1. 更新 `application.yml` 配置说明；2. 编写开关矩阵与回退步骤；3. 更新本文"实现回执"；4. 输出上线检查清单 |
| 输出 | 配置表、回退手册、上线清单 |
| 验收标准 | 1. 配置项与代码一致；2. 回退演练通过（全部开关置 false 后行为与基线一致）；3. TL/PM/OPS 三方签字 |
| 工时 | 0.5 人日 |
| 角色 | BE1 + OPS，TL 审核 |
| 依赖 | T13 |
| 完成定义 | 上线清单勾选完成 |

---

## 三、依赖关系与排期

### 3.1 依赖图

```text
T01 ──────────────────────────────────────────────┐
T02 ────────────────────────────────┐             │
T03 ──> T04 ──> T11 ────────────────┤             │
T06 ──> T07 ──> T08 ────────────────┤             ├──> T13 ──> T14
T09 ──> T10 ────────────────────────┤             │
T05 ────────────────────────────────┘             │
T12（依赖 T02–T11 的接口形态）────────────────────┘
```

### 3.2 排期（10 个工作日）

| 日期 | BE1（上下文/拦截） | BE2（循环/工具） | QA | 里程碑 |
| --- | --- | --- | --- | --- |
| D1 | T06 启动 | T02 | T01 基线 | M1：基线固化 |
| D2 | T06 完成 → T07 | T03 | T12 用例设计 | — |
| D3 | T07 | T04 | T12 | — |
| D4 | T08 | T05 | T12 完成 | **M2：P1-2/3/4 合并** |
| D5 | T09 | T11 | T13 准备 | — |
| D6 | T09 完成 | T10 接口设计 + T12 补充 | 回归脚本 | **M3：P1-1/P1-7 合并** |
| D7 | 修复 + 评审 | T10 实现 | T13 执行 | — |
| D8 | 修复 + 评审 | T10 完成 | T13 | **M4：P1-5/P1-6 合并，全部 P1 代码完成** |
| D9 | 联合修复 | 联合修复 | T13 完成 | **M5：全量回归与基线门禁通过** |
| D10 | T14 文档 | T14 配置 | 上线核对 | **M6：上线签字 + 10% 灰度** |

### 3.3 里程碑验收口径

| 里程碑 | 时间 | 验收口径 |
| --- | --- | --- |
| M1 | D1 EOD | 基线 `failedGates=0`，夹具可运行 |
| M2 | D4 EOD | T02/T03/T04/T05 单测全绿，快速收益可独立上线 |
| M3 | D6 EOD | T06/T07/T08/T09 单测全绿，长会话压缩与 preflight 可独立上线 |
| M4 | D8 EOD | T10/T11 单测全绿，全部 P1 代码合并 |
| M5 | D9 EOD | 全量测试 0 失败，基线指标不回退，P95 达标 |
| M6 | D10 EOD | 上线清单签字，10% 灰度观察 24 小时 |

---

## 四、角色与协作要求

| 角色 | 人员 | 职责 | 协作要求 |
| --- | --- | --- | --- |
| TL 技术负责人 | 1 人 | 方案评审、接口契约、合并批准、风险裁决 | 每个里程碑参加 30 分钟评审；对跨模块改动拥有一票否决 |
| BE1 上下文/拦截 | 1 人 | T06–T09，`AgentMemoryStore`、`AgentTokenEstimator`、`AgentSummaryComposer`、`AgentPreflight` | 与 BE2 在 D1 对齐 `ToolCallOutcome` 与消息装配接口；每日同步阻塞项 |
| BE2 循环/工具 | 1 人 | T02–T05、T10、T11，`CareAgentService`、工具消息、补偿存储 | 与 BE1 在 D1 对齐异常路径与开关命名；T04 完成后通知 BE1 |
| QA | 1 人 | T01、T12、T13，基线、用例、回归、性能 | 每完成一个任务即执行该任务验收；D9 出回归报告 |
| PM 医学/产品 | 0.5 人 | 摘要内容抽检、guidance 措辞审核、验收口径确认 | D4 前审核 4 条 guidance；D7 前抽检 10 条摘要；D10 参加上线评审 |
| OPS 运维 | 0.5 人 | 配置项、灰度、回退演练、监控 | D10 完成回退演练；灰度期每日查看错误率与 P95 |

协作规则：

1. 所有跨类改动先改接口/记录定义，再改实现；同一天内合并，避免分支长期漂移。
2. 每个任务必须带开关；开关命名、默认值以本文为准，不得临时新增。
3. 每日 15 分钟站会，只同步"已完成 / 阻塞 / 需要谁决策"。
4. 任何验收标准不满足，不得进入下一里程碑；由 TL 决定延期或降级，不得静默跳过。

---

## 五、风险与应对预案

| 编号 | 风险 | 概率 | 影响 | 触发信号 | 应对预案 | 责任人 |
| --- | --- | --- | --- | --- | --- | --- |
| R1 | Token 估算偏差导致压缩过早/过晚 | 中 | 中 | 20 条样本压缩率 >50% 或 <5% | 调整 `trigger-ratio`（0.7–0.9）或公式系数；保留 `MAX_TURNS=6` 硬上限兜底 | BE1 |
| R2 | 结构化摘要丢关键事实 | 中 | 高 | 任一摘要条目不是原文子串，或抽检漏关键数字 | 立即回退旧的 `appendSummary`；补充抽取规则；PM 抽检通过前不开启压缩 | BE1/PM |
| R3 | Preflight 误杀正常问题 | 低 | 高 | 回放中拒绝率 >2% | 将对应检查降级为"放行 + 追加防护行"；保留 `PROMPT_INJECTION` 纯指令拒绝 | BE1 |
| R4 | 失败重试造成重复回答 | 中 | 中 | 10 分钟内同一问题出现两次答复 | 消费后再执行 + 问题哈希幂等；重复即丢弃并记录；必要时关闭开关 | BE2 |
| R5 | 工具裁剪丢失关键证据 | 低 | 高 | 答复缺少预警/呼救/风险证据 | 关键工具永不裁剪；调高对应上限；完整数据仍在响应中可复核 | BE2/PM |
| R6 | Guidance 增加提示词长度或干扰选工具 | 低 | 低 | 提示词长度增加 >5%，工具选择通过率下降 | 单条 guidance 截断到 200 字；关闭 `tool-guidance` 开关 | BE2 |
| R7 | 既有 662 条测试回退 | 中 | 高 | CI 红 | 按任务粒度回退；禁止跨任务混合提交 | QA |
| R8 | 并发下待重试存储错乱 | 低 | 中 | 同会话并发测试出现覆盖或重复 | `ConcurrentHashMap` + 每 key 同步 + TTL 清理；补并发单测 | BE2 |
| R9 | 上线配置漏项导致行为异常 | 低 | 高 | 启动日志缺配置、健康检查失败 | 启动时校验开关与阈值；OPS 按清单逐项核对；回退开关全部置 false | OPS |
| R10 | 灰度期时延上升 | 中 | 中 | P95 较基线 >10% | 关闭压缩/裁剪中较重的项；观察 24 小时再逐步开启 | OPS/BE |

---

## 六、验证标准

### 6.1 功能验证

| 验证项 | 方法 | 通过标准 |
| --- | --- | --- |
| 压缩触发 | 12 轮 ×800 字会话单测 | 压缩后 ≤60% token，保留 3 轮，四段摘要齐全 |
| 摘要不失真 | 10 条人工抽检 | 每条内容均可回溯到原文；无新增数字/结论 |
| 工具裁剪 | 6 条策略单测 + 整轮预算单测 | 单条 ≤上限；整轮 ≤12000；关键工具不丢 |
| 重复提醒 | 5 条计数单测 | 第 3/5 次各 1 条，第 2/6 次 0 条 |
| Guidance | 4 条映射单测 | 选中才出现，未选中不出现 |
| Preflight | 8 条单测 | 拒绝码正确；拒绝路径 0 次 LLM 调用 |
| 失败补偿 | 6 条存储单测 + 2 条接口契约 | 保存/消费/TTL/上限/隔离全部正确 |
| 工具补结果 | 5 条纯函数单测 | 每个 callId 恰好 1 条 tool 消息，错误码正确 |

### 6.2 回归与性能

```powershell
cd e:\ICT\Medical
# 1. 定向
& ".\.deploy\tools\apache-maven-3.9.9\bin\mvn.cmd" "-o" "-Dtest=AgentRepeatCallGuardTest,AgentObservationPolicyTest,AgentToolObservationBudgetTest,AgentContextBudgetTest,AgentSummaryComposerTest,AgentMemoryStoreTest,AgentPreflightTest,AgentPendingTurnStoreTest,AgentToolReplayTest,AgentToolGuidanceTest" "test"
# 2. 全量
& ".\.deploy\tools\apache-maven-3.9.9\bin\mvn.cmd" "-o" "test"
# 3. 基线
pwsh -File scripts/agent-baseline/run.ps1
```

| 指标 | 门槛 |
| --- | --- |
| 全量测试 | 0 失败、2 跳过 |
| 基线门禁 | `failedGates=0` |
| hit@1 / hit@3 / hit@5 / MRR | 较基线下降 ≤2pp |
| 工具选择通过率 | ≥95%，且不低于基线 |
| 事实一致性 | ≥90%，且不低于基线 |
| 离线问答 P95 | ≤3000ms，较基线增幅 ≤10% |
| 压缩单次 CPU | ≤5ms |
| 新增单测 | 52 条新文件用例 + 4 条记忆扩展用例，共 56 条全部通过（全量测试 ≥718） |

### 6.3 可观测性验收

- `AgentMetricsService` 新增计数：`contextCompacted`、`toolObservationPruned`、`repeatReminder`、`preflightRejected`、`pendingTurnSaved`、`pendingTurnRetried`。
- 上述计数可在 `/api/agent/trajectory/report` 或管理端质量页读取；无计数视为未完成。
- 日志字段：`sessionKey`（脱敏）、`tool`、`reason`、`beforeChars`、`afterChars`；不得打印完整答复或健康信息。

---

## 七、上线检查清单

### 7.1 发布前

- [ ] T01–T14 全部完成，任务验收记录归档
- [ ] 全量测试 0 失败、2 跳过
- [ ] `failedGates=0`，核心指标下降 ≤2pp
- [ ] 新增/扩展 56 条单测全部通过（全量测试 ≥718）
- [ ] 代码评审通过（TL）
- [ ] 配置项与 `application.yml` 一致，默认值逐项核对
- [ ] 开关矩阵已写入运维手册
- [ ] 回退演练完成：全部开关置 false，行为与基线一致
- [ ] 无数据库迁移（本轮明确不新增表）
- [ ] 日志脱敏检查通过（不含完整答复、手机号、身份证）
- [ ] PM 抽检 10 条摘要、4 条 guidance 通过

### 7.2 灰度期（24 小时，10% 流量）

- [ ] 错误率不高于基线 +0.5pp
- [ ] 问答 P95 不高于基线 +10%
- [ ] 无重复回答投诉（R4）
- [ ] 压缩次数、裁剪次数在预期区间（每 100 次问答压缩 <5 次、裁剪 <20 次）
- [ ] Preflight 拒绝率 <2%
- [ ] 无 5xx 增长

### 7.3 全量与观察（48 小时）

- [ ] 灰度指标全部达标后全量
- [ ] 全量后 48 小时错误率、P95 稳定
- [ ] 质量页新增指标有数据
- [ ] 输出迭代复盘：实际工时、偏差、遗留问题
- [ ] 遗留问题进入 P2 待办，不阻塞本轮关闭

### 7.4 回退步骤

1. 将以下开关置 `false` 并重启：`compaction-enabled`、`tool-prune.enabled`、`tool-guidance.enabled`、`repeat-reminder-enabled`、`preflight.enabled`、`pending-retry.enabled`。
2. 确认启动日志无配置错误。
3. 跑一次基线 `run.ps1`，确认 `failedGates=0`。
4. 回退不涉及数据库与前端资源，无需数据修复。

---

## 八、已定稿的实现决策（消除歧义）

| 决策点 | 定稿结论 |
| --- | --- |
| 摘要是否调用大模型 | 不调用。纯规则摘录，避免额外时延与事实漂移 |
| 摘要内容来源 | 仅来自被裁掉的问答原文，禁止生成新句子 |
| 待重试存储位置 | 进程内 `ConcurrentHashMap`，TTL 600 秒，最多 2 次；不落库 |
| Token 公式 | `ceil(cjk/1.5) + ceil(other/4) + 12` |
| 压缩触发 | 估算历史 >4800 token 或轮次 >6；保留最近 3 轮 |
| 工具裁剪上限 | photo 1200 / report 2000 / knowledge 2500 / record·alert·sos 3000 / workorder·task·plan 2500 / 默认 4000 |
| 整轮工具预算 | 12000 字；关键工具不丢弃；最近 3 条完整 |
| 重复提醒阈值 | 第 3、5 次；每请求重置；只提醒不阻断 |
| Preflight 检查 | 空、超长、纯注入、sessionId 超长、角色非法，共 5 项 |
| Guidance 范围 | 仅 `knowledge.search`、`workorder.create`、`record.adherence`、`report.weekly` |
| 新增接口 | `GET /api/agent/turn/pending`、`POST /api/agent/turn/retry` |
| 前端改动 | 无。复用现有响应字段与 SSE 事件，不新增前端协议 |
| 数据库迁移 | 无 |
| 默认开关 | 7 项 P1 全部默认开启，均可独立关闭 |

---

## 附录 A：基线记录（D1 由 QA 记录后归档）

| 项 | 记录值 |
| --- | --- |
| 代码提交 | `c7d065874fdf6e1f25f98004b49cfe9168fbfc39`（`dirty=true`，工作区含本轮 T01 产物） |
| 测试总数 | 基线 662 通过 / 2 跳过；T01 后全量 670 通过 / 2 跳过（含 `P1FixtureTest` 8 条） |
| hit@1 / hit@3 / hit@5 | 100% / 100% / 100% |
| MRR | 100% |
| 工具选择通过率 | 100%（190 例） |
| 事实一致性 | 100%（24 例） |
| 检索 P95 | 1.0036ms |
| 离线问答 P95 | T01 不采集端到端问答；T13 采集，检索基线 1.0ms |

## 附录 B：回归记录（D9 由 QA 记录后归档）

| 项 | 记录值 |
| --- | --- |
| 全量测试 | D9 记录 |
| 新增单测 | 56 条（52 新文件 + 4 记忆扩展），D9 记录通过数 |
| 基线门禁 | D9 记录 |
| 核心指标 delta | D9 记录 |
| 离线问答 P95 | D9 记录 |
| 压缩/裁剪/提醒/拒绝计数 | D9 记录 |

## 附录 C：P1 项与任务追溯

| P1 | 任务 | 里程碑 | 验收证据 |
| --- | --- | --- | --- |
| P1-1 | T06 / T07 / T08 | M3 | `AgentContextBudgetTest`、`AgentSummaryComposerTest`、`AgentMemoryStoreTest` |
| P1-2 | T03 / T04 | M2 | `AgentObservationPolicyTest`、`AgentToolObservationBudgetTest` |
| P1-3 | T02 | M2 | `AgentRepeatCallGuardTest` |
| P1-4 | T05 | M2 | `AgentToolGuidanceTest` |
| P1-5 | T10 | M4 | `AgentPendingTurnStoreTest` + 接口契约测试 |
| P1-6 | T11 | M4 | `AgentToolReplayTest` |
| P1-7 | T09 | M3 | `AgentPreflightTest` |