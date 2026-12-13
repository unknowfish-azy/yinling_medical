# Agent 性能优化设计方案 V1.0

> 适用系统：银铃药守（yinling-medguard / Medical）
> 定位：**结合现有代码可落地**的工程效率优化，不改动核心业务逻辑
> 目标：在尽量保障回答质量的前提下，降低 Token 消耗、缩短响应延迟、提升并发能力
> 关联文档：[SAG2检索方案设计_V1.0.md](file:///e:/ICT/Medical/docs/architecture/SAG2检索方案设计_V1.0.md)、[sag2-baseline-report.md](file:///e:/ICT/Medical/docs/evaluation/sag2-baseline-report.md)
> 硬约束：不破坏既有功能、不引入新缺陷；每次改造后执行全流程回归（`mvn -s .tmp\maven-https-settings.xml -o clean package`），未验证不提交

---

## 0. 背景与设计原则

Agent 性能优化是在**不改动核心业务逻辑**的前提下，从 **Token 压缩、结果缓存、检索效率** 三个工程维度入手，降低 Token 消耗、缩短响应延迟、提升系统并发能力，在尽量保障回答质量的前提下实现成本与速度的平衡。

**设计原则**

1. **复用优先**：优先复用既有 `RagQueryPlanner`、`Sag2JevJudge`、`RagHydeGenerator`、`ToolResultCache`、`RagMetrics`、`SharedStateService`，不另起一套并行链路。
2. **开关灰度**：所有新增策略必须带配置开关与灰度比例，可一键回退到当前行为（与 GraphRAG「关闭即退回关键词+向量」一致）。
3. **可观测先行**：任何优化先接指标与轨迹（`RagMetrics` / `RagTraceStore`），再谈调参，避免「凭感觉优化」。
4. **质量护栏**：以离线评测门槛（hit@1≥85%、hit@3≥92%、P95≤250ms）为红线，任何一项不达标即回滚该策略。

---

## 1. 现状盘点与基线

### 1.1 RAG 问答主链路（现状）

入口 [KnowledgeRagController.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/controller/KnowledgeRagController.java#L72-L76) → [RagAnswerService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagAnswerService.java) 的 `answer(question, userId[, channel])`，流程为：

```
规划(planner) → 检索(searchLoop/searchLoopSag2：BM25+向量 +RRF+图谱+媒体+Multi-Query/HyDE)
→ 召回校验(validator) → 拼接上下文(generate messages) → LLM 生成(chat) → 复核(verifier) → SAG2 事实校验 → 溯源
```

当前 RAG 知识问答为**单轮、无历史拼接**（`elderId` 传 null），因此「多轮历史压缩」在 RAG 链路暂不适用；Token 压缩的主战场是**送入模型的检索切片**与**生成参数**。多轮记忆相关逻辑在智能体侧（[CareAgentService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/CareAgentService.java) 的会话记忆），本方案第 3.2 节给出可扩展位置。

### 1.2 已具备的提效机制（复用基础）

| 机制 | 代码位置 | 作用 | 状态 |
|---|---|---|---|
| 意图路由/寒暄跳过 | [RagQueryPlanner.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagQueryPlanner.java#L88-L126) `plan()`，`SKIP_WORDS` L41 | 闲聊不进检索，直接引导语 | 已生效 |
| 轻量模型筛选（JEV/规划/校验） | [RagQueryPlanner.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagQueryPlanner.java#L114) `chat(...,true)`、[RagRetrievalValidator.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagRetrievalValidator.java#L361)、[Sag2JevJudge.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/sag2/Sag2JevJudge.java#L106) | 短任务走 `agent.llm.light-model`，规则优先、模型兜底默认关闭 | 已生效 |
| HyDE 灰度补召回 | [RagAnswerService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagAnswerService.java) `gray-percent`（默认 10） | 仅低召回请求真正多付一次模型调用 | 已生效 |
| Multi-Query 扩路 | `care.rag.multi-query.*` | 按意图扩路，RRF 融合，权重低于主路 | 已生效 |
| 工具调用缓存 | [ToolResultCache.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/ToolResultCache.java#L22)（进程内，`clear()` 于写操作后失效） | 同一老人重复提问不重复查库 | 已生效 |
| 共享状态后端 | [SharedStateService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/common/SharedStateService.java) + [RedisSharedStateService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/common/RedisSharedStateService.java)（`app.shared-state=redis`/`memory`） | 提供 put/get/delete/TTL 能力，可直接承载语义缓存 | 已生效（限流用） |
| 指标与轨迹 | [RagMetrics.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagMetrics.java#L152) `snapshot()`、[RagTraceStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagTraceStore.java) | token/成本/延迟/无效检索率/扩路率 | 已生效 |

### 1.3 性能基线（来自 [sag2-baseline-report.md](file:///e:/ICT/Medical/docs/evaluation/sag2-baseline-report.md)）

- 既有向量通道（baseline，JEV 词法降级）：hit@1=100%、P95≈9–17ms。
- SAG2 通道：hit@1=93.3%、hit@3=96.7%、hit@5=96.7%、MRR=94.7%、P50=38.6ms、P95≈48ms。
- 门槛：hit@1≥85%、hit@3≥92%、hit@5≥95%、P95≤250ms。

**结论**：检索质量与延迟均在门槛内，性能优化应聚焦**高频场景的 Token/调用次数压缩**与**缓存命中**，而非牺牲召回质量。

---

## 2. 总体架构：三维度 + 分层缓存

```
用户问题
  │
  ├─[维度三 检索路由]── 闲聊/常识直答 ──→ 直接回复（零检索、零生成）
  │        │需要私有知识
  │        ▼
  ├─[维度二 语义缓存]── 命中（归一化键 / 向量近邻）──→ 直接返回缓存答案（零 LLM）
  │        │未命中
  │        ▼
  ├─[维度三 增量检索]── 粗召回(top-k 收敛) → 校验够？──是──┐
  │        │否（不足再扩路：Multi-Query/HyDE 灰度）      │
  │        ▼                                            │
  ├─[维度一 Token 预算]── 切片按预算裁剪 + 低相关丢弃 ─────┤
  │        ▼                                            ▼
  ├─[维度一 推理侧]── 轻量模型筛选 + 生成参数调优 ──→ LLM 生成
  │        ▼
  └─[维度二 写缓存]── 语义/检索结果按需回写（带 TTL 与版本）
```

**分层缓存策略（热/温/冷）**

| 层级 | 对象 | 触发条件 | TTL 建议 | 存储 |
|---|---|---|---|---|
| 热 | 完整语义答案（含溯源） | 高频重复问法 | 300s | SharedStateService（Redis 可选） |
| 温 | 检索结果（融合后切片） | 中频查询、同问法不同人 | 120s | SharedStateService |
| 冷 | 走完整链路 | 长尾问题 | — | 不落缓存 |

---

## 3. 维度一：Token 压缩

### 3.1 检索上下文预算裁剪（P0）

**问题**：当前上下文以字符硬上限控制（[RagAnswerService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagAnswerService.java) 中 `MAX_CONTEXT_CHARS=2400`、`MAX_GRAPH_CONTEXT_CHARS=400`、`MIN_SEMANTIC_SCORE=0.25`），裁剪粒度是「字符」，与实际模型的 token 预算不成比例。

**改造点**
1. 新增 `ContextBudgeter`（或直接在 `generate` 拼装处）按「标题/正文/来源/图谱」分级预算：正文占比最高，来源与图谱压缩更狠。
2. 排序后按分数降序累加，达到预算即停止；低于 `MIN_SEMANTIC_SCORE`/`MIN_MEDIA_SEMANTIC_SCORE` 的切片直接丢弃（已有阈值，保留）。
3. 媒体切片（`care.multimodal.top-n`）保持**追加**语义，不挤占文本预算——沿用现有多模态设计约束。

**配置**
- `care.rag.context.max-chars`（默认 2400，兼容现值）
- `care.rag.context.graph-max-chars`（默认 400）
- `care.rag.context.reserve-ratio`（生成预留比例，默认 0.3）

**验收**：相同问题下 `avgPromptTokens` 下降，且 hit@k 不下降（门槛见 §7）。

### 3.2 滚动式上下文管理（P2，取决于多轮接入）

**现状**：RAG 链路单轮无历史，暂无历史压缩收益。若后续将智能体会话（[CareAgentService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/CareAgentService.java) 记忆，`agent.memory.path`）接入 RAG 问答：

- 只保留最近 N 轮完整对话（建议 3 轮）；
- 更早历史由轻量模型做语义摘要，合并为一条 `system`/`history` 消息；
- 低相关轮次直接丢弃，仅保留与当前问题实体重叠的轮次。

**改造点**：新增 `ConversationCompressor`，输入原始轮次，输出「窗口 + 摘要」，并设总预算（如历史 ≤ 600 chars）。**默认关闭**（`care.rag.history.enabled=false`），避免影响当前单轮行为。

### 3.3 前置轻量模型筛选（P0 巩固）

**现状已覆盖**：planner/validator/JEV/HyDE 均走轻量通道（`chat(..., true)`），意图分类 `llm-classify` 默认 false（规则优先）。

**增强点**
1. 把「意图分类是否用模型」与「是否需要扩路」解耦：对 `SINGLE_FACT` 一律不扩路（`RagQueryPlanner.Intent` 已实现），保持扩路只在 `COMPARE`/`MULTI_HOP`。
2. 在 `searchLoop` 入口增加**轻量预判**：若 planner 判 `SKIP` 且无词表命中，直接走引导语，零检索零生成（已具备，纳入指标考核）。

**验收**：`skipRate` 与 `expansionRate` 进入 `/api/admin/knowledge/rag/stats` 观测面板，异常波动告警。

### 3.4 推理侧优化（P0）

- **温度与输出上限**：生成温度沿用 `agent.llm.answer-temperature=0.2`；新增 `care.rag.generate-max-chars`（默认 400，替换硬编码 `MAX_ANSWER_CHARS`），降低超长输出带来的 completion token。
- **轻量模型兜底**：确认 `agent.llm.light-fallback-to-primary=true`，短任务失败回退主模型不中断。
- **超时收紧**：轻量调用用 `agent.llm.light-timeout-seconds`（默认 10s），生成用 `timeout-seconds`（默认 20s），失败快速降级。
- **重试/熔断**：沿用 `agent.llm.retry.*` 与 `circuit.*`，避免抖动放大调用次数。

---

## 4. 维度二：缓存机制

### 4.1 语义缓存（P1，新增）

**目标**：语义相似的高频问题直接返回缓存答案，跳过完整链路。

**实现要点**
1. **两级键**
   - 精确级：`SHA-256(normalize(question)) + elderScope + knowledgeVersion`，零成本、零误伤。
   - 近似级（可选，需 embedding）：对归一化问题做向量召回，余弦 ≥ 阈值（建议 0.95）且**同知识域**才复用，避免「语义相近但答案不同」的误命中。
2. **只缓存安全答案**：仅当答案 `grounded && cited`（带 chunkKey 溯源）且非拒答/非边界结论时写入；拒答话术（`UNKNOWN_ANSWER`/`CHAT_ANSWER`）可短 TTL 缓存。
3. **失效**：知识库重建/条目变更时 bump `knowledgeVersion`（键含版本即自然失效）；提供手动 `delete` 与写操作联动清空接口。
4. **存储**：复用 [SharedStateService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/common/SharedStateService.java) 的 `put/get/delete`，单实例走 memory、多副本走 Redis（`app.shared-state=redis`），异常时降级为不缓存、不影响主链路。

**新增类**：`service/rag/cache/RagSemanticCache`（独立成类，便于脱离 Spring 单测，风格对齐 [ToolResultCache.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/ToolResultCache.java)）。

**配置**
- `care.rag.cache.semantic.enabled`（默认 false，灰度开启）
- `care.rag.cache.semantic.ttl-seconds`（默认 300）
- `care.rag.cache.semantic.similarity-threshold`（默认 0.95，近似级）
- `care.rag.cache.semantic.gray-percent`（默认 10，按问题哈希稳定取模）

### 4.2 检索结果缓存（P1，新增）

**目标**：缓存高频查询的向量召回+重排结果，避免重复查询向量库。

**实现要点**
1. 键：`hash(query + topN + channel + indexVersion)`；值：融合后命中列表（序列化 JSON）。
2. 仅在 validator 判 `ACCEPT` 时写；`REWRITE`/`INSUFFICIENT` 不写，避免缓存「坏召回」。
3. TTL 120s；索引重建（SAG2 `Sag2IndexMaintainer`/向量库重建）时通过 `indexVersion` 失效。
4. 与 SAG2 通道协同：SAG2 命中明显慢于向量（P50 38.6ms vs 9–17ms），缓存收益更大，建议先只对 SAG2 通道启用。

**配置**：`care.rag.cache.retrieval.enabled`（false）、`...ttl-seconds`（120）、`...only-channel=sag2`。

### 4.3 工具调用缓存（P0，复用扩展）

**现状**：[ToolResultCache.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/ToolResultCache.java#L22) 已实现进程内缓存，`key = 工具名|参数名=值`（参数排序），写操作后 `clear()`。

**改造点**
1. TTL 由硬编码调用改为读 `care.agent.tool-cache-seconds`（[CareThresholds.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/config/CareThresholds.java#L93-L94) 已注入），统一口径。
2. 多副本部署时改为 `SharedStateService`（Redis）承载，键前缀 `ylysh:tool:`，避免每副本各缓存一份。
3. 保持「只缓存成功结果、写操作即失效」约束不变。

**验收**：工具重复调用率下降；`care.agent.tool-cache-seconds` 调整即时生效（重启/配置刷新）。

### 4.4 缓存键与一致性规范（强制）

- 所有键必须包含**版本位**（知识库/索引版本），杜绝「知识更新后仍返回旧答案」。
- 值必须携带 `createdAt`、`model`、`knowledgeVersion`，响应可标注「缓存回答」。
- 写操作（工单流转、知识编辑、条目删除）必须触发对应层失效，宁可多算一次也不返回过期结果。

---

## 5. 维度三：检索优化

### 5.1 检索路由强化（P0）

**现状**：[RagQueryPlanner.plan()](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagQueryPlanner.java#L88) 已实现 `SKIP_WORDS` 寒暄跳过 + 词表命中强制检索 + 规则意图分类。

**改造点**
1. 扩充「常识/闲聊直答」白名单（如用药科普外的寒暄、身份询问），命中即回引导语，`retrievalCalls` 不增加。
2. 模型判 `retrieve=false` 且无词表命中时维持跳过；模型判跳过但命中医疗实体时仍以词表为准（现有保护逻辑，保留）。
3. 路由结果写入轨迹（`RagTraceStore`），供复盘「误跳过」。

**验收**：`skipRate` 合理上升且幻觉率不上升（误跳过会表现为无依据作答）。

### 5.2 增量式检索（P1）

**现状**：`searchLoop` 首轮即全量 `top-n=4`，validator 判不足时 `REWRITE` 重试一次（`max-attempts=2`）。

**改造点**
1. 首轮用**小 top-k 粗召回**（如 `min(top-n, 3)`）跑主路；
2. 若 validator `ACCEPT` 且相关性高置信，直接采纳（**不再扩路**），省掉 Multi-Query/HyDE 的额外嵌入与可能的模型调用；
3. 不足时再按意图扩路（`COMPARE`/`MULTI_HOP` 才扩），HyDE 仍受 `gray-percent` 灰度约束。

**灰度与回退**：`care.rag.incremental.enabled=false`（默认关），开启后按 `gray-percent` 生效；对比实验证明 hit@k 不降再全量。

### 5.3 索引工程优化（P1）

- **向量索引**：核对索引构建参数（分片、元数据过滤字段），按业务域（用药/护理/急症）预过滤，减少单次检索扫描量。
- **SAG2 FTS5**：`care.sag2.adaptive.*` 与 `care.sag2.rank.*` 已支持参数调优（见 [application.yml](file:///e:/ICT/Medical/src/main/resources/application.yml) SAG2 段与 [Sag2Properties.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/sag2/Sag2Properties.java)），上线后按轨迹统计持续微调权重。
- **按业务分片**：检索时携带 `domain` 元数据过滤（若知识条目含科室/类别标签），降低候选集。

**验收**：SAG2 P95 不高于基线 48ms，且命中门槛达标。

### 5.4 召回量收敛（P0）

- 维持 `top-n=4`、`MAX_CONTEXT_CHARS=2400`、图谱 400、答案 400 的既有上限，作为收敛基线。
- 新增「预算感知」：当模型 `agent.llm.max-tokens` 偏小时自动下调 context 预算，防止提示词挤压输出。
- 媒体召回保持追加，不压缩文本配额。

**验收**：`avgPromptTokens`、`avgCompletionTokens` 下降，答案长度分布稳定。

---

## 6. 配置项清单

### 6.1 新增（性能优化专用）

| 配置键 | 环境变量 | 默认 | 维度 | 作用 |
|---|---|---|---|---|
| `care.rag.cache.semantic.enabled` | `CARE_RAG_CACHE_SEMANTIC_ENABLED` | false | 缓存 | 语义缓存开关 |
| `care.rag.cache.semantic.ttl-seconds` | `CARE_RAG_CACHE_SEMANTIC_TTL` | 300 | 缓存 | 语义答案 TTL |
| `care.rag.cache.semantic.similarity-threshold` | `CARE_RAG_CACHE_SEMANTIC_THRESHOLD` | 0.95 | 缓存 | 近似命中阈值 |
| `care.rag.cache.semantic.gray-percent` | `CARE_RAG_CACHE_SEMANTIC_GRAY` | 10 | 缓存 | 灰度比例 |
| `care.rag.cache.retrieval.enabled` | `CARE_RAG_CACHE_RETRIEVAL_ENABLED` | false | 缓存 | 检索结果缓存开关 |
| `care.rag.cache.retrieval.ttl-seconds` | `CARE_RAG_CACHE_RETRIEVAL_TTL` | 120 | 缓存 | 检索结果 TTL |
| `care.rag.cache.retrieval.only-channel` | `CARE_RAG_CACHE_RETRIEVAL_ONLY_CHANNEL` | sag2 | 缓存 | 仅对指定通道启用 |
| `care.rag.incremental.enabled` | `CARE_RAG_INCREMENTAL_ENABLED` | false | 检索 | 增量式检索开关 |
| `care.rag.incremental.coarse-top-k` | `CARE_RAG_INCREMENTAL_COARSE_TOP_K` | 3 | 检索 | 首轮粗召回条数 |
| `care.rag.context.max-chars` | `CARE_RAG_CONTEXT_MAX_CHARS` | 2400 | Token | 上下文字符预算 |
| `care.rag.context.graph-max-chars` | `CARE_RAG_CONTEXT_GRAPH_MAX_CHARS` | 400 | Token | 图谱块预算 |
| `care.rag.generate-max-chars` | `CARE_RAG_GENERATE_MAX_CHARS` | 400 | Token | 答案长度上限 |
| `care.rag.history.enabled` | `CARE_RAG_HISTORY_ENABLED` | false | Token | 多轮压缩开关（预留） |
| `care.rag.cache.metrics.enabled` | `CARE_RAG_CACHE_METRICS_ENABLED` | true | 观测 | 命中率统计 |

### 6.2 复用/微调（已存在）

| 配置键 | 位置 | 优化用法 |
|---|---|---|
| `care.rag.hyde.gray-percent`（10） | [application.yml](file:///e:/ICT/Medical/src/main/resources/application.yml#L286-L296) | 低召回才触发，控成本 |
| `care.rag.multi-query.max-queries`（3）/weight（0.6） | 同上 L275-L280 | 限制扩路规模 |
| `care.rag.query-intent.llm-classify`（false） | 同上 L271-L273 | 保持规则优先 |
| `care.rag.refusal.min-coverage`（0.5） | 同上 L297-L300 | 证据不足直接拒答，省生成调用 |
| `care.agent.tool-cache-seconds`（60） | 同上 L332 | 统一 TTL 口径 |
| `agent.llm.light-model` / `light-timeout-seconds` / `max-tokens` | 同上 `agent.llm` 段 | 轻量通道与输出上限 |
| `app.shared-state`（memory/redis） | 同上 L438 | 缓存后端选择 |

---

## 7. 量化指标与验证方式

### 7.1 指标口径（复用 [RagMetrics.snapshot()](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagMetrics.java#L152)）

| 指标 | 口径 | 目标方向 |
|---|---|---|
| `avgPromptTokens` / `avgCompletionTokens` | 平均输入/输出 token | 下降 |
| `avgCostUnits` | 单次成本 | 下降 |
| `p95LatencyMs` / `avgLatencyMs` | 端到端延迟 | 下降且 ≤250ms |
| `skipRate` / `expansionRate` / `hydeRate` | 路由与扩路占比 | skip 升、无效扩路降 |
| `invalidRetrievalRate` | (无命中+重复重试)/尝试 | 下降 |
| **新增** `cacheHitRate`（语义/检索分别计） | 命中数/总请求 | 上升 |
| `groundedRate` / `citationRate` / `sourceTraceRate` | 质量护栏 | 不下降 |

### 7.2 目标值（上线后 2 周观察窗）

- Token：`avgPromptTokens` 较基线下降 ≥15%，`avgCompletionTokens` 下降 ≥10%。
- 延迟：P95 ≤ 基线（SAG2 48ms / 向量 17ms），平均延迟下降 ≥20%。
- 缓存：高频问题（Top 20%）语义缓存命中率 ≥40%。
- 并发：在 30 并发压测下错误率不升、P95 不恶化（参考既有压测报告）。
- 质量红线：hit@1≥85%、hit@3≥92%、hit@5≥95%，幻觉率不上升。

### 7.3 验证方式

1. **离线评测**：沿用 SAG2 baseline 测试集与门槛（[docs/evaluation](file:///e:/ICT/Medical/docs/evaluation)），对比改造前后 hit@k/P95。
2. **全量回归**：每次改动后 `mvn -s .tmp\maven-https-settings.xml -o clean package`（target 增量异常时先 clean）。
3. **灰度对比**：按 `gray-percent` 分流，对比命中/未命中组的 token、延迟、质量指标。
4. **压测**：复用 `docs/performance/loadtest-30conc-*` 方法，验证并发承载。
5. **可观测**：`/api/admin/knowledge/rag/stats` + `RagTraceStore.recent()` 抽查决策理由。

---

## 8. 风险与权衡

| 风险 | 影响 | 缓解 |
|---|---|---|
| 语义缓存答案过时/匹配偏差 | 答非所问、引用过期 | 键含知识版本 + TTL + 近似阈值 0.95 + 仅缓存可溯源答案；写操作联动失效 |
| 过度压缩上下文丢细节 | 回答质量下降、幻觉增加 | 质量红线（hit@k/幻觉率）+ 灰度回退 + 预算分级保留正文 |
| 路由误跳过 | 该检索未检索 | 词表命中强制检索（现有保护）+ 轨迹留痕 + 幻觉率监控 |
| 增量检索漏召回 | 该扩路未扩 | validator 判不足仍会扩路，灰度开启，对比实验达标再全量 |
| 缓存/路由策略需持续调优 | 维护成本 | 全部配置化 + 指标驱动 + 明确回退开关 |
| 多副本缓存一致性 | 各副本命中率不一 | Redis 后端（`app.shared-state=redis`）+ 版本失效 |

**与算法优化的边界**：本方案只做工程提效（降本、提速、提并发），**不换模型、不改提示词语义**；若需提升回答质量，另行走算法优化（模型/提示词/知识库）。

---

## 9. 实施里程碑

| 阶段 | 内容 | 关键交付 | 准入 | 准出 |
|---|---|---|---|---|
| **P0（立即）** | Token 预算裁剪（3.1/3.4）、路由强化（5.1）、召回量收敛（5.4）、工具缓存 TTL 统一（4.3） | 配置项上线 + 指标对比 | 基线报告确认 | 全量回归绿 + token/延迟达标 |
| **P1（P0 后）** | 语义缓存（4.1）、检索结果缓存（4.2）、增量式检索（5.2）、索引优化（5.3） | 缓存命中率报告 + 灰度对比 | P0 指标达标 | 缓存命中率≥40% + 质量红线不破 |
| **P2（按需）** | 多轮压缩（3.2）在智能体接入 RAG 时启用、SAG2 权重自学习调优 | 多轮压缩设计落地 | 多轮需求确认 | 历史 token 下降且质量不降 |

每阶段遵循：**改造 → 单测 → 全量回归 → 灰度观测 → 达标全量/不达标回滚**。具体自然日排期随 SAG2 上线（T=2026-12-24）后的迭代计划确定。

---

## 9.1 P0 实施状态：ContextBudgeter（已落地）

**已实现（P0 范围）**
- 核心接口 `ContextBudgeter` 与默认实现 `DefaultContextBudgeter`：按相关性顺序纳入、字符额度扣减、低分丢弃、单条截断、图谱独立预算、非法预算显式报错。
- 领域模型：[Budget.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/context/Budget.java)（总预算/图谱预算/单条上限/最低分）、[ContextSlice.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/context/ContextSlice.java)（标题/正文/来源行/类型/分数）、[Allocation.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/context/Allocation.java)（纳入/丢弃原因/已用/剩余/truncated + 渲染）。
- 扩展点：[BudgetPolicy.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/context/BudgetPolicy.java)（策略可替换）+ [DefaultBudgetPolicy.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/context/DefaultBudgetPolicy.java)（文本 800 / 媒体 400 / 图谱独立）。
- 适配器：[ContextSlices.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/context/ContextSlices.java)（命中 Map / 图谱 → 切片），预留后续接入 `RagAnswerService.generate`。
- 编码规范：中文 javadoc、record、`@Component`、同包单测，与既有 `RagFusion` / `RagQueryPlanner` 风格一致。

**测试与验证证据**
- 新增 [DefaultContextBudgeterTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/rag/context/DefaultContextBudgeterTest.java)（18 例）+ [ContextBudgetSupportTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/rag/context/ContextBudgetSupportTest.java)（13 例），共 **31 例**，覆盖正常 / 边界 / 异常三类。
- 通过率 **100%**（31/31，0 失败 0 错误 0 跳过）。
- 核心逻辑覆盖率（JaCoCo 命令行临时生成，未改动 pom）：**行 134/134、分支 80/80、方法 27/27、指令 746/746 = 100%**。
- 全量回归：`mvn -s .tmp\maven-https-settings.xml -o test` → **1440 tests，0 失败 0 错误 2 skipped**。

**不在 P0 实现（待扩展点）**
- 未接入 `RagAnswerService.generate`：为避免改动主链路、保持零行为变化，预算器以独立模块交付；接入方式为 `care.rag.context.budget.enabled` 开关 + `ContextSlices.fromHits` 适配。
- 未实现按 token（而非字符）的预算、多轮滚动压缩（§3.2）、语义缓存与检索结果缓存（§4）、增量式检索（§5.2）。
- `ContextSlices.fromHit` 的字段映射为预研实现，接入时需与真实命中字段逐一核对。

---

## 9.2 P1 实施状态：RagSemanticCache（已落地）

**已实现（P1 范围：语义缓存精确级 + 主链路接入）**
- [RagSemanticCache.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/cache/RagSemanticCache.java)：独立 `@Component`，复用既有 `SharedStateService` 做存储后端，默认值全部来自配置（默认关闭）。
- 键设计：`ylysh:rag:sem:SHA-256(normalize(question)|elderId|knowledgeVersion)`，归一化与 `RagQueryPlanner.normalize` 同口径；知识版本变更即整体失效，另提供 `delete` 单条手动失效。
- 只缓存安全答案：`grounded=true` 且引用中存在非空 `chunkKey`（拒答/寒暄天然被排除），对应 §4.1「不得缓存无引用/低置信/拒答/边界结论」。
- 灰度：按摘要稳定分桶，读与写共用同一判定，避免「写了不读」；越界比例自动收敛到 0–100。
- 降级不阻塞：后端读写异常、JSON 损坏/跨版本（值前缀 `v1:`）、SHA-256 缺失一律按未命中处理并清理坏键，绝不向主链路上抛。
- 接入点：[RagAnswerService.answer()](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/rag/RagAnswerService.java#L291) 入口命中即短路返回（`retrieval.cacheHit=true`，`latencyMs` 记为查缓存耗时），正常返回前写入；命中同样计入 `RagMetrics`。
- 配置（[application.yml](file:///e:/ICT/Medical/src/main/resources/application.yml) `care.rag.cache.semantic`）：`enabled=false`、`ttl-seconds=300`、`similarity-threshold=0.95`、`gray-percent=10`、`knowledge-version=v0`，全部可环境变量覆盖。

**测试与验证证据**
- 新增 [RagSemanticCacheTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/rag/cache/RagSemanticCacheTest.java)（21 例）+ [RagSemanticCacheWiringTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/rag/cache/RagSemanticCacheWiringTest.java)（2 例），共 **23 例**，覆盖正常 / 边界 / 异常三类。
- 通过率 **100%**（23/23，0 失败 0 错误 0 跳过）。
- 核心类覆盖率（JaCoCo）：`RagSemanticCache` 指令 596/596、分支 70/70，`Policy` 44/44、`CachedAnswer` 106/106 = **100%**。
- 全量回归：`mvn -s .tmp\maven-https-settings.xml -o test` → **1463 tests，0 失败 0 错误 2 skipped**。

**不在 P1 实现（待扩展点）**
- 近似级（向量近邻，阈值 `similarity-threshold`）：保留 `lookupNeighbor` 扩展点，默认空实现；接入 embedding 近邻召回后覆写即可，不影响当前精确级行为。
- 未做检索结果缓存（§4.2）、工具调用缓存（§4.3）与分层策略（§4.4）联动；未把缓存计数并入 `RagMetrics.snapshot()`（当前由 `RagSemanticCache.stats()` 独立暴露）。
- 命中路径未写入轨迹决策类型 `CACHE`，也未触发 `recordRetrieval`，保持既有指标口径不变；灰度对比与命中率达标（≥40%）需上线观测后再评估全量。
- 知识版本目前依赖人工 bump `knowledge-version`；后续可与索引重建事件联动自动递增。

---

## 9.3 P2/P3 实施状态（图增强 + late-interaction 预研）

**P2 图增强（代码就绪，默认关，待灰度）**
- [LlmGraphEnricher.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/LlmGraphEnricher.java)：定向抽取实体/关系 + 实体归一化（停用词过滤、别名回链、短名与无原文证据丢弃、疑似词标记 `needsReview`）；`INTERACTS_WITH` 无同句线索词时降级为 `CO_OCCURS`。
- [KnowledgeGraphStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStore.java)：重建元数据纳入 `llm-extract` 等开关版本（开关切换即重建）、规则边优先去重、悬空率超阈值整体回退纯规则图。
- 配置：`care.rag.graph.llm-extract=false`、`llm-strict-relation=true`、`llm-stop-words`、`max-dangling-ratio=0.01`。
- 测试：[LlmGraphEnricherTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/knowledge/graph/LlmGraphEnricherTest.java) 18 例，`LlmGraphEnricher` JaCoCo 行/分支/方法 **100%**。

**P3 late-interaction（仅预研，不改主链路）**
- 设计文档：[rag-p3-late-interaction-prestudy.md](file:///e:/ICT/Medical/docs/testing/rag-p3-late-interaction-prestudy.md)。
- 结论：现状为切片级单向量 + 无 rerank，ColBERT 类需多向量模型与索引工程，存储放大约 5~15×；建议先以 BGE-M3 多向量做离线 POC，并保留「现状 + 交叉编码器 rerank」低风险对照，达标后再评估线上化。

---

## 10. 交付物清单

1. 本方案文档。
2. 新增组件：`RagSemanticCache`、`ContextBudgeter`（或等价实现）、缓存键/版本工具类。
3. 配置项与默认值（§6），全部可环境变量覆盖。
4. 指标扩展：`RagMetrics` 增加 `cacheHitRate` 等计数并在 `snapshot()` 暴露。
5. 验证证据：离线评测对比、压测报告、灰度对比记录。
6. 回滚预案：所有新增开关默认 false，异常时一键关闭即回到当前行为。

---

## 附录 A：一句话总结

Agent 性能优化通过 **Token 压缩（预算裁剪/滚动上下文/轻量筛选/推理调优）、多级缓存（语义/检索结果/工具/分层策略）、检索优化（路由/增量检索/索引工程/召回收敛）**，在尽量保障效果的前提下降低推理成本、缩短响应延迟、提升并发能力。

## 附录 B：答辩口述精简版

Agent 性能优化主要做三件事：**Token 压缩减少上下文冗余，语义缓存复用高频结果，检索路由和索引优化减少无效查询**，最终实现降本、提速、提升并发。
