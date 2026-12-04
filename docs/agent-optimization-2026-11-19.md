# 照护智能体优化记录（2026-11-19）

本轮不带新工具、不加新场景，只补三类"已经能跑但不够可信"的地方：
答复口径的一致性、数字事实的校验深度、模型通道的离线信号。

## 1. 事实槽位与归属校验（P0）

**问题**：`GroundingGuard` 原先只判断"答复里的数字有没有在工具结果中出现过"。
工具同时返回 `依从率 82`、`风险分 65` 时，答复写"依从率 65%"照样通过——
数字有出处，但挂在了错的指标上。这在照护场景比凭空编造更危险，因为它看起来可核对。

**改法**：
- 新增 `AgentFact`（metric / label / value / unit / window / aliases）与 `AgentFacts`（读写入口），
  工具返回值的 `facts` 键与 `data` 平级，不进 `data`，不改变对外契约。
- 已接入：`record.adherence`、`risk.score`、`report.weekly`、`record.alerts`、`plan.list`、
  `sos.pending`、`device.status`。
- `GroundingGuard` 增加归属判定：数字附近 14 字内出现的指标名，其值必须等于这个数字；
  值对不上即记为 `misattributed`（形如 `65→依从率`），与新老口径一起决定 `grounded`。
- 时间量词（天/日/周/岁/分钟…）不参与归属判定，否则"近 7 天依从率 65%"的 7 会被误判；
  "分"刻意不列入时间量词——风险分的单位就是"分"。
- `AgentFact.ratio()` 只用于 0~1 比例；已按百分数给出的值必须用 `of()`，避免 82% 被放大成 8200%。
- 依从率不可计算时槽位保留标签但不给值，于是"依从率 0%"仍会被拦下。

**验收**：`AgentFactAttributionTest`（6 条）覆盖串位、正确归属、共享后缀、不可计算、无槽位回退、数值格式。

## 2. 轨迹留档与自评（P0）

**问题**：`AgentGoldenSet`（142 条）的注释写明"评测的是离线规则通道"，
大模型通道改提示词、换模型都没有离线信号，只能等线上赞踩。

**改法**：
- `V24__agent_trajectory.sql` + `AgentTrajectory` + `AgentTrajectoryService`：
  每次问答记下问题、角色、通道、规划工具、执行工具、失败工具、事实校验结果、答复字数与耗时。
- `AgentTrajectoryScorer` 做自评，不要求问法与金标完全一致：
  计划覆盖率、漏查数（失败不算漏查）、事实通过率、平均字数、超长率、建议率、越界断言数、P95 耗时。
- 越界断言只针对陈述句："她已经吃过药了"命中；"她今天没吃药吗？"不命中（那是家属在问）。
- 写操作（`workorder.create`）不参与覆盖率——它本来就要确认后才执行。
- 端点：`GET /api/agent/trajectory/report?days=7`、`GET /api/agent/trajectory/recent?limit=20`；
  管理员看全量，其他人按账号过滤。`GET /api/agent/evaluation` 已并入 `trajectory` 段。

**口径边界**：四项都是形式指标，不判断医学正确性，不替代人工抽检。

## 3. 同步与流式编排统一（P0）

**问题**：`chat` 与 `streamChat` 各写一遍定稿逻辑，流式那份漏了润色，
且重写后无条件采纳（不比较是否更好），同一问题两个入口会给出两种答复。

**改法**：
- 抽出 `finalizeReply(...)`（事实校验 → 定向重写 → 模板兜底 → 失败注记）与
  `responseBody(...)`（统一响应字段），两个通道共用。
- 流式补上润色，`streamed` 标记随定稿结果更新，保证推送与最终答复一致。
- `plan(...)` 每轮只算一次，不再为"判漏查"和"驱动兜底"各算一遍。

## 4. 老人端开放问答（P1）

**问题**：老人端 `ElderNurseService` 只认 7 类意图，"我这两天腿有点肿"会得到
"我可以帮您：查今天吃没吃药…"——答非所问，还可能掩盖健康风险。

**改法**：
- 新增 `ElderNursePrompt`（独立版本号，与家属端 `AgentPrompt` 分开维护）：
  60 字内、一次一件事、不用术语与百分比、不判断病情、不加减停药、不知道就说不知道。
- 仅在 `UNKNOWN` 分支调用大模型；不取数、不触发通知、不建工单，失败退回原帮助话术，
  因此断网与未配置云服务时行为与改造前完全一致。

## 5. 长期沟通偏好（P1）

**问题**：`AgentMemoryStore` 只有 30 分钟 / 6 轮，跨天全丢，
称呼与忌讳话题每次会话都要重新交代。

**改法**：
- `V25__elder_agent_preference.sql` + `ElderPreferenceService`：
  只记"怎么说话"（称呼、忌讳话题），**不记任何医学事实**——过敏、诊断、剂量必须来自档案。
- 只认明确表达（"以后叫我王奶奶""别跟我提住院"），
  "别跟我说不用查病历"这类指令会被停用词挡掉，不当成忌讳。
- 每轮注入一行到系统提示；`GET/DELETE /api/agent/preferences` 供查看与撤销。

## 6. 缓存时效分级（P2）

`AgentTool` 增加 `cacheTtlSeconds`：设备状态 10s、呼救 10s、依从率与风险 60s、
计划 180s、档案 600s；未声明的工具仍沿用全局配置。电量不会显示过期，档案不会反复查库。

## 7. 已做能力的可见化与多轮回归（同日续）

上一轮把校验和留档做出来了，但这几项成果「在后端存在、在界面隐形」，本轮补上出口：

- `AgentAssistant.vue` 把事实校验拆成三态：`数字均可溯源` / `部分数字未在证据中找到` /
  `N 个数字挂错了指标`。后两者不是一回事——前者是没找到证据，后者是数字确实在工具结果里、
  只是安到了别的指标上，运营要按不同问题排查。`misattributed` 明细现在直接列在气泡下方。
- 管理后台新增「平台 → 智能体质量」页（`AgentQualityPanel.vue`），读 `/trajectory/report|recent`：
  样本数、计划覆盖率、该查没查、事实通过率、越界断言、P95 耗时，加需复核明细与最近轨迹表。
  轨迹不给人看等于没算。
- CI 前端 job 增加 `npx vitest run`，前端逻辑回归进入门禁（之前只跑 build，能编译就放行）。

### 多轮承接回归

单轮样本测不出「那昨天呢」：真实对话里第二轮不带主语，承接逻辑一旦退化，
它会静默退到页面兜底，拿别的数据凑一段话，而单轮回归永远是绿的。

- `AgentIntentPlanner` 新增 `followUp()` 与 `tools(question, previous, isMutating)`，
  承接判定从 `CareAgentService` 搬出；线上 `plan()` 与离线评测共用同一套规则，不再各写一份。
- 标注集 v1.6 新增 22 条多轮用例（`MT-01`~`MT-22`）：14 条两轮、3 条三轮，
  覆盖同指标承接、切话题不残留、写操作不被「还有呢」重放、
  「她怎么样」不算承接、超过 12 字的长句不算承接。
- 写操作清单统一到 `AgentTool.MUTATING_TOOLS`：工具注册、多轮复用、轨迹评分三处原本各写
  一份 `workorder.create`，新加写工具时必有一处漏掉。

### 回归与验收（续）

- 后端 `mvn -o test`：**514 通过，2 跳过**
- 前端 `npx vitest run`：**122 通过**
- 前端构建 `npx vite build --outDir dist-run43`，同步到 `src/main/resources/static`
  与 `target/classes/static`，两处入口哈希一致（`index-1_eBjkbw.js`）

## 回归与验收

```bash
# 后端全量
./.deploy/tools/apache-maven-3.9.9/bin/mvn -o test
# 本轮新增/相关
./.deploy/tools/apache-maven-3.9.9/bin/mvn -o test -Dtest='AgentFactAttributionTest,AgentTrajectoryScorerTest,ElderPreferenceServiceTest,GroundingGuardTest'
```

结果：511 个测试通过，2 个跳过（OCR 图像分层基准按环境跳过）。

## 已知边界与后续

- 归属校验依赖工具显式声明 `facts`；未声明的事实仍按老口径（存在性）校验。
- `aliases` 只放本指标独有说法：像"漏服"这种被「疑似漏服」「严重漏服」共用的词不能进别名表，
  否则同句连报时会把 2 次疑似漏服判成严重漏服。
- 轨迹自评只覆盖形式指标；答复质量的语义评判（LLM-as-judge）尚未接入，
  若要做，judge 必须与被测模型不同源，并保留人工抽检校准。
- 意图规划仍是词表 + 邻近正则（v1.8）。当"新增 20 条口语样本需要改 8 处以上正则"时，
  再切换为"embedding 召回 + 规则约束"，现在不是瓶颈。
- `agent_trajectory` 会持续增长，建议按月归档；`reply_text` 含健康信息，仅管理员与本人可见。
