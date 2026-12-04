# 银铃药守 · 深度评审：还能补什么，让系统更智能、更精准

> 评审时间：2026-11-14 ｜ 评审范围：`src/main/java`（307 个文件）、`ylysh-web`（27 个页面）、`docs/`、`evaluation/`
> 定位：不重复 `docs/competition.md` 第十二节已列出的演进路线（多轮 ReAct、工具独立 schema、MCP tools/call、云上部署等），只写**新发现**的问题与增量能力。
> 每条都标注：证据（文件:行）→ 影响 → 修法 → 工作量。

---

## 一、结论先说

项目当前最大的风险不是"功能不够多"，而是**三处口径不一致会让核心数字互相矛盾**，以及**数据模型缺了临床维度，导致"精准"这件事在源头被卡住**。

- 依从率、风险分、模型训练标签用了**三套不同的分母**，同一时刻能算出三个不同的"依从率"；
- 风险模型的 AUC 是**同一位老人跨训练/测试集**算出来的，属于"个体内预测"，不是"个体间泛化"；
- 干预效果是**单组前后对比**，会被均值回归和季节波动高估，而你手里其实已经有可用的对照组数据（被忽略的预警）。

这三点都会被懂行的评委或社区医生一句话问穿。修它们不需要新功能，只需要改口径和加分组，属于**最高性价比**的投入。

下面按"精准度硬伤 → 数据模型 → 智能体能力 → 模型与因果 → 评测闭环"五层展开。

---

## 一·补 整改状态（2026-11-14 当日回填）

评审当天完成了一轮集中整改，逐条对照如下。「已修复」= 代码 + 单测/回归均落地；「部分」= 关键路径已改，配套表结构或前端展示未做；「未做」= 仍留在待办。

| 编号 | 事项 | 状态 | 落地位置 / 说明 |
| --- | --- | --- | --- |
| A1 | 依从率分母统一 | ✅ 已修复 | `service/MedicationMetrics`（状态常量 + Snapshot，无证据返回 `-1`）+ `service/DoseSchedule`；评分、工具、周报、统计四处统一调用；新增 `MedicationMetricsTest` 5 例 |
| A2 | 「应服剂次」概念 | ✅ 已修复 | `V11__dose_task.sql` 建台账（唯一键 `plan_id+due_date+due_time`）+ `service/DoseTaskService`（物化、结算、人工补记、停用取消未来）+ `service/DoseLedger`（台账优先、缺失回退，`source` 标注 `ledger/plan_estimate/mixed`）+ `task/DoseTaskMaterializeTask` 每日 00:10 物化 8 天；评分、统计、工具、DiD、Uplift 五处取数统一改走台账；`/api/dose-task/*` 与计划页台账卡片；`DoseLedgerTest` 6 例 |
| A3 | 多老人静默答错人 | ✅ 已修复 | `CareAgentService.matchElderByName` + `clarify` 字段：重名/只说称呼时追问，不再默认第一位老人 |
| A4 | 工具失败被静默吞掉 | ✅ 已修复 | `executePlan` 记录 `status=failed` 步骤；回复追加「哪部分数据没取到」，响应带 `failedTools`/`dataIncomplete` |
| B | 药品主数据与关键性分级 | ✅ 已修复 | 词典层保留 `catalog/DrugCatalog`（60 余种，成分/别名/关键性/餐前后），新增 `V12__drug_clinical.sql`：`drug` 表 24 种高风险药（剂量区间、肾/肝功能提示、老年慎用）+ `elder_clinical` 表（体重/eGFR/ALT/Child-Pugh/过敏/诊断）；`service/DrugKnowledgeService` 表覆盖词典、缺表自动回落；`service/DoseRules` 五类规则 + `DoseCheckService` 门面 + 第 13 个工具 `dose.check`；`DoseRulesTest` 7 例 |
| C1 | 数字事实校验拦截 | ✅ 已修复 | `agent/GroundingGuard`：生成后校验数字可溯源，失败先让模型改写一次，仍失败改用模板并标注「模板兜底」；`GroundingGuardTest` 4 例 |
| C2 | 工具独立 schema + 参数抽取 | ✅ 已修复 | 13 个工具各自声明 `parameters`，`/api/agent/mcp/tools` 与 `tools/list` 按各自 schema 导出；`parseArguments` 自动补 `days`/`date`/`drug`（「上周」→7 天、「前天」→日期、药名走词典） |
| C3 | 多轮 ReAct | ✅ 已修复 | `CareAgentService` 改为最多 3 轮 / 8 次调用，上一轮结果回灌模型，每轮轨迹都进 `steps` |
| C4 | 多模态直接进 Agent | ✅ 已修复 | 新增 `photo.verify` 工具：汇总近 N 天取证结果或按 `recordId` 重新 OCR 比对，结论文案区分一致/需复核/不一致/未能识别；读取文件限于 `voice.upload-dir`，越界路径直接拒绝；核验结果回写记录 |
| D1 | 训练/CV 按老人分组 | ✅ 已修复 | `LogisticRegressionTrainer`：外层/校准切分优先 `groupedSplit`，5 折改为 `groupFolds` 按老人分折；`CrossValidation` 新增 `grouped/groups/splitNote`；老人不足 4 位自动退化并显式警告；`LogisticRegressionTrainerTest` 增 2 例 |
| D2 | 多模态特征入模 | ✅ 已修复（15 维） | `RiskFeatures` v2：11 维语音/行为 + **3 维设备**（近 7 天心率异常/跌倒/夜间开盒）+ **1 维图像**（近 14 天取证不一致率）；`RiskFeatureExtractor` 支持按时间截断的设备事件（训练不泄漏未来），`RiskModelService`/`ModelEvaluationService`/`RiskScoringService` 三处取数同源；`RiskModel` 改为**按特征键对齐**，旧 11 维模型仍可服务并由 `featureCoverage()` 自曝缺 4 维；新增 `RiskFeatureExtractorTest`(7)、`RiskModelBackwardCompatTest`(5) |
| D3 | 效果评估改 DiD | ✅ 已修复 | `service/EffectAnalysisService`：转单预警为干预组、被忽略预警为对照组，输出净效应 + Welch 标准误 + 近似 95% 区间；样本不足直接标注；接入 `GET /api/statistics/effect` 的 `did` 字段；5 个单测 |
| D4 | Uplift 优先干预名单 | ✅ 已修复（PSM 版） | `service/PropensityMatcher`（纯函数：逻辑回归 PS + 1:1 最近邻 + 卡钳 0.2×sd(logit PS) + SMD 平衡性检验 + ATT）；`EffectAnalysisService` 同时输出 `did` 与 `psm`；`UpliftService` 优先取 PSM 的 ATT（`effectSource=psm`），缺失退回 DiD，再退回 `gap_only`。仍**不是 Uplift 模型**，但已从"直接相减"升级为"校正可观测混杂的效应估计"，`overfitRisk`/`balancedAfter` 会主动自曝局限 |
| E1 | 金标集自证问题 | ✅ 已修复 | 142 条（首轮 65 条含 10 条对抗 ADV-01~10、5 条安全 SAFE-01~05；二轮按真实口语扩充到 15 条对抗、10 条安全，补口语服药变体、多意图、取消类否定与剂量咨询；三轮接入既往病史，补 10 条病历用例与 5 条对称反例；四轮再补 12 条（病程、过敏忌口、器官+能吃、睡眠胃口、在家与否定查询），对抗 19 条、安全 12 条）；兜底不再计为通过，单独输出 `fallbackRate`；拒答准确率单独统计并要求 100% |
| E2 | 答案质量评测 | ✅ 已修复 | `agent/FactConsistencyScorer`（纯函数：数字→指标绑定→与事实比对，识别**张冠李戴**而非只认字符串存在）+ `evaluation/fact-consistency-set.json`（24 条：18 通过/6 失败/5 复核）+ `FactConsistencySet` 加载器 + `FactConsistencyBenchmarkTest`（漏判率必须 0、误判 ≤10%、可溯源 ≥90%）；`GET /api/agent/evaluation` 增加 `factConsistency` 块，与 `groundedness`（生成时字符串匹配）明确分工 |
| E3 | 提示词与意图表版本 | ✅ 已修复 | `agent/AgentPrompt`（版本号 + 变更记录 + 主提示/润色提示单一来源）、`AgentIntentPlanner.VERSION`、`AgentGoldenSet.VERSION`；评测输出带三者版本，问答响应与审计日志带 `agentVersion`，`AgentPromptTest` 4 例 |
| E4 | 知识缺口日志 + 知识库扩容 | ✅ 已修复 | 知识库 15 → **104 条**，每条带分类/来源/发布机构/复核日期/标签，标签与分类参与加权，弱相关直接丢弃；未命中写 `knowledge_gap`（V10 迁移），`GET /api/admin/knowledge/gaps` 按频次聚合 |
| F | 阈值硬编码 | ✅ 已修复 | `config/CareThresholds` 统一外置（预警分、漏服分级、照片比对、语义下限、工具缓存），`application.yml` 可配环境变量覆盖；工具结果缓存已落地（`agent/ToolResultCache`，默认 60 秒、写操作后失效、命中步骤标 `cached`）；**OCR 核验评测集已建**：`OcrTextMatcher` 纯函数比对层 + `evaluation/ocr-verify-set.json`（100 例）+ `OcrVerifyBenchmarkTest` 四项门槛 + `scripts/ocr-benchmark/`（生成器与真实照片清单）；**离线语音唤醒（文本层）已做**：`agent/WakeWordDetector` 在 ASR 文本上判断是否叫助手，同音变体走白名单（不用通用编辑距离，避免「今天吃药了吗」被「药守」唤醒），`POST /api/agent/wake` + 对话入口自动剥离唤醒词；明确标注**不是声学唤醒**。**OCR 图像层通道已通**：`service/ImageQuality`（亮度/清晰度/尺寸三项前置校验，糊图不白跑云端）+ `scripts/ocr-benchmark/image-layer.py`（照片→OCR→JSON）+ `OcrImageLayerBenchmarkTest`（复用同一套判定规则，缺照片时跳过而不造数据） |

**一句话**：A1~F 十九项全部闭环（含此前标为部分的 D2 / E2 / F）。剩下的不是「没做」，而是**必须有外部输入才能做**：真实药盒照片集（需社区采集）与前瞻性研究数据（方案书已成文，`docs/prospective-study-protocol.md`）。

**第二轮补记**：在同一天的第一次整改之后，又补了工具结果缓存（`ToolResultCache`）、照片核验工具（`photo.verify`）、提示词/意图表/标注集版本化（`AgentPrompt`）与优先干预名单（`UpliftService`），后端单测从 78 项增到 92 项。

**第三轮补记（口径闭合）**：补上最后两块口径欠账——应服剂次台账与药品/临床主数据。
台账让依从率的分母从「用今天的计划回推历史」变成「当时真正应服几剂」，
计划变更只影响未来；`drug` + `elder_clinical` 让系统第一次能回答
「这个肾功能、这个剂量合不合适」，并把结论做成第 13 个工具 `dose.check` 交给智能体调用。
新增 `DoseLedgerTest`(6)、`DoseRulesTest`(7)，后端单测 92 → **105 项全绿**；前端新增计划页台账卡片，vitest 15 项保持全绿。

**第四轮补记（真 MCP Server）**：此前 `GET /api/agent/mcp/tools` 只导出 `tools/list`，
对外说法是「MCP 兼容」，实际平台拿不到执行入口——这属于把「可迁移」说成了「已集成」。
本轮补上 `POST /api/agent/mcp`（JSON-RPC 2.0）：`initialize` 做版本协商并只声明 `tools` 能力，
`tools/list` 输出 13 个工具的独立 `inputSchema`，`tools/call` 真实执行到 `AgentToolRegistry`。
三条硬约束由服务端强制：`elderId` 必须是当前账号绑定的老人（越权单独记 `mcp.tools_call.denied` 审计）；
写操作要求 `arguments.confirm=true`，否则只返回 `pending_confirmation` 不落库（MCP 通道没有 UI 可做二次确认）；
协议错误走 JSON-RPC `error`，工具执行失败走 `result.isError`，两者不混。
`GET` 返回 405 + `Allow: POST`（不提供 SSE），非法 JSON 返回 `-32700` 而不是业务层 `{code:1}`。
新增 `McpProtocolTest`(7)、`McpServerServiceTest`(10)，后端单测 106 → **123 项全绿**；
真机验证：`tools/list` 返回 13 个工具、`record.adherence` 正确取数、
`workorder.create` 无 confirm 被拦（工单表 27 条不变）、带 confirm 后落库（28 条）、越权 `elderId=99` 被拒。

**第五轮补记（主动对话）**：此前的「主动」止步于生成预警 + 发通知，本质还是等人来点。
本轮让系统真的先开口：`V13__agent_proactive_dialog.sql` 建 `agent_proactive_dialog`，
巡检命中后为每位绑定家属各开一段对话，含开场白、`facts` 依据清单与快捷回复；
`agent/ProactiveDialogComposer` 是纯函数模板层——**刻意不用大模型**，
因为这段话在家属没提问时主动出现，数字错了无从核对。
`ProactiveDialogService` 负责落库（唯一键 `elder_id+user_id+trigger_type+create_date`，
一天一次、不覆盖已读）、未读查询、已读/已回复/忽略与越权拦截；
`AgentController` 新增 `/api/agent/proactive` 等 5 个端点，前端助手页打开即展示「主动提醒」气泡，
快捷回复点下去就是一次普通提问，走完整工具编排与审计。
新增 `ProactiveDialogComposerTest`(6)，后端单测 123 → **129 项全绿**。
真实口径 bug：开场白读 `stats.taken`，而风险评分输出的是
`stats.confirmed`，结果拼出「已确认 0 剂（依从率 64.0%）」。已改为 `confirmed` 并在注释里写明字段来源。

**第六轮补记（效应估计与评测闭环）**：这一轮补的是"数字有没有资格被相信"的三件事。

1. **倾向得分匹配（PSM）**：`service/PropensityMatcher` 是纯函数层——逻辑回归拟合倾向得分
   （Newton-Raphson + 协变量标准化 + 岭项防共线），1:1 无放回最近邻、卡钳 `0.2×sd(logit PS)`、
   卡钳内配不满时显式退化为不限距离并置 `caliperRelaxed=true`，输出匹配前后的 SMD 与 ATT。
   `EffectAnalysisService` 现在同时给 `did` 与 `psm` 两套估计，并在 `relationToDid` 里写明
   "不取平均、以区间是否跨 0 为准"；`UpliftService` 的预期提升改为优先取 ATT（`method=psm_att`），
   缺失退回 DiD，再退回 `gap_only`。效果中心新增 PSM 卡片（匹配对数、卡钳、前后 SMD 对照表）。
2. **照片核验评测集**：把 `EvidenceVerificationService` 里的相似度与阈值抽成 `OcrTextMatcher`，
   100 例标注集（一致 45 / 不同药 40 / 不可读 15）跑同一套规则，输出**漏检率 / 误判率 / 统一率 / 复核率**
   四项指标并设门槛。当前基线：漏检率 0%、误判率 0%、统一率 95%、复核率 5.9%。
   顺带补上"商品名归一"（拜阿司匹灵 → 阿司匹林，得分 0.95），以及"肠溶片/缓释胶囊"等剂型后缀。
   **没有伪造图片**：图像层需要真实照片，只给 `photo-manifest.csv` 采集模板，避免用合成图自证识别率。
3. **前瞻性验证方案书**：`docs/prospective-study-protocol.md`——整群随机、12 周干预、主终点为
   应服剂次依从率、含样本量估算、SAP（混合模型 + 多重插补 + 预设亚组 + FDR）、伦理与知情同意要点、
   CRF 最小字段集。同时写明"若只能做观察性研究，就用同一套 PSM 代码作敏感性分析"。

新增 `PropensityMatcherTest`(8)、`OcrTextMatcherTest`(7)、`OcrVerifyBenchmarkTest`(2)，
`EffectAnalysisServiceTest` 增 1 例，后端单测 129 → **148 项全绿**。

**第七轮补记（补完最后四项）**：这一轮把此前标为「部分」的三项清掉，并补上两项"必须有外部输入"之外的部分。

1. **多模态入模（D2）**：`RiskFeatures` 升到 15 维——11 维语音/行为
   + 3 维设备（近 7 天心率异常、跌倒、夜间开盒）+ 1 维图像（近 14 天取证不一致率）。
   关键是三件事：①设备事件按样本时间点**截断**，训练不泄漏未来；②没有设备/照片数据时这四维取 0，
   表示「没有证据」而不是「低风险」（漏服率类特征缺失仍走先验 0.15，两种缺失语义不同）；
   ③`RiskModel` 改为**按特征键对齐**，旧 11 维模型继续可用，`featureCoverage()` 会明说缺哪四维，
   不会一边用旧模型一边对外宣称"已用多模态"。
2. **离线事实一致性（E2）**：`FactConsistencyScorer` 补上 `GroundingGuard` 抓不到的那类错误——
   数字在证据里确实存在，但**挂错了指标**（"依从率 82%" 而实际 61.5%）。
   标注集 24 条（18 通过 / 6 失败 / 5 复核），门槛按风险排：漏判率必须 0、误判率 ≤10%、可溯源率 ≥90%。
3. **文本层唤醒（F 收尾）**：`WakeWordDetector` 在 ASR 结果上判断"有没有叫助手"。
   第一版用编辑距离做同音容错，结果「今天吃药了吗」里的「药了」与「药守」只差一个字，
   直接把闲聊唤醒成指令；改成显式白名单（小玲/晓铃/小灵）后误唤醒归零。
   接口与文档都写明**不是声学唤醒**，不做"本地唤醒词"的过度承诺。
4. **OCR 图像层通道（F 收尾）**：`ImageQuality` 先算亮度/清晰度/尺寸，糊图直接给重拍建议、
   不白跑云端；图像层评测拆成"Python 识别 → JSON → Java 判定"，判定规则与线上同一份。
   缺照片时测试跳过并打印 SKIP，**不产出任何指标**。

新增 `RiskFeatureExtractorTest`(7)、`RiskModelBackwardCompatTest`(5)、
`FactConsistencyBenchmarkTest`(4)、`WakeWordDetectorTest`(7)、`ImageQualityTest`(6)、
`ModelDriftLegacyDimensionTest`(3)，
后端单测 148 → **181 项全绿**（另有 1 项按设计跳过：图像层等真实照片）。

**旧模型兼容的第二个坑（真机上踩到的 500）**：特征集扩到 15 维后，`/api/model/card` 直接
`NullPointerException` —— `ModelDriftService` 按 `RiskFeatures.size()` 遍历，旧模型只有 11 维的
`means/stds`，数组越界；补了维度保护后又在汇总处二次崩：新增维度的 `smd` 为 `null`，
`((Number) item.get("smd")).doubleValue()` 拆箱炸掉。
修法是三条：①按模型实际维度遍历；②未训练维度单独输出并标 `未参与训练`，**不填 0**
（填 0 会让「没有数据」看起来像「分布很稳定」，是更危险的错误）；③汇总跳过 `smd` 为 `null` 的条目，
并额外返回 `monitoredDims/totalDims/coverageNote`，明说「结论只对这 11 维成立」。
现在模型卡返回：`covered=11/15`、`missing=[heartAlert7, fall7, nightBox7, photoMismatch14]`、
`drift.features` 15 条、末尾 4 条 `未参与训练`，不再 500。



---

## 二、A 层：会让数字失真的口径问题（优先修，1~2 天）

### A1. 依从率分母把"尚未发生"和"识别失败"都算成了"没吃" ⚠️ 最高优先

**证据**

- `RiskScoringService.java:67-74`：`total = records.size()`，其中包含 `status=0 待确认`、`1 转写中`、`2 审核中`、`4 失败`、`5 需关注`；`adherence = confirmed / total`。
- `AgentToolRegistry.java:192-203`：工具返回给智能体的"依从率"用同一套分母。
- `RiskFeatureExtractor.java:136-140`：训练特征却用 `known7 = confirmed7 + missed7` 作为分母，**只算有明确结果的样本**。

**影响（三个可直接看到的坏现象）**

1. 早上 8:00 刚发出 3 条提醒、老人还没确认，依从率立刻从 92% 掉到 70%，风险分同步跳升——**分数随一天中的时间漂移**，而不是随行为变化。
2. 语音识别失败（`status=4`）被算作"未服药"，等于**系统自己的故障被记在老人账上**。
3. 展示的依从率与模型训练口径不同，`docs/model-evaluation.md` 第二节声称"排除未知结果"只对训练成立，对界面不成立——文档与实现不一致。

**修法**

- 定义统一口径：`依从率 = 已确认剂次 / 已知结果剂次`，`已知 = 3 + 6 + 7`；`待确认/失败/转写中` 单独作为"数据待补"指标展示，不进分母。
- 抽一个 `AdherenceCalculator`（或 `MedicationMetrics`），三处（评分、工具、周报）统一调用，杜绝以后再分叉。
- 前端把"待确认 N 条"从依从率里拆出来单独显示，反而更有说服力。

### A2. 没有"应服剂次"概念，新增/停用计划会让历史依从率被稀释

**证据**：`MedicationPlan` 只有 `remindTime`（一个时间点一条记录），无生效日期、无频次、无疗程；`adherence` 只数记录条数。

**影响**：老人 7 天前新增一种药，前 7 天本就没有该药的记录，依从率被"少记录"稀释；停用一种药后历史记录仍留在分母里。计划变更越多，指标越不可比。

**修法**：新增 `dose_task`（应服剂次台账）：`elder_id / plan_id / scheduled_at / actual_at / actual_dose / evidence_type / status / source`。由 `MedicationRemindTask` 每天预生成当日剂次（或按计划展开），确认时回写。之后：

- 依从率 = `status=confirmed / (scheduled_at < now)`，分母天然是"应该吃的次数"；
- 干预前后对比、模型标签、SLA 全部复用这张表，口径一次到位；
- 顺带解决"补服/多服/漏服后补吃"无法表达的问题（现在只有二元状态）。

### A3. 多老人场景会**静默答错人**

**证据**：`CareAgentService.java:295-323` `resolve()` 只认 `elderId` 入参与会话记忆里的 `lastElderId`，**不解析问题里出现的老人姓名**；`AgentController` 的 `elderId` 只来自请求体。

**影响**：一个家属绑定两位老人（真实家庭常见），当前上下文是李建国，问"王秀兰今天有什么风险"，系统会把**李建国的数据**当作答案返回，且不报错。这属于"精准"层面最严重的一类错误——**答得流畅但答错了人**。

**修法**：在 `resolve()` 之前加一步实体消歧：把 `familyElderService.elderIdsOf(userId)` 的姓名做匹配（先精确、后编辑距离/拼音），命中即覆盖 `targetId`；命中多个则返回澄清问题（"您问的是王秀兰还是李建国？"）。同时给工具加 `elderId` 之外的 `elderName` 提示，供大模型传参。

### A4. 工具失败被静默吞掉，答复看起来像"一切正常"

**证据**：`CareAgentService.java:746-759` 并行执行工具时 `catch` 只 `log.warn`，失败的工具不进 `results`，`compose()` 只拼接成功的 summary。

**影响**：`risk.score` 超时 + `record.alerts` 失败时，回答里只剩"用药依从率 85%"，用户会理解为"没有异常"。这与"每一步可复核"的叙事直接冲突，也是一种隐性幻觉。

**修法**：失败的步骤写进 `steps`（`status=failed` 已有字段），并在答复末尾显式追加"本次有 2 项数据未取到（风险评分、异常预警），结论可能不完整"。成本极低，可信度提升明显。

---

## 三、B 层：数据模型的临床缺口（2~4 天，决定"精准"上限）

现在系统知道"老人有没有按时确认"，但不知道"这个药该不该吃、吃得对不对"。

| 缺什么 | 现状 | 直接后果 |
| --- | --- | --- |
| 慢病与诊断 | `Elder` 只有姓名/年龄/电话/住址/围栏（`entity/Elder.java`） | 无法判断"这个药是否对症"，无法做慢病维度分层 |
| 过敏史/禁忌 | 无字段 | 无法在新增用药时做**绝对禁忌**拦截（比相互作用更硬的红线） |
| 肾功能/体重/年龄调整 | 无 | 无法做剂量安全性判断（老年用药核心问题） |
| 药品主数据 | 无 `drug` 表，全靠药名字符串 | `DrugInteractionService` 12 条规则靠 `contains` 命中；"拜阿司匹灵 vs 阿司匹林"跨品牌重复用药会漏检 |
| 药品关键性分级 | 无 | 漏服 15/30 分钟阈值对降压药和维生素一视同仁；SLA 也无法按药物风险差异化 |
| 规格/频次/餐前餐后 | `MedicationPlan` 只有 `medicineName/dosage/remindTime` | "一次 5mg 一日三次"要建 3 条计划；餐前餐后无法校验；TTS 只能念"请服用 X，剂量 1 片" |

**建议的最小落地（不影响现有演示）**

1. `drug` 表：`generic_name / brand_names / ingredient / strength / form / criticality(L1~L3) / meal_relation / max_daily_dose`。先用 50~100 种老年常用药建种子数据，把 `DrugInteractionService` 的关键词匹配升级为"药品 ID 匹配"，规则数量不变但误判率大幅下降。
2. `elder_clinical` 表：`diagnoses / allergies / egfr / weight / mobility`（跌倒风险）。哪怕只填演示三位老人，也能让"禁忌拦截""剂量提醒"这两个能力真正跑起来。
3. `MedicationPlan` 加 `drug_id / frequency / start_date / end_date / meal_relation / criticality`，`dosage` 保留为文本兼容旧数据。
4. 漏服阈值与 SLA 改为读 `criticality`：L1（抗凝、降糖、抗癫痫）10 分钟即疑似、20 分钟严重；L3（维生素）可放宽到 60/120 分钟。**这是"精准"最容易被感知到的改进**，演示时一句话就能讲清。

---

## 四、C 层：智能体能力（已知待补项之外的新增）

`docs/competition.md` 已诚实标注"单轮编排、统一 schema、无 tools/call"。在此基础上，优先级最高的四件事：

### C1. 数字事实校验（Grounding Guard）——防幻觉的最后一道闸

现状：`AgentFeedbackService.groundedness()` 用"回答里的数字是否在工具 JSON 字符串中出现"做**事后统计**，但不拦截。
建议：把同一套逻辑前移为**生成后校验**——`reply` 里的每个百分比/次数/时间，若在本次 `results` 序列化文本中找不到，触发一次"重写"（在提示词中标注"以下数字无依据，禁止使用"），仍失败则降级为模板 `compose()`。
价值：这是能现场演示的"防编造"机制，比任何形容词都有说服力。工作量约 0.5 天。

### C2. 每个工具独立 `inputSchema` + 参数抽取

现状：`CareAgentService.toolSchemas()` 给 11 个工具套同一个 `{elderId, query}`，模型无法表达"上周三""布洛芬""最近一个月"。
建议：`AgentTool` 增加 `parameters()`，至少给 4 个工具加参数——`record.adherence(days)`、`location.track(date)`、`knowledge.search(query, drug)`、`workorder.create(reason, priority)`；编排层加"时间/药品实体抽取"（正则 + 词典，不依赖大模型），把"上周三"归一为日期。
价值：从"能查"到"问得准"，同时让 golden set 能加"带参数"的用例。

### C3. 多轮 ReAct（2~3 轮足够）

现状：`runWithTools` 一次 tool_calls → 一次总结；`MAX_TOOL_CALLS=4`，而综合体检需要 6 个工具。
建议：改成 `for round in 1..3`：模型拿到工具结果后可再发起一轮；每轮结果都进 `steps`，前端时间线天然可展示。同时把 `MAX_TOOL_CALLS` 与"综合体检 6 工具"对齐（规则通道不设限，模型通道按轮次控制）。
价值：能回答"先看依从率→发现异常→再查预警和位置"这类链式问题，这是"决策智能体"与"查询机器人"的分界线。

### C4. 多模态直接进 Agent

现状：照片只走 `OcrController`（返回纯文本）和 `EvidenceVerificationService`（比对一致性），**不进对话**；语音只做 ASR 后关键词。
建议：加一个 `photo.verify` 工具（入参：本次图片或最近一张照片，输出核验结论），让"我刚拍的照片对得上吗"可被问答；OCR 结果做**结构化解析**（药名主干 + 规格 + 频次 + 餐前餐后），解析后自动跑一次 `DrugInteractionService.overview`，一步完成"拍药盒 → 建计划 → 冲突检查"。
价值：现有 OCR 只把文字塞进输入框，用户还要手填 4 个字段，这是产品体验的断点。

---

## 五、D 层：模型与因果（答辩最容易被问倒，2~3 天）

### D1. 训练/交叉验证没有按老人分组 → AUC 系统性偏高 🔴

**证据**

- `LogisticRegressionTrainer.java:683-704` `stratifiedSplit`：只按正负样本分层随机切分，**不按 `elderId` 分组**。
- `LogisticRegressionTrainer.java:279-310` `crossValidate`：把正负样本各自随机分折，同一位老人的相邻剂次会同时出现在训练集和验证集。
- 演示库只有 3 位老人（`DemoDataInitializer.java:47-49`）。

**影响**：同一老人的行为高度自相关（漏服会成串出现），模型在测试集上"见过这个人"，等于**记住了人，而不是学会了规律**。AUC 会明显高于真实泛化能力。`docs/model-evaluation.md` 说"时间留出更严格"，但 5 折 CV 仍是随机折，两套口径不一致。

**修法**：`stratifiedSplit` 和 `crossValidate` 都改为 **按 `elder_id` 分组的 GroupKFold**），并保留时间留出作为第二套口径；输出里明确写"grouped by elder"。样本量不足时（< 10 位老人）直接输出警告"当前样本仅来自 N 位老人，指标仅供内部参考，不具泛化意义"——**主动说出局限，比被问出来强**。

### D2. 风险特征只有 `voice_report`，多模态数据白采了

现状：`RiskFeatureExtractor` 11 维全部来自服药记录；心率（`IotIngestService`）、位置、活动量、语音主诉都只用于**阈值告警**，不进模型。

建议加 4~6 维，全部现成可算：

- `hrAnomaly7`：近 7 天心率越界次数（`iot_event`）；
- `outMinutes7` / `nightOut`：外出时长与夜间外出（`location`，夜间外出是走失前兆）；
- `symptomRate7`：结构化症状命中率（把 `VoiceRecord.asrText` 过一遍症状词典，区分头晕/胸闷/黑便等，而不是笼统的 `status=5`）；
- `weatherRisk`：极端高温/寒潮/雨雪日（外生变量，漏服与跌倒都与天气强相关）；
- `doseConflict`：当前用药组合中高危相互作用的条数（`DrugInteractionService` 已有，直接复用）。

价值：从"行为统计"升级为"多模态风险融合"，这是本项目区别于普通提醒 App 的技术支点，而且不需要新硬件。

### D3. 干预效果评估缺对照组 → 建议直接改成 DiD

**证据**：`StatisticsController.java:297-351`：近 30 天 vs 前 30 天，**同一批老人单组前后对比**，无对照。

**影响**：均值回归（本来要反弹的会反弹）+ 季节/流感/节假日波动，都会算成"干预有效"。这是观察性研究的经典陷阱。

**修法（数据已经具备）**：`AgentAlert` 有 `status=2 dismissed`（被忽略的预警），这天然是一组"发现了风险但没干预"的对照。做 **DiD**：

```
效果 = (干预组后 - 干预组前) - (对照组后 - 对照组前)
```

输出"干预组改善 18.2 个百分点，对照组改善 4.1，净效应 14.1（n=23 / n=11）"。再补一句"非随机分组，存在选择偏倚，下一步与社区医生做小规模前瞻性验证"——**既严谨又能打**。

### D4. 从"谁会漏服"升级到"谁干预后最可能改善"（Uplift）

现状：只按风险分排序，风险高≠干预有效（有些老人怎么提醒都没用）。

建议：用已完成的工单结局做二分类（改善/未改善），训练一个简单的 uplift 模型（Two-Model：分别预测干预组/对照组的改善概率，取差值），或者先做**分层表**（风险分 × 历史响应率），输出"优先干预名单"。
价值：这正好是他们"闭环叙事"的下一步——从"预测风险"到"预测收益"，是决策智能体真正的落点，也是和同类作品拉开差距的地方。

---

## 六、E 层：评测闭环的补强（1~2 天，投入产出比极高）

### E1. 50 条金标集与关键词表同源，通过率接近自证

**证据**：`AgentGoldenSet.evaluate()` 只调用 `AgentIntentPlanner.tools()`（规则通道），而 50 条用例的措辞与 `AgentIntentPlanner` 的关键词表高度重叠（"依从""漏服""用药情况""忘记""按时"）；未命中时还会用页面 `fallback` 兜底，把"没识别"也算过。

**影响**：50/50 通过说明"关键词表覆盖了这 50 句话"，不说明"理解能力"。评委只要拿一句改写问法（"她今儿药吃了没"→ 命中"吃了"却可能同时命中 `adherence` 与别的意图）就能试出边界。

**修法**：

- 加 30 条**对抗集**：同义改写（"药有没有按时吃"）、否定/反问（"她没吃药吧？"）、多意图（"她今天出去了吗，药吃了吗"）、越界（"她这个心电图严重吗"，应拒答并建议就医）、歧义（"帮我看看她"）；
- 统计口径拆开：区分"规则通道通过率"与"大模型通道通过率"，报告里写明"本指标不评估语义等价"；
- 取消 fallback 计为通过，改为单独的"兜底率"指标。

### E2. 缺答案质量评测

建议引入 3 个可自动化的维度（不必上 LLM judge 也能做）：

1. **数字可溯源率**（已有，前移为拦截）；
2. **必需事实覆盖率**：每条用例标注"必须出现的信息"（如风险问题必须出现分数+主要因素+24h 预计漏服），检查回答是否齐；
3. **拒答正确率**：越界问题必须不答且给就医建议。

有条件再加大模型裁判（同一提示词 + 参考答案，成对比较），但要标注"裁判模型与被测模型不同源"。

### E3. 提示词与意图表没有版本

现状：`SYSTEM_PROMPT` 是常量，关键词是代码；改一次无法追溯、无法 A/B。
建议：`prompt_version` 常量（如 `care-agent-v3`）写进 `agent_feedback` 与审计；意图表外置为 JSON（`evaluation/intents.json`），与金标集一起做回归门禁。这样"每次改提示词必须重跑评测"才真正可执行，而不是靠人记。

### E4. 知识缺口日志

现状：`CareKnowledgeService` 15 条知识、只按二级标题切块，`SEMANTIC_MIN=0.35`、关键词权重 8/2 均为手调，无 rerank、无来源元数据；未命中时只回一句"未收录"。

建议：

- 把"未命中的 query"落库（`knowledge_gap`），按频次排序驱动扩充——**答辩时可以展示"用户问了 200 次，我们补了 30 条"的闭环**；
- 每条知识加元数据：`来源 / 发布机构 / 更新日期 / 适用人群 / 禁忌提示`，回答时强制带出处；
- 扩到 100 条以上（按药物大类组织：抗凝、降糖、降压、他汀、镇静、利尿…），并加 rerank（可用现有 embedding 之外的轻量 BM25+字段加权）；
- 拒答策略：相似度低于阈值时明确说"知识库未收录，建议咨询医生"，不要用相邻条目凑答案。

---

## 七、F 层：工程细节（随手可修）

| 问题 | 证据 | 建议 |
| --- | --- | --- |
| `risk.score` 每次问答都全量重算 | `AgentToolRegistry.risk()` 无缓存 | 加 60 秒 Caffeine 缓存（key: elderId+分钟），同一轮多工具复用 |
| 会话只存单机内存 + JSON 文件 | `AgentMemoryStore` | 多实例部署会丢；接 Redis 或注明"单实例部署" |
| 断线重放仅 60 秒内存 | `StreamReplayCache` | 演示够用；正式版需持久化 |
| 阈值全部硬编码 | `ProactiveCareService:43/45`（40 分/3 次）、`MedicationRemindTask:51-53`（15/30 分）、`EvidenceVerificationService:41`（0.62）、`CareKnowledgeService:40`（0.35） | 抽到配置项 + 按药物关键性/老人分层覆盖 |
| OCR 核验阈值无评测集 | 同上 | 造 30 张药盒图（正例/错药/模糊），算 precision/recall，阈值才有依据 |
| TTS 文本固定拼接 | `MedicationRemindTask.buildRemindText()` | 加称呼、语速、可听懂度（老人端可调），并按药物关键性调整播报次数 |
| 无离线语音 | 云 ASR 失败只能按钮确认 | 老人端可加本地关键词唤醒（"我不舒服"），断网也能触发 SOS |

---

## 八、优先级与两周冲刺建议

按"对'智能精准'的边际收益 / 工作量"排序：

| 优先级 | 事项 | 工作量 | 见效点 |
| --- | --- | --- | --- |
| P0 | A1 依从率口径统一（+ A4 失败显式化） | 0.5 天 | 分数不再随时漂移；文档与实现一致 |
| P0 | D1 按老人分组切分 + 样本不足警告 | 0.5 天 | AUC 不再虚高，答辩可主动说明局限 |
| P0 | A3 多老人姓名消歧 | 0.5 天 | 消除"答错人"的严重错误 |
| P1 | C1 数字事实校验拦截 | 0.5 天 | 可现场演示"防编造" |
| P1 | D3 效果评估改 DiD（用 dismissed 预警做对照） | 1 天 | 效果数字从"看起来有效"变"有对照的净效应" |
| P1 | B 药品主数据 + 关键性分级（50 种药、种子数据） | 2 天 | 相互作用误判下降；漏服阈值与 SLA 分级 |
| P2 | C2 工具独立 schema + 时间/药品抽取 | 1.5 天 | 支持"上周三""布洛芬"这类精准提问 |
| P2 | E1 对抗集 30 条 + 口径拆分 | 1 天 | 评测不再自证 |
| P2 | A2 `dose_task` 应服剂次台账 | 2 天 | 依从率/效果/标签三处口径彻底统一 |
| P3 | C3 多轮 ReAct | 2 天 | 链式决策（先查→再追） |
| P3 | D2 多模态特征入模（14~18 维） | 2 天 | 技术支点从"行为统计"到"多模态融合" |
| P3 | D4 Uplift 优先干预名单 | 2 天 | 从"谁会漏"到"谁干预有效"，差异化亮点 |
| P3 | E4 知识库扩到 100 条 + 知识缺口日志 | 2 天 | 问答覆盖与可解释引用 |

**如果只有 3 天**：A1 + A4 + D1 + A3 + C1。这五项不改任何页面，却能把"数字可信"和"不答错人"两件事一次性解决。
**如果有 2 周**：再加 D3 + B（药品主数据）+ 对抗集。这三项是答辩时最能体现"我们知道自己弱在哪、并且补上了"的组合。

---

## 九、不建议做的事

1. **不要继续铺页面/铺场景**。27 个页面已经够多，跌倒、走失、静默异常也已接入同一条链路；再加只会摊薄深度。
2. **不要引入第二个 Agent**。数字护士（`ElderNurseService`）与家属端 Agent 已经是两套意图体系，再加一套会三处分叉；正确方向是把护士意图表**并入同一份意图注册表**，共享评测集。
3. **不要为了"更智能"上更重的模型**。当前瓶颈在数据维度与口径，不在模型容量；11 维特征换 GBDT 也不会变准。
4. **不要承诺临床效果**。现有边界表述（辅助排序、未做前瞻性验证）是对的，继续保持。

---

## 十、一句话总结

把"依从率算得对、模型评得实、效果比得准、老人认得出"这四件事做扎实，比再增加 5 个功能更能让评委相信这是一个**可考核的决策系统**而不是一个漂亮的演示。
