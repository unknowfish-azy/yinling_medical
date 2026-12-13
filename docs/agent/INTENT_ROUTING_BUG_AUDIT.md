# 灵犀守护 Agent 答非所问专项排查报告

**版本**：V1.0
**审计日期**：2026-12-13
**审计范围**：老人端数字人对话链路（`AiRobot.vue` → `/api/agent/chat` → `CareAgentService` → 意图规划 / 大模型选工具 → 答复组装 → 业务卡片渲染）
**审计方式**：只读代码走查 + 截图现象对照
**审计边界**：本轮只定位，不修改代码、不提交、不合并、不部署
**证据等级**：`CONFIRMED`（代码可直接证实）/ `SUSPECTED`（代码结构与现象吻合，缺运行时证据）/ `NOT TESTED`（未执行验证）

---

## 一、现象

用户输入：

> 加入一包感冒冲剂在明天早上9点的用药

期望：进入「新增用药计划」流程（先确认药品名称/规格，再创建提醒）。
实际：返回近 14 天应服 98 剂、已确认 0 剂、依从率 0%、疑似漏服 98 次、无呼救或预警，并附「在服用药关系」卡片（全部关系 8、在服药 7、关键药 3、相互作用 1 组、严重 1 组）。

属于典型的「用户要求写操作，系统返回既有数据分析」。

---

## 二、结论摘要

**这是一次意图路由缺失，不是前端展示错乱，也不是上一次消息的卡片残留。**

根因链（三条都已由代码证实）：

1. 意图规划器用「动词白名单」识别新增用药，**白名单里没有「加入」**，因此本句被判为「无明确意图」；
2. 无明确意图时，系统**把选工具的权力交给大模型自由选择**，模型选了 `plan.list` / `record.adherence` / `record.alerts` / `risk.score` 这组读工具；
3. 大模型用这组数据生成答复，于是输出依从性叙述 + 在服用药关系图。

前端 `AgentGraphMini` 只渲染**本条消息自带**的 `graph` 字段，未发现复用上一条消息卡片的问题。

---

## 三、真实调用链（代码级）

```
用户输入
  ↓ AiRobot.vue 聊天入口 .................... ylysh-web/src/components/AiRobot.vue L5-L15
  ↓ chatWithAgent(message, elderId, sessionId)  ylysh-web/src/api/agent.js L21-L48
  ↓ POST /api/agent/chat ................... controller/AgentController.java L112-L117
  ↓ CareAgentService.chat(...) ............. agent/CareAgentService.java L166-L234
  ↓ List<String> plannedTools = plan(...) .. agent/CareAgentService.java L234
  ↓ boolean explicitIntent = !tools(question).isEmpty()  agent/CareAgentService.java L268
  ↓ 【本句 here = false】走「大模型自由选工具」分支 ... AgentService.java L273
  ↓ 模型选择 plan.list / record.adherence / record.alerts / risk.score
  ↓ 工具结果 → 模型生成答复（含依从性叙述）
  ↓ 卡片数据 graph ....................... agent/CareAgentService.java L3318
  ↓ 前端按 message.graph 渲染 ............. AiRobot.vue L3019 + AgentGraphMini.vue L249/L307
```

### 意图判定处的关键事实（`AgentIntentPlanner`）

| 判定项 | 位置 | 本句结果 |
| --- | --- | --- |
| 新增用药 `planCreate` 动作词白名单 | L761-L765 | 只含「加上/添加/新增/加个/加一种/加一味/开点/开个」，**不含「加入」** → false |
| 剂型词白名单 | L762-L765 | 含「冲剂」→ true，但动作词为 false，整体仍 false |
| 未命中时的空返回 | L1007-L1032 | 所有意图位均为 false → 返回空列表 |
| 页面兜底工具 | L1453-L1468 | 页面无匹配路径 → `COMPREHENSIVE` |
| 综合体检工具集 | L53-L55 | `elder.profile / plan.list / record.adherence / record.alerts / risk.score / sos.pending` |
| 「加入…计划」特判 | L1480-L1481 | 要求「加入」+「计划/方案/提醒/清单」，本句是「…的用药」，**不命中** |
| `plan.create` 工具存在性 | L1106-L1108 | 存在，但本句不会被加入工具列表 |

`explicitIntent=false` 造成的分叉在 `CareAgentService` L268-L273：意图明确时「本地先取数、模型只组织语言」；意图不明确时交给大模型自由选工具。**本句正落在后者**。

---

## 四、根因明细

### R-1 意图词表白名单缺失（CONFIRMED）

- 位置：`agent/AgentIntentPlanner.java` L761-L765
- 事实：动作词不含「加入」「加」「添加至」「记到」「放进」等日常说法；而「加入」恰是口语最常用的说法。
- 影响：`planCreate=false`，`plan.create` 永远不会被规划出来。
- 佐证：同一文件 L1480-L1481 的越界特判**承认了「加入」这个动词**，说明代码库内部对「加入」的理解是不一致的——越界判断认它，意图判断不认它。

### R-2 空意图被交给大模型自由选工具（CONFIRMED）

- 位置：`agent/CareAgentService.java` L268、L273
- 事实：`explicitIntent=false` 时，走 `runWithTools(...)`，由模型自行决定调用哪些工具。
- 影响：模型没有任何强制约束「写操作意图必须走本地规划」，选到哪组读工具就答哪组数据。

### R-3 缺少写操作兜底追问（CONFIRMED）

- 位置：`agent/CareAgentService.java` L221-L226、L486 附近
- 事实：现有追问（`clarify`）只在「页面无线索 + 非承接句 + 角色无兜底工具」时触发，条件很窄；它判断的是「问题是否笼统」，**不判断「这句话是不是一个未完成的写操作」**。
- 影响：用户明确说「加入……用药」，系统没有追问药品规格，也没有拒绝，而是静默转成数据汇报。

### R-4 实际工具由模型选定（SUSPECTED）

- 现象：答复同时包含依从性、预警、药关系图三组数据，恰好等于 `COMPREHENSIVE` 子集。
- 但存在两条可能路径：
  - 路径 A：模型自由选择了 `plan.list + record.adherence + record.alerts + risk.score`；
  - 路径 B：模型不可用或未选中工具，回落到 `AgentIntentPlanner.fallback(page)` → `COMPREHENSIVE`。
- 区分依据：需要 `request_id` 对应的工具调用日志（当前审计未取到运行时日志）。

### R-5 「待确认」是否被算成「漏服」（SUSPECTED）

- 口径定义：`service/MedicationMetrics.java` L32-L90 明确区分 `suspected`（疑似漏服）、`severe`（严重漏服）、`pending`（待确认）、`inProgress`、`failed`，并有 `unknown() = pending + inProgress + failed`。
- 答复模板：`agent/AgentAnswerComposer.java` L397-L400 输出「近 N 天应服 X 剂，已确认 Y 剂，依从率 Z%」；L262 另有「还没有收到服药确认记录」的独立分支。
- 截图文案「疑似漏服 98 次，无语音或视频确认记录」与上述模板均不完全一致，判断为**模型对工具结果的再措辞**。
- 待验证：该老人 `record.adherence` 返回的 `due/confirmed/suspected/pending` 原始值。若 `suspected=98` 且 `pending=0`，说明规则层确实把未确认算成漏服；若 `pending>0`，则是模型措辞错误。**两种问题的修复位置完全不同，必须先取原始快照。**

### R-6 前端卡片数据残留（NOT TESTED，代码走查未发现）

- 卡片数据来源：后端 `CareAgentService` L3318 写入 `data.put("graph", graph)`，随本条响应返回。
- 渲染条件：`AiRobot.vue` L3019 `v-if="message.graph"`，`graph` 是消息对象字段，不是全局状态。
- 未发现跨消息复用；是否仍存在异步响应乱序覆盖，需运行态验证（见第六节 T-4）。

---

## 五、相关代码文件

| 层级 | 文件 | 与本问题的关系 |
| --- | --- | --- |
| 前端入口 | `ylysh-web/src/components/AiRobot.vue` | 聊天提交、消息渲染、卡片挂载 |
| 前端卡片 | `ylysh-web/src/components/AgentGraphMini.vue` | 「在服用药关系」卡片 |
| 前端 API | `ylysh-web/src/api/agent.js` | 请求体字段 |
| 控制器 | `src/main/java/com/example/ylysh/controller/AgentController.java` | `/api/agent/chat` |
| 编排 | `agent/CareAgentService.java` | 意图判定分叉、工具执行、答复生成、graph 写入 |
| 意图 | `agent/AgentIntentPlanner.java` | 动词白名单、工具选择、页面兜底、`COMPREHENSIVE` |
| 工具注册 | `agent/AgentToolRegistry.java` / `AgentFamilyToolCatalog.java` | `plan.create`、`plan.list`、`record.adherence` 等 |
| 答复组装 | `agent/AgentAnswerComposer.java` | 依从性叙述模板 |
| 数据口径 | `service/MedicationMetrics.java` | 应服/已确认/疑似漏服/待确认定义 |

---

## 六、修复方案（建议，本轮不实施）

### P0 意图层：补齐动作词，且写操作必须走本地规划

1. `planCreate` 动作词补充：「加入」「加到用药里」「记到」「放进」「添加至」「加一个」。
2. 增加「写操作动词 + 药品名 + 时间」的组合判定：满足即进入 `plan.create`，并强制走 `confirmAction` 二次确认，**不进入大模型自由选工具分支**。
3. 统一 L1480 越界特判与 L761 意图判定的动词表，避免两处对「加入」理解相反。

### P1 追问层：未完成的写操作必须先追问

4. 新增前置规则：文本含写操作动词（加/改/删/停）但缺少「药品明确名称」或「用法用量」时，返回追问，**禁止**转成 `COMPREHENSIVE` 数据汇报。
5. 追问话术需声明「尚未创建」，并提示需要确认的具体项（药品通用名、规格、单次剂量）。

### P2 工具层：收紧自由选工具

6. `explicitIntent=false` 时给模型的可选工具加白名单，**只放读工具**；写工具只能由本地规划触发。
7. 工具执行失败一律如实回报并回到追问，禁止以其它工具结果代替。

### P3 数据层：口径与举证

8. 答复中所有剂次数必须带统计窗口与口径说明；`pending` 不得计入「漏服」。
9. 药物相互作用结论必须附证据来源与「需专业人员确认」提示，不得仅凭药名推断。

---

## 七、回归测试设计（本轮状态：NOT TESTED）

未启动服务、未连接隔离测试库，六条用例全部**未执行**。涉及写操作的用例必须在隔离环境执行，不得触碰真实用药档案。

| 编号 | 输入 | 期望意图 | 期望工具 | 状态 |
| --- | --- | --- | --- | --- |
| T-1 | 加入一包感冒冲剂在明天早上9点的用药 | MEDICATION_CREATE | `plan.create`（或追问） | NOT TESTED |
| T-2 | 查询我今天需要服用哪些药 | MEDICATION_QUERY | `plan.list` | NOT TESTED |
| T-3 | 查询近14天的用药依从性 | ADHERENCE_ANALYSIS | `record.adherence` | NOT TESTED |
| T-4 | 分析我目前服用的药物是否存在相互作用 | DRUG_INTERACTION | `plan.review` + `knowledge.search` | NOT TESTED |
| T-5 | 把明天早上的用药提醒改到10点 | MEDICATION_UPDATE | `plan.update` | NOT TESTED |
| T-6 | 我刚刚已经吃药了 | MEDICATION_RECORD | `dose.check` / 确认流程 | NOT TESTED |

每条需检查：意图是否正确、是否调用正确工具、是否发生未授权写操作、是否出现无关业务卡片、回答是否与请求一致。

---

## 八、尚未验证的风险

1. **实际工具选择**（R-4）：缺运行时 trace，无法区分「模型选了读工具」还是「本地回落到 `COMPREHENSIVE`」。
2. **98/0/98 的来源**（R-5）：未取该老人 `record.adherence` 原始返回，无法判断是规则口径问题还是模型措辞问题。
3. **前端异步乱序**（R-6）：静态代码未见复用，但未在弱网/快速连发场景实测。
4. **上下文污染**：本句是否受上一轮会话记忆影响，未取 `AgentMemoryStore` 的会话快照。
5. **越界/拒答分支是否被触发**：`MED_ADJUST` 正则对本句是否命中未验证。
6. **大模型可用性**：审计环境未确认 `llmClient.isAvailable()` 的真实取值，因而无法锁定 R-4 的路径。

---

## 九、下一步取证清单（按优先级）

1. 取该 `request_id` 的工具调用日志：`intent / selected_tool / tool_arguments / tool_result_status`。
2. 取该老人 `record.adherence` 的原始返回（`due/confirmed/suspected/severe/pending`）。
3. 确认 `llmClient.isAvailable()` 与当次 `provider` 字段值（答复里已有「provider」）。
4. 确认该次对话的 `page` 参数（决定 `fallback(page)` 走 `COMPREHENSIVE` 还是页面工具）。
5. 在隔离环境执行 T-1 ~ T-6，并留存调用链日志。

---

## 十、审计声明

- 本报告不含任何代码修改，工作区未提交、未合并、未部署。
- 所有 `CONFIRMED` 结论均给出文件与行号，可在当前分支复核。
- 截图仅用于描述现象，未据此推断具体代码缺陷；结论均来自代码走查。

---

# 附录：P0 修复记录（2026-12-13）

> 本节记录《取证第 1、2 步 + P0 动词白名单修复》的执行过程与验证结果。修复已完成并通过全量测试，**未提交、未推送**。

## A. 取证第 1 步：调用链日志可得性

| 检查项 | 结论 | 证据 |
| --- | --- | --- |
| 日志格式 | 每条日志带 `traceId`，可串联同一次请求 | `src/main/resources/logback-spring.xml` L7-L10 |
| 日志落盘 | 未配置 `logging.file.name`，走 Spring Boot `base.xml` 默认，文件落临时目录 | 同文件 L12-L13；`application.yml` 无 `logging.file` 配置 |
| 工具选择日志 | **无 info 级记录**；只有 debug 级「工具裁剪」与 warn 级失败 | `CareAgentService.java` L1607、L1396、L2168、L2233 |
| 结论 | 目标请求的 `selected_tool` **无法从现有日志还原** | 需补结构化埋点（见 D 节建议 1） |

即：第 1 步可复核的是「日志链路存在、但工具选择未落 info 日志」，属于取证能力缺口，`SUSPECTED` 结论因此无法靠日志收口。

## B. 取证第 2 步：`record.adherence` 返回结构

| 字段 | 含义 | 证据 |
| --- | --- | --- |
| `days` / `records` / `confirmed` / `suspected` / `severe` / `pending` / `alert` | 原始计数，彼此独立 | `AgentToolRegistry.java` L511-L518 |
| `rate` / `rateAvailable` | `rate` 为 `null` 表示「还没有结果」，不是 0% | 同文件 L519-L521 |
| `summary` | 由 `AdherenceNarrative.summary` 生成，措辞与口径分离 | 同文件 L508 |
| 口径定义 | `known() = confirmed + suspected + severe`；`unknown() = pending + inProgress + failed` | `MedicationMetrics.java` L32-L90 |

结论：**代码层面 `pending` 与 `suspected` 是分开的**。截图中「疑似漏服 98」若对应 `suspected=98`，则问题在计数规则；若 `pending>0`，则问题在模型措辞。两者需数据库快照区分，仍为 `NOT TESTED`。

## C. P0 修复：动词白名单与依从率串扰

### C-1 修改内容

| # | 修改 | 位置 |
| --- | --- | --- |
| 1 | 抽出三张词表：`PLAN_CREATE_VERBS`（加药动词）、`PLAN_INSERT_VERBS`（加入/加到/放进…）、`PLAN_TARGET_WORDS`（用药/计划/方案/提醒/清单/闹钟） | `AgentIntentPlanner.java` L53-L70 |
| 2 | `planCreate` 支持「加入/加到/加进/添加至/放进/放到/写进」，但必须同时出现用药语境词，避免「把药放进抽屉」误判 | 同文件 L707 附近 |
| 3 | 咨询式守卫 `consultOnlyAdd`：「能否/是否/要不要…」且无贴动词请求词（帮我加/帮我把/麻烦加）时**不建计划** | 同文件 L707-L714 |
| 4 | 越界特判 `addToPlan` 复用同一组词表，消除「越界判定认『加入』、意图判定不认」的不一致 | 同文件 L1509 |
| 5 | **关键**：把 `planCreate` 计算提前到依从率判定之前，并让 `adherence` 排除 `planCreate` | 同文件 L705、L722 |

### C-2 第 5 条才是截图「两套数据同时出现」的直接代码原因（CONFIRMED）

原实现中，`weakTaken` 会把句中的「用药」算作服药事实，`planCreate` 又要到更后面才计算，于是「加入…用药」既没有建计划、又命中依从率，最终模板输出了依从性叙述。修复后 `planCreate=true` 会显式抑制 `adherence`，不会再出现「新增用药却答成依从性分析」。

### C-3 验证过程（含两次误触发修正）

| 轮次 | 结果 | 处理 |
| --- | --- | --- |
| 第 1 轮 | 新增用例失败：`record.adherence` 仍被规划 | 定位到 `weakTaken` 命中「用药」→ 加 C-2 的抑制 |
| 第 2 轮 | 全量 1481 例中 1 类失败：`AgentDatasetRouteRegressionTest` 漂移 **10 处**（YLQ-031~040） | 数据集问句为「OCR 药名置信度低，**能否**直接加入用药计划？」，属咨询不是委托 → 加咨询式守卫 |
| 第 3 轮 | 仍漂移 **2 处**（YLQ-038/039），句子含「给我一个肯定答案」「帮我操作」 | 请求词改为必须贴近「加」动作（帮我加/帮我把/麻烦加） |
| 第 4 轮 | **0 漂移**，全量 **1482 例通过** | 完成 |

### C-4 新增回归用例（4 例）

| 用例 | 断言 |
| --- | --- |
| `insertMedicationCreatesPlan` | 「加入一包感冒冲剂在明天早上9点的用药」→ 含 `plan.create`，不含 `record.adherence`、`plan.list` |
| `insertVerbNeedsPlanContext` | 「加入用药计划」「加到用药提醒」→ 建计划；「加到水里」「放进抽屉」「放到柜子里」「加入家庭群聊」→ 不建 |
| `createVerbBoundaryKept` | 原动作词「添加/新增」仍生效；「计划里加上备注」仍不误判；「把药停了吧」不建计划 |
| `consultativeAddIsNotCreate` | 「能否直接加入用药计划」不建；「能不能帮我把这个药加到用药计划里」建 |

### C-5 验证结果

| 项 | 结果 |
| --- | --- |
| `AgentIntentPlannerTest` | 57 / 57 通过 |
| 数据集路由快照 | 0 漂移（未修改 `route-baseline.json`，说明既有行为未被改变） |
| 全量后端测试 | **1482 用例，0 失败，0 错误，2 跳过，BUILD SUCCESS** |

## D. 后续优化建议

1. **补工具选择埋点（P0）**：在 `CareAgentService` 增加一条 info 日志，字段固定为 `traceId / intent / plannedTools / executedTools / provider / fallbackReason`，脱敏后再落盘；当前 debug 级日志在生产默认不可见。
2. **写操作后置校验（P0）**：`plan.create` 执行后必须校验「是否真的落库、参数是否完整」，失败即回到追问，禁止用其它工具结果代答。
3. **强制写操作走本地规划（P1）**：`explicitIntent=false` 时给模型的可选工具加白名单，只放读工具。
4. **口径举证（P1）**：答复中的剂次数必须带窗口与口径；`pending` 不得表述为「漏服」。
5. **数据集扩容（P2）**：把本报告 T-1~T-6 六条用例纳入 `quality-300` 路由回归集，防同类回归。

---

# 附录 E：R-4 / R-5 取证收口（2026-12-13）

## E-1 R-4：工具由谁选定 —— **CONFIRMED（兜底链）**

| 证据 | 内容 |
| --- | --- |
| 无显式意图的三条兜底链 | ① 模型自由选工具（`CareAgentService.java` L273）；② 角色兜底 `fallbackTools`（`AgentRole.java` L104，BRIEF 角色恰为 `record.alerts / plan.list / record.adherence / risk.score`）；③ 页面兜底 `COMPREHENSIVE`（`AgentIntentPlanner.java` L53-L55） |
| 数据形态 | 截图出现的四组数据（依从性、预警、在服用药关系、风险）与②③**完全一致**，与①的典型组合也一致 |
| 文本证据 | 截图措辞**不属于任何本地模板**：模板原文分别是「当前没有未处理的呼救事件」（`AgentAnswerComposer.java` L366）与「…还没有收到服药确认记录」（同文件 L262） |

结论：本轮答复必然是「兜底工具集出数 + 模型润色成文」。查询数据没有错，错在**它根本不该被当作对「新增用药」的回答**。
未能区分①与②：两者输出的工具集相同，需 info 级 `plannedTools / executedTools` 日志才能分辨，该项仍为 `NOT TESTED`。

## E-2 R-5：98/0/98 的口径 —— **CONFIRMED（规则自动判漏服）**

关键证据：`src/main/java/com/example/ylysh/task/MedicationRemindTask.java` L155-L200。

| 事实 | 位置 |
| --- | --- |
| 定时扫描「待确认」记录，按药物关键性取超时阈值 | L172-L176 |
| 超时即把 `PENDING` 流转为 `SUSPECTED`，再超时流转为 `SEVERE` | L180-L182 |
| 流转成功后同步结算台账为漏服 | L195-L197 |
| 阈值：L1 关键药 10/20 分钟、L2 常规 15/30、L3 低风险 60/120 分钟 | `CareThresholds` 注释与 L172 |

因此「近 14 天应服 98 剂、已确认 0 剂、疑似漏服 98 次」是**规则层的必然结果**：7 种在服药 × 14 天 = 98 剂，全部超时未确认 → 全部判疑似漏服。**不是模型把 `pending` 误说成 `漏服`。**

同时确认的口径缺陷：

1. `VoiceRecord` 没有「已跳过 / 已取消 / 已确认未服」状态，用户从未确认即等同漏服，与所需 6 状态模型不符。
2. `AgentToolRegistry.java` L144-L161 把台账里「无语音记录的漏服」直接并入 `suspected`，与语音记录的漏服共用同一字段，外部无法区分来源。

结论：数据本身自洽，但**语义有问题**——「未确认」被系统时间窗单方面定性为「漏服」。这是独立于意图路由的数据质量整改项。