# P0 修复完成报告

> 报告日期：2026-12-03
> 对象：银铃药守 · 居家用药与照护智能体
> 依据：`docs/agent-evaluation-2026-12-03.md` 第 8.1 节 4 项 P0
> 结论：**4 项 P0 已全部完成代码修复、知识补充与验证；全量测试 686 通过 / 2 跳过 / 0 失败，基线评测 hit@1/3/5=100%，真实 E2E 18 条问法 0 条知识错配。**

---

## 一、总体结果

| P0 | 问题 | 状态 | 关键证据 |
| --- | --- | --- | --- |
| P0-1 | 血压骤升/加药禁忌、夜间呼救/急诊分流、卒中后康复、轮椅/辅具知识缺失 | 已修复 | 新增 46 条知识；10 条 P0 检索用例全部命中 |
| P0-2 | `USABLE_SCORE=8` 过低，8–21 分无关条目进入答复 | 已修复 | 增加标题/实体/属性/双标签证据门槛；弱证据用例不再返回 |
| P0-3 | SSE 只有 6 类事件，缺工具步骤、知识引用、校验结果 | 已修复 | 新增 `evidence` 事件，顺序 `step → evidence → done` |
| P0-4 | 固定 6 轮、摘要 400 字，长会话丢关键事实 | 已修复 | token 预算压缩 + 四段摘要；12×800 字会话关键事实保留 |

验证口径：

- 全量测试：`mvn -o test` → **686 run / 0 failures / 0 errors / 2 skipped**；
- 基线评测：`pwsh -File scripts/agent-baseline/run.ps1` → **hit@1/3/5=100%，MRR=100%，P95=2.3ms，toolPass=100%，factPass=100%**；
- 真实 E2E：8081 + 独立 3307 MySQL，18 条开放域问法 → **16 条给出数据/知识答复，2 条按安全边界拒答，0 条“查不到”错配**；
- 知识库：**172 条**（原 126 + 新增 46），分类 12 类；词表 version **1.4**，实体 **49**。

---

## 二、P0-1 安全知识与四域知识缺失

### 2.1 根因

1. `care-knowledge.md` 只有 126 条，康复、感染、辅具、心理四域标题扫描为 0；
2. 血压急症、夜间呼救、急诊分流只有零散的“冬季保暖”“意识判断”条目，没有直达答案；
3. 词表只有 36 个实体、9 组同义词，口语“按铃/轮椅/中风后/喘不上气”等无法映射到书面条目；
4. 意图层 `knowledge.search` 只识别“副作用/怎么办/护理”等少数词，新领域问题不会触发知识检索，离线检索通过但线上仍答“查不到”。

### 2.2 影响范围

- 安全类问题（血压骤升、夜间呼救）答偏会直接影响就医决策；
- 康复/感染/辅具/心理四类高频照护问题无法回答，家属只能得到“查不到”；
- 评测集 100% 与真实开放域 53.3% 的落差，主要来自这些缺口。

### 2.3 优先级

P0（上线前必须完成）。涉及安全与基本可用性。

### 2.4 修复步骤

1. 在 `care-knowledge.md` 新增 **46 条**：
   - 安全急救 5 条：血压突然升高、能否自行加药、夜间呼救、必须急诊的情况、高血压急症危险信号；
   - 康复训练 10 条：卒中后时机、肢体、吞咽语言、良肢位/肩手综合征、被动关节活动、术后下床、坐站转移、平衡步态、强度边界、骨折术后；
   - 感染防控 10 条：肺部感染、误吸、尿路感染、伤口/压疮感染、发热就医、疫苗、手卫生、抗菌药、留置管路、老年不典型感染；
   - 辅具适配 11 条：轮椅适配/尺寸、助行器/拐杖、护理床、防压疮垫、坐便椅、转移推行、高度调节、清洁维护、呼叫器/摄像头、租赁评估；
   - 心理支持 10 条：抑郁筛查、情绪低落不想吃饭、焦虑躯体化、认知障碍行为症状、失眠、丧偶哀伤、拒药心理、孤独、照护者支持、精神心理科转介。
2. 统一元数据：`分类｜来源｜发布机构｜复核：2026-12-03｜标签`；所有剂量/加量问题明确指向医嘱。
3. 扩展 `knowledge-lexicon.json` 到 version 1.4：新增呼救、轮椅、助行器、护理床、防压疮垫、康复、肺部感染、尿路感染、抑郁、焦虑、失眠、加药、急诊等实体；补“夜里→夜间、按铃→呼救、中风后→卒中后”等口语同义词。
4. 在 `AgentIntentPlanner` 补齐四域与安全急救的 `knowledge.search` 触发词，确保线上可召回，而不仅离线单测通过。
5. 新增检索用例：血压加药、夜间呼救、卒中康复、轮椅、肺部感染、情绪低落、急诊、助行器、压疮、急性卒中前兆回归。

### 2.5 代码位置

- 知识条目：[care-knowledge.md](file:///e:/ICT/Medical/src/main/resources/knowledge/care-knowledge.md)
- 词表：[knowledge-lexicon.json](file:///e:/ICT/Medical/src/main/resources/knowledge/knowledge-lexicon.json)
- 检索服务：[CareKnowledgeService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/CareKnowledgeService.java)
- 意图触发：[AgentIntentPlanner.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java#L279-L288)
- 检索用例：[CareKnowledgeServiceTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/CareKnowledgeServiceTest.java)

### 2.6 验收标准与实际结果

| 验收项 | 标准 | 结果 |
| --- | --- | --- |
| 四域覆盖 | 康复/感染/辅具/心理各 ≥10 条 | 10 / 10 / 11 / 10，全部达标 |
| 安全条目 | 血压、呼救、急诊、加药各有直达条目 | 5 条，全部有 |
| 检索命中 | 10 条 P0 问法首位命中预期标题 | 10/10 通过 |
| 回归 | 原有 48 条基线不回退 | hit@1/3/5=100% |
| 线上可达 | E2E 能返回知识依据 | 16/16 可达（2 条按边界拒答） |

典型 E2E 结果：

| 问法 | 工具 | 结果 |
| --- | --- | --- |
| 血压突然升高怎么办 | `record.alerts,knowledge.search` | 先复测、180 以上或伴症状拨 120、不自行加药 |
| 夜里按了呼救两次怎么办 | `sos.pending,knowledge.search` | 确认意识呼吸、危险信号拨 120、当天复盘 |
| 需要急诊的情况有哪些 | `knowledge.search` | 列意识、胸痛、呼吸困难、卒中征象等指征 |
| 中风后怎么做康复训练 | `knowledge.search` | 病情稳定后尽早、肢体/吞咽/语言分层 |
| 老人适合用轮椅吗 | `knowledge.search` | 适用场景 + 适配评估 |
| 怎么预防肺部感染 | `knowledge.search` | 翻身拍背、口腔、误吸、疫苗 |
| 压疮发红还能翻身吗 | `knowledge.search` | 仍需翻身、2 小时一次、减压垫 |
| 胃管堵了怎么冲 | `knowledge.search` | 温水冲管、不同药物分开、不自行回插 |
| 老人情绪低落不想吃饭 | `record.alerts,knowledge.search` | 两周筛查、排除躯体因素、陪伴进食 |
| 安宁疗护在家怎么安排 | `knowledge.search,location.track` | 疼痛/呼吸/口腔/皮肤、尊重意愿 |

---

## 三、P0-2 检索置信度不足

### 3.1 根因

`CareKnowledgeService` 只按总分过滤：`keyword >= 2 && score >= 8`。标签“呼救”在“意识状态怎么快速判断”上命中一次即可贡献 7 分，加上正文 2 分就到 9 分，于是“夜里按了呼救两次”召回了意识判断条目；同理“肺部感染”召回“体温测量”，“轮椅”召回“多种药能不能一起吃”。

### 3.2 影响范围

- 8–21 分的无关条目进入答复，用户看到“答非所问”；
- 低分条目会稀释 top-1，导致正确条目排不到首位；
- 是开放域 5/15 错配的直接原因之一。

### 3.3 优先级

P0。检索是答复合成的上游，错配会传导到最终建议。

### 3.4 修复步骤

在评分循环内增加“证据门槛”，不改变原有权重口径：

1. 记录 `titleHit`（任一查询词/二元组命中标题）；
2. 记录 `entityBonus`、`attributeBonus`、`tagHits`、语义分；
3. 候选必须满足：
   ```text
   supported = titleHit
            || entityBonus > 0
            || attributeBonus > 0
            || semantic >= semanticMin
            || tagHits >= 2
   ```
4. 仅当 `score >= USABLE_SCORE && supported` 才进入候选；
5. 全部候选被过滤时沿用 `gapService.record(...)` 记缺口，由上层回答“没有完全匹配”；
6. 保留 `exact = keyword >= 20` 的三级响应，弱命中统一走 `related` 提示。

### 3.5 代码位置

- [CareKnowledgeService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/CareKnowledgeService.java#L260-L292)：`tagHits`、`supported`、候选过滤；
- [CareKnowledgeService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/CareKnowledgeService.java#L427-L462)：`topicConflictPenalty`、`tagHitCount`。

### 3.6 验收标准与实际结果

| 场景 | 修复前 | 修复后 |
| --- | --- | --- |
| 夜里按了呼救两次，要不要去医院 | 命中“意识状态怎么快速判断”9 分 | 该条目被过滤；知识问法命中“夜间按了呼救怎么办” |
| 怎么预防肺部感染 | 命中“体温测量与发热判断”9 分 | 该条目被过滤；命中“居家肺部感染怎么预防” |
| 老人适合用轮椅吗 | 命中“多种药能不能一起吃”21 分 | 该条目被过滤；命中“老人适合用轮椅吗” |
| 吸痰要注意什么 | 命中“气管套管护理”（属性“吸痰”+标签） | 仍保留，属于合法器械证据 |
| 48 条检索基线 | 100% | 100%，未回退 |

新增负向测试：

- `weakSingleTagEvidenceShouldNotBeReturned`：断言“呼救”不再返回“意识状态怎么快速判断”，“肺部感染”不再返回“体温测量与发热判断”。

---

## 四、P0-3 推理证据链不可见

### 4.1 根因

SSE 协议只登记 `meta/delta/reset/step/done/error` 六类事件；`step` 只有执行轨迹，`done` 里的 `evidence` 是单条工具来源元数据，没有知识引用，也没有把“工具步骤 + 引用 + 校验”组织成用户可核对的证据链。`LlmClientService` 解析了 `reasoning_content` 但没有下发（这是正确的，不应暴露原始 CoT），缺的是“依据”而不是“思维过程”。

### 4.2 影响范围

- 家属无法判断答复依据了哪条知识、哪个工具、是否通过数字校验；
- 出现争议时缺少可审计链路；
- 评测“推理可观测性”仅 40 分。

### 4.3 优先级

P0。医疗照护产品即使不展示 CoT，也必须展示可核验依据。

### 4.4 修复步骤

1. `AgentStreamProtocol` 新增 `EVENT_EVIDENCE = "evidence"`，事件集合由 6 类扩为 7 类；
2. 新增纯类 `AgentEvidenceChain`，汇总：
   - `tools`：工具名、标题、状态（同一工具去重，保留最后一次状态）；
   - `citations`：从 `knowledge.search` 结果的 `data.citations` 提取标题、来源、发布机构、复核日期、是否过期，按标题去重，最多 5 条；
   - `sources`：复用 `AgentEvidence.summarize(results)`，保留来源类型、时间、置信度、缓存标记；
   - `verification`：`passed`、`checks`（grounding，存在数字归属时加 fact-attribution）、`groundedRate`、`checked`、`misattributed`、`ungrounded`；
   - `note`：明确“仅展示可核验依据，不含模型原始思维链”。
3. `CareAgentService.streamChat` 主路径在 `done` 之前发送 `EVENT_EVIDENCE`；
4. 前端 `agentStream.js` 登记 `EVIDENCE: 'evidence'`，更新事件顺序与 typedef；
5. 不改动 `reasoning_content` 的下发策略，避免提示词泄露和过度信任。

### 4.5 代码位置

- [AgentStreamProtocol.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/stream/AgentStreamProtocol.java#L35-L50)
- [AgentEvidenceChain.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentEvidenceChain.java)
- [CareAgentService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/CareAgentService.java#L570-L580)
- [agentStream.js](file:///e:/ICT/Medical/ylysh-web/src/constants/agentStream.js)
- 测试：[AgentEvidenceChainTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/agent/AgentEvidenceChainTest.java)、[AgentStreamProtocolTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/agent/stream/AgentStreamProtocolTest.java)

### 4.6 验收标准与实际结果

真实 SSE 抓包（问题：`卒中后吞咽康复怎么做？`）：

```text
event:meta
event:step
event:reset
event:delta ...
event:evidence
event:done
```

`evidence` 负载节选：

```json
{
  "tools": [{"name": "knowledge.search", "title": "用药护理知识库", "status": "success"}],
  "citations": [
    {"title": "卒中后吞咽与语言康复", "source": "《中国脑卒中康复治疗指南》及吞咽障碍康复规范", "issuer": "中华医学会神经病学分会", "reviewedAt": "2026-12-03", "stale": false},
    {"title": "卒中后肢体康复训练怎么做", "source": "《中国脑卒中康复治疗指南》", "issuer": "中华医学会神经病学分会", "reviewedAt": "2026-12-03", "stale": false}
  ],
  "verification": {"passed": true, "checks": ["grounding"], "groundedRate": 1.0, "misattributed": 0, "ungrounded": 0},
  "note": "仅展示可核验依据，不含模型原始思维链"
}
```

验收结论：事件顺序、字段完整性、引用去重、校验结论均通过；不含 `reasoning_content`。

---

## 五、P0-4 长会话记忆固定 6 轮

### 5.1 根因

`AgentMemoryStore` 按轮数裁剪：`MAX_TURNS=6`，摘要截断 400 字。长会话（如 12 轮 × 800 字）会丢掉早期关键事实；摘要只保留最近文本，慢病指标、禁忌、呼救次数等关键槽位可能被截断。

### 5.2 影响范围

- 多轮追问“那昨天呢”“还有呢”时，早期事实不可见；
- 依从率、血压、呼救次数等关键指标可能在长会话中丢失；
- 评测“多轮与上下文”90 分，但长会话上限未验证。

### 5.3 优先级

P0。医疗照护场景的关键事实不能因轮数裁剪丢失。

### 5.4 修复步骤

1. 新增 `AgentTokenEstimator`：`ceil(中文字数/1.5) + ceil(其他字符/4) + 12`；提供 `estimateTurn`、`estimateHistory`；
2. 新增 `AgentSummaryComposer`：固定四段 `主诉求 / 关键事实 / 待办 / 下一步`，只做原文摘录，不生成新事实；关键事实优先含数字/指标词的句子，单条 70 字、总计 600 字；
3. `AgentMemoryStore`：
   - 保留 `MAX_TURNS=6` 硬上限兜底；
   - 新增 token 预算：`max-tokens=6000`、`trigger-ratio=0.5`、`retain-turns=3`、`summary-max-chars=600`；
   - 超过 3000 token 时压缩到最近 3 轮，其余交给四段摘要；
   - 摘要生成异常时回退旧的逐条摘要，历史不丢；
   - 落盘结构与重启恢复逻辑不变。
4. 说明：`trigger-ratio` 取 0.5 而非 0.8，是为系统提示词与工具 schema 预留一半上下文；按 800 字轮次实测，6 轮即触发压缩，符合“6 条 800 字轮次触发”的验收意图。

### 5.5 代码位置

- [AgentTokenEstimator.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentTokenEstimator.java)
- [AgentSummaryComposer.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentSummaryComposer.java)
- [AgentMemoryStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentMemoryStore.java#L38-L150)
- 测试：[AgentTokenEstimatorTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/agent/AgentTokenEstimatorTest.java)、[AgentSummaryComposerTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/agent/AgentSummaryComposerTest.java)、[AgentMemoryStoreTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/agent/AgentMemoryStoreTest.java)

### 5.6 验收标准与实际结果

| 验收项 | 标准 | 结果 |
| --- | --- | --- |
| 估算公式 | 100 汉字=79，100 ASCII=37，空=12 | 通过 |
| 压缩比例 | 12×800 字会话压缩后 ≤ 压缩前 60% | 实测约 31% |
| 四段摘要 | 主诉求/关键事实/待办/下一步齐全 | 通过 |
| 关键事实 | 依从率 82%、血压 158/92、呼救 2 次、漏服 1 次不丢 | 通过 |
| 短会话 | 6 条短轮次不触发压缩 | 通过 |
| 并发/重启 | 8 线程并发不抛异常，重启可恢复 | 通过 |

---

## 六、E2E 补跑发现的配套修复

真实端到端补跑暴露出两个“离线单测覆盖不到”的问题，已一并修复：

1. **知识意图路由缺口**：压疮、胃管、肺部感染、康复、轮椅、过拟合、精确率等问法在线上不会触发 `knowledge.search`，导致“知识已入库但答查不到”。修复：在 `AgentIntentPlanner` 的 `TOOL_KEYWORDS` 与 `knowledge` 判定中补齐四域与安全急救触发词（[AgentIntentPlanner.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java#L279-L288)）。
2. **急性/康复主题冲突**：新增卒中康复条目后，“中风有什么前兆/脑梗有什么表现”首位被康复条目抢走。修复：增加 `topicConflictPenalty`，当提问含前兆/表现/信号/急救且未提康复时，康复条目降权 24 分（[CareKnowledgeService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/CareKnowledgeService.java#L427-L449)）。

这两个修复都有回归用例，基线 hit@1 从 95.8% 恢复到 100%。

---

## 七、残余风险与后续建议

| 编号 | 事项 | 等级 | 说明与建议 |
| --- | --- | --- | --- |
| R1 | “要不要加药/要不要去医院”按安全边界拒答 | 设计如此 | 系统不替代医生做用药与就医决策；知识型问法（“血压突然升高怎么办”“夜里按了呼救怎么办”）可正常给出分流建议。建议在拒答文案中增加“可改用‘怎么办’问法获取照护建议”的提示。 |
| R2 | 缓存命中时无 `evidence` 事件 | 已修复 | 缓存现随答复保存证据链，命中时补发 `evidence`；见 [P1 验证报告](file:///e:/ICT/Medical/docs/p1-repair-verification-2026-12-04.md)。 |
| R3 | 依从率答复未体现 2 次漏服 | 已修复 | 台账中无语音记录的已服/漏服并入同一口径；E2E 已返回“85.7% + 疑似漏服 2 次”。见 [P1 验证报告](file:///e:/ICT/Medical/docs/p1-repair-verification-2026-12-04.md)。 |
| R4 | 6 轮硬上限仍在 | 设计如此 | token 压缩在长文本时先触发；短文本仍走 6 轮硬上限。若产品需要更多短轮次，可单独调 `MAX_TURNS`。 |
| R5 | 知识复核集中 | P2 | 46 条新条目集中在 2026-12-03，建议按分类滚动复核，2027-03 前完成首轮。 |
| R6 | 卒中急性/康复词表仍有歧义 | P2 | 已用主题冲突降权兜底；后续可把“前兆/表现/信号”做成独立实体属性。 |

---

## 八、变更文件清单

| 类型 | 文件 |
| --- | --- |
| 知识 | `src/main/resources/knowledge/care-knowledge.md`（+46 条） |
| 词表 | `src/main/resources/knowledge/knowledge-lexicon.json`（1.4，49 实体） |
| 检索 | `src/main/java/com/example/ylysh/service/CareKnowledgeService.java` |
| 路由 | `src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java` |
| 协议 | `src/main/java/com/example/ylysh/agent/stream/AgentStreamProtocol.java` |
| 证据链 | `src/main/java/com/example/ylysh/agent/AgentEvidenceChain.java`（新增） |
| 编排 | `src/main/java/com/example/ylysh/agent/CareAgentService.java` |
| 记忆 | `src/main/java/com/example/ylysh/agent/AgentMemoryStore.java` |
| 估算 | `src/main/java/com/example/ylysh/agent/AgentTokenEstimator.java`（新增） |
| 摘要 | `src/main/java/com/example/ylysh/agent/AgentSummaryComposer.java`（新增） |
| 前端 | `ylysh-web/src/constants/agentStream.js` |
| 环境 | `src/main/resources/application-eval.yml`、`scripts/start-eval-db.ps1`、`scripts/seed-eval-data.sql` |
| 测试 | `CareKnowledgeServiceTest`、`AgentStreamProtocolTest`、`AgentEvidenceChainTest`、`AgentTokenEstimatorTest`、`AgentSummaryComposerTest`、`AgentMemoryStoreTest` |

> 注：本轮未提交 Git；运行产物 `.tmp/`、`data/` 已加入 `.gitignore`。