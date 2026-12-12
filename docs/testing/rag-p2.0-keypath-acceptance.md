# 关键路径 D2 → D3 → D6 阶段验收记录

- 记录日期：2026-12-11
- 实施范围：`e:\ICT\Medical`（`yinling-medguard`）
- 依据文档：[rag-p2.0-repair-plan.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-repair-plan.md)
- 结论：**D2、D3、D6 与 L2（D4/D5）均通过阶段验收**；关键路径改动已完成、单测与全量回归达标、在线图谱可用性保持
- 遗留：真实库 `/rebuild` 的运维动作与真实模型增强端到端未做在线点验（缺管理员凭据/模型配额窗口）

---

## 一、执行计划与节点

| 节点 | 阶段 | 交付物 | 完成条件（质量门禁） | 实际完成 |
|---|---|---|---|---|
| N1 | D2 开关纳入重建判据 | `META_LLM_EXTRACT` 元数据读写；跳过判据升级；stats 暴露开关 | 单测证明「开关变化触发重建、开关稳定恢复跳过」 | 2026-12-11 18:4x |
| N2 | D3 开关切换强制全量重抽 | `switchOn` 判定 + 全量 reextract + 报告 message 标注 | 单测证明 `reusedChunks=0`、`extractedChunks=切片总数` | 2026-12-11 18:4x |
| N3 | D6 并发/超时/预算 + 异步重建 | 6 路并发、单切片 10s 超时、48 次预算、`/rebuild?async=true` + `/{taskId}`、stats.enrich | 单测证明预算截断、超时降级、异步状态查询 | 2026-12-11 18:48 |

**责任人**：开发实施（AI 辅助）／阶段验收（待指定评审人）；**复核要求**：涉及图谱构建与运维接口，按项目约束需双人复核后方可上线。

**衔接规则**：N1 的单测全绿方可进入 N2；N2 通过验收后方可进入 N3（N3 的强制全量重抽路径依赖 N2 的开关判定）。

---

## 二、阶段一：D2 开关纳入重建判据

### 2.1 实施内容

| 文件 | 改动 |
|---|---|
| [KnowledgeGraphStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStore.java) | 新增常量 `META_LLM_EXTRACT="graph_llm_extract"`；新增 `llmExtract`（配置）与 `llmExtractAtBuild`（建图快照）；`rebuild` 跳过判据追加开关比较；`upsertMeta` 写入开关；`clearAll` 重置；`stats` 暴露 `llmExtract`/`llmExtractAtBuild` |

### 2.2 验收记录

| 验收项 | 命令/方法 | 结果 |
|---|---|---|
| 开关变化触发重建 | `KnowledgeGraphStoreTest#llmExtractSwitchForcesFullRebuild` | 通过（`reused=false`） |
| 元数据写入正确 | 同上，断言 `stats.llmExtractAtBuild` | 通过（`false` → `true`） |
| 开关稳定仍增量跳过 | 同上，第三次 rebuild | 通过（`reused=true`） |
| 既有增量用例不回退 | `KnowledgeGraphStoreTest` 全量 | 10/10 通过 |

### 2.3 衔接校验（D2 → D3）

- D3 依赖项：`llmExtractAtBuild` 快照（已落库为 `graph_llm_extract`）与 `llmExtract` 当前值；
- 可用性验证：测试中先后构建「关闭态图」与「开启态图」，第二次构建立即读到 `false → true` 变化，证明快照可直接作为 D3 输入；
- 空值兼容：旧库无该元数据时读到空串，按「开关变化」处理，会触发一次全量重抽（符合预期，用于补写元数据）。

---

## 三、阶段二：D3 开关切换强制全量重抽

### 3.1 实施内容

| 文件 | 改动 |
|---|---|
| [KnowledgeGraphStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStore.java) | `rebuild` 中新增 `switchOn = llmExtract && !"true".equalsIgnoreCase(llmExtractAtBuild)`；命中时把 `ReusePlan` 改为「无复用 + 全量 reextract」；`BuildReport.message` 返回「大模型增强开关由关转开，已强制全量重抽」 |

### 3.2 验收记录

| 验收项 | 命令/方法 | 结果 |
|---|---|---|
| 全量重抽 | `llmExtractSwitchForcesFullRebuild` | 通过：`reusedChunks=0`、`extractedChunks=2`（等于切片数） |
| 报告可追溯 | 同一用例断言 message | 通过：含「强制全量重抽」 |
| 增强未启用时不受影响 | 既有 `rebuildBuildsGraphAndPersists` 等 | 通过 |

### 3.3 衔接校验（D3 → D6）

- D6 依赖项：D3 保证「开关切换会进入全量重抽」，这正是耗时最长的路径，因此 D6 的异步入口与预算必须针对该路径设计；
- 可用性验证：D6 单测覆盖「预算截断后仍完成构建」与「超时后保留规则结果」，说明全量重抽路径在预算/超时保护下可完成；
- 数据一致性：D3 的全量重抽通过 `deleteEdgesOf(reextract)` + `insertEdges` 保证幂等，重复执行不会累积边。

---

## 四、阶段三：D6 并发/超时/预算 + 异步重建

### 4.1 实施内容

| 文件 | 改动 |
|---|---|
| [KnowledgeGraphStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStore.java) | `enrichIfNeeded` 改为并发执行（固定线程池）、单切片 `Future.get(timeout)`、候选超出 `max-calls` 截断；新增 `EnrichReport` 并写入 `stats.enrich`；新增 `rebuildAsync` / `task` / `RebuildTask`，任务仅保留最近 20 条 |
| [KnowledgeGraphAdminController.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/controller/KnowledgeGraphAdminController.java) | `/rebuild` 增加 `async` 参数（默认 `false`，保持既有同步行为）；新增 `GET /api/admin/knowledge/graph/rebuild/{taskId}` |
| [application.yml](file:///e:/ICT/Medical/src/main/resources/application.yml#L302-L308) | 新增 `care.rag.graph.enrich.{concurrency:6, timeout-seconds:10, max-calls:48}`，均带环境变量覆盖 |
| [KnowledgeGraphStoreTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStoreTest.java) / [KnowledgeGraphAdminControllerTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/controller/KnowledgeGraphAdminControllerTest.java) | 新增预算、超时、异步任务、任务不存在 4 个用例 |

**默认值依据**：实测单切片增强 avg 25.5s，6 路并发 × 48 条 ≈ 3.4 分钟，可在 5 分钟预算内完成；单切片超时 10s 可拦住实测 13.3% 的慢调用。

### 4.2 验收记录

| 验收项 | 命令/方法 | 结果 |
|---|---|---|
| 预算截断 | `enrichRespectsBudget` | 通过：候选 3、调用 1、`budgetSkipped=2` |
| 超时降级 | `enrichTimeoutDoesNotBlockBuild` | 通过：构建完成、`timedOut=1`、规则结果保留 |
| 异步提交 | `asyncRebuildReturnsTaskId` | 通过：返回 `taskId` 与 `RUNNING` |
| 任务状态 | 同上 | 通过：`DONE` 且透传 `extractedChunks=202` 与 message |
| 任务不存在 | `missingRebuildTaskIsRejected` | 通过：返回可读错误，无异常 |
| 图谱相关回归 | `mvn -o test -Dtest=KnowledgeGraph*,GraphRetriever*,RagAnswerGraphTest` | **31/31 通过** |
| 全量回归 | `mvn -o -B test` | **1342 测试，仅 1 个既有无关失败**（`AuthPathExclusionTest.publicPathsAreActionScoped`，改动前即失败） |
| 打包 | `mvn -o -q -B -DskipTests package` | 成功（jar 18:48:05） |
| 在线图谱可用 | `POST /api/knowledge/ask`「中风有哪些前兆」 | `graphUsed=true`、`entities=[前兆,卒中]`、`relations=24`、`paths=8`、引用 4 条 |

---

## 五、关键路径风险预案执行情况

| 风险 | 预案 | 执行结果 |
|---|---|---|
| 增强开关切换触发全量重抽，同步接口超时 | 异步入口 + taskId 轮询（D6） | 已落地，默认同步接口兼容既有前端 |
| 模型慢调用拖垮构建 | 单切片 10s 超时 + 6 路并发 + 48 次预算 | 已落地，超时/预算计数可在 `stats.enrich` 查看 |
| 构建内存无限增长 | 任务表仅保留 20 条 | 已落地 |
| 打包失败（jar 被运行实例占用） | 先停 `yinling-medguard` 进程再打包 | 已执行并成功 |
| 运维动作无法在线点验 | 以 `KnowledgeGraphAdminControllerTest` 覆盖接口契约 | 已执行；真实库点验列为遗留 |
| 开启增强引入医学错误关系 | D5 未实施前禁止开启 `llm-extract` | 已写入验收结论 |

---

## 六、验收结论

1. **D2、D3、D6 三个阶段全部通过阶段验收**，关键路径未出现阻塞性延误；
2. 阶段间衔接校验完成：D2 的开关快照 → D3 的强制全量重抽 → D6 的预算/超时/异步，均有单测与代码路径支撑，输出可直接作为下一阶段输入；
3. 在线图谱能力保持：`graphUsed=true`，未因构建逻辑改造回退；
4. 未提交代码，工作区既有无关变更未触碰。

### 遗留事项（需下一轮处理）

| 编号 | 事项 | 前置条件 |
|---|---|---|
| L1 | 真实库 `/rebuild` 与 `llm-extract` 切换的在线验收 | 需管理员测试账号或运维窗口 |
| L2 | D4 实体归一化、D5 关系线索词兜底 | 完成后才允许 `llm-extract=true` |
| L3 | D7 增强指标端点、D9 悬空边阈值、D14 清理回滚 | 按方案第三、四阶段推进 |
| L4 | 灰度 10% 的 A/B 对照 | 依赖 D4/D5 与图增强专属金标用例 |

---

## 七、进度同步记录

| 时间 | 事件 | 状态 |
|---|---|---|
| 18:4x | D2 代码完成，单元验收通过 | ✅ |
| 18:4x | D3 代码完成，`reusedChunks=0`/全量重抽通过 | ✅ |
| 18:4x | D6 代码完成，预算/超时/异步 4 用例通过 | ✅ |
| 18:48 | 打包成功并启动 D6 版本 | ✅ |
| 18:49 | 在线问答验证 `graphUsed=true` | ✅ |
| 18:5x | 全量回归 1342 测试，仅既有 1 项无关失败 | ✅ |
| 19:1x | L2（D4/D5）代码完成，3 个新增单测通过 | ✅ |
| 19:14 | 图谱相关 40 个测试全绿 | ✅ |
| 19:1x | 全量回归 1345 测试，仅既有 1 项无关失败 | ✅ |
| 19:19 | 重新打包成功 | ✅ |
| 19:4x | 真实模型增强端到端：候选 102 / 调用 48 / 成功 35（产出 1）/ 超时 13，构建 294.7s | ✅（产出不达标） |
| 19:5x | D7 口径修正（新增 produced/empty）、D9 边界用例、D14 清理实测 | ✅ |
| 20:0x | 全量 1349 测试仅 1 个既有无关失败；打包成功 | ✅ |
| 20:08 | N1-1~N1-3：复测脚本上线，基线 flash+500 复现 JSON 合法率 15% | ✅ |
| 20:12 | N1-4：`max-tokens=1200` 后合法率 100%，确认瓶颈是输出截断 | ✅ |
| 20:17 | N1-5~N1-6：切换 `glm-4-air` + 1200，端到端产出率 2.1%→72.9% | ✅ |
| 20:20 | N1-7：发现并修复「模型边覆盖规则边」，清理后精确回到 1713/802 | ✅ |
| 20:22 | N1-8：全量 1350 测试仅 1 个既有无关失败；打包成功 | ✅ |

---

## 十、N1 模型替换闭环（详见专项报告）

专项报告：[rag-p2.0-n1-model-replacement.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n1-model-replacement.md)

| 项 | 结果 |
|---|---|
| 根因 | `agent.llm.max-tokens=500` 截断 8 实体 + 12 关系的结构化 JSON，非模型能力不足 |
| 复测 | 同一模型 500→1200：JSON 合法率 15%→100%；air 与 flash 同为 100%，但 air 快 4.8 倍 |
| 端到端 | 产出率 **2.1% → 72.9%**，构建耗时 **294.7s → 148.2s**，LLM 边 1 → 273（去重后） |
| 新缺陷 | 模型边与规则边同身份时覆盖，清理后规则图缺 8 条 → 已改「规则边优先去重」，清理后精确 1713/802 |
| 数据安全 | 实验后恢复 802/1713/4，与实验前一致 |

---

## 十一、N2 阶段进度（2026-12-12 更新）

N2 拆为两个可并行子阶段：A 为管理端运维接口在线点验，B 为多远程仓库同步。

| 子阶段 | 内容 | 状态 | 阻塞/依据 |
|---|---|---|---|
| **N2-A** 管理端运维接口在线点验 | `/stats`、`/query`、`/chunks`、`/rebuild`、`/rebuild/{taskId}`、`DELETE /llm`；权限负向；审计抽查 | **进行中（完成度约 7%）** | 阻塞项未解除：管理员测试账号尚未开通；申请模板已就绪：[账号开通申请单模板](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n2a-account-application-template.md)；计划：[n2-execution-plan](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n2-execution-plan.md) |
| **N2-B** 多远程仓库同步 | origin / github / ssh-server 三端 main 与标签一致 | **已完成** | 记录：[dual-push-log-2026-12-11](file:///e:/ICT/Medical/docs/release/dual-push-log-2026-12-11.md) |

### N2-B 结论

| 项 | 结果 |
|---|---|
| 代码提交 | `2bcf8c2`（tree `929baad`），标签 `release-2026.12.11-rag-p2.0` = `55fd583` |
| 文档补录 | `38ff78e`（tree `1b4b3e6`），标签不移动 |
| 三端 main | 均为 `38ff78e` |
| 三端标签 | 均为 `55fd583 → 2bcf8c2` |
| 异常 | E7：SSH 裸库不支持 `--atomic`，已降级为分步推送，结果一致 |
| 验收 | V1~V7 全部通过；未产生强制推送、未改写历史 |

### N2-A 进度明细（2026-12-12）

**完成度：约 7%**（口径：T1~T15 共 15 个任务，按「完成 1 项 + 进行中 1 项」折算；实际放行仍需账号到位）。

| 任务 | 状态 | 说明 |
|---|---|---|
| T1 确认范围与冻结计划 | **已完成** | 计划 v1.0 已评审并冻结 |
| T2 开通管理员测试账号 | **进行中** | 已生成[账号开通申请单模板](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n2a-account-application-template.md)，待填写并走五级审批；账号尚未开通 |
| T3 准备验证实例（18085、`dev,eval`、增强关闭） | 未开始 | 依赖 T2 |
| T4 备份图谱三表并校验条数 | 未开始 | 依赖 T3 |
| T5~T6 只读接口点验 + 权限负向验证 | 未开始 | 依赖 T4 |
| T7~T9 同步/异步重建 + 开关切换强制重抽 | 未开始 | 依赖 T6 |
| T10 清理接口点验与数据对账 | 未开始 | 依赖 T9 |
| T11~T12 回滚演练 + 审计抽查 | 未开始 | 依赖 T10 |
| T13~T15 全量回归、账号回收、验收签署 | 未开始 | 依赖 T11/T12 |

**关键里程碑**

| 里程碑 | 判定条件 | 当前状态 |
|---|---|---|
| M1 准备就绪 | 账号开通、实例启动、备份校验通过 | **未达成**（阻塞于 T2） |
| M2 只读与权限通过 | `/stats`、`/query`、`/chunks` 全绿，403 用例通过 | 未开始 |
| M3 重建能力通过 | 同步 `reused=true`、异步 `DONE`、`extractedChunks=202` | 未开始 |
| M4 清理与回滚通过 | 清理后 802/1713，恢复逐项一致 | 未开始 |
| M5 阶段验收 | V1~V10 全绿并签署 A7 | 未开始 |

**剩余待办（按依赖顺序）**：T2 账号开通 → T3 实例就绪 → T4 备份校验 → T5~T10 接口点验 → T11~T12 回滚与审计 → T13~T15 回归、回收与验收。

### N2-A 待办与放行条件

| 待办 | 放行条件 |
|---|---|
| T2 开通管理员测试账号 | 最小权限（仅图谱接口）、有效期 ≤3 天、用后回收 |
| T5~T10 接口点验 | 账号就绪 + 备份完成 + 双人复核到场 |
| T11~T15 回滚/审计/验收 | T10 通过 |

---

## 九、D7/D9/D14 与真实模型端到端（详见专项报告）

专项报告：[rag-p2.0-d7-d9-d14-verification.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-d7-d9-d14-verification.md)

| 任务 | 结果 |
|---|---|
| 真实模型增强 | 链路全通、构建 4.9 分钟达标；48 次调用仅 1 条有效边（27% 超时 + 34 次空结果），**维持 `llm-extract=false`** |
| D7 指标 | 口径修正为 `candidates=called+budgetSkipped`、`called=succeeded+timedOut+failed`、`succeeded=produced+empty`，单测与真实数据对账一致 |
| D9 阈值 | 0%、50%、100% 悬空四场景验证；`max-dangling-ratio=0.01` 固化，给出三阶段调优路径 |
| D14 清理 | 实测删除 1 条模型边、802 节点零影响；备份恢复 802/1713/4 与实验前一致 |
| 数据安全 | 实验前备份、实验后恢复，评估库最终与实验前完全一致 |

---

## 八、L2 补充验收：D4 实体归一化 + D5 关系线索词兜底

### 8.1 实施内容

| 文件 | 改动 |
|---|---|
| [LlmGraphEnricher.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/LlmGraphEnricher.java) | **D4**：新增 `normalize()`（NFKC + 去空白）、默认停用词表（医生/医嘱/剂量/不适等 17 个）、词表别名回链、包含关系标记 `needsReview`；**D5**：`INTERACTS_WITH` 须证据句命中线索词，否则降级 `CO_OCCURS` 并写 `props.downgraded=true` |
| [KnowledgeGraphExtractor.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphExtractor.java#L43-L46) | `INTERACTION_CUES` 由 private 调整为包内可见，供增强器复用同一套线索词，避免两套口径漂移 |
| [LlmGraphEnricherTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/knowledge/graph/LlmGraphEnricherTest.java)（新增） | 3 个用例：泛化词过滤+别名回链+待复核标记；无线索词降级；有线索词保留 |

新增配置：

```yaml
care.rag.graph.llm-strict-relation: true   # 严格关系校验，关闭后回到模型直判
care.rag.graph.llm-stop-words: ""          # 逗号分隔，按社区语料追加泛化词
```

### 8.2 验收记录

| 验收项 | 方法 | 结果 |
|---|---|---|
| 泛化词不入图 | `normalizesAndFiltersEntities` | 通过：`医生` 被过滤 |
| 别名回链词表 | 同上 | 通过：`拜阿司匹灵` → 节点键 `entity:阿司匹林` |
| 包含关系待复核 | 同上 | 通过：`血压` 命中 `props.needsReview=true` |
| 无线索词降级 | `downgradesInteractionWithoutCue` | 通过：关系为 `CO_OCCURS` 且 `props.downgraded=true` |
| 有线索词保留 | `keepsInteractionWithCue` | 通过：`同服` 命中，保留 `INTERACTS_WITH` |
| 图谱相关回归 | 7 个测试类 | **40/40 通过** |
| 全量回归 | `mvn -o -B test` | **1345 测试，仅 1 个既有无关失败** |
| 打包 | `mvn -o -q -B -DskipTests package` | 成功（19:19:15） |

### 8.3 与关键路径的衔接

- D4 解决「图膨胀与噪声种子」，D5 解决「无依据的医学相互作用」，二者共同构成开启 `llm-extract` 的门槛；
- 增强器现在复用抽取器的 `INTERACTION_CUES`，规则抽取与模型增强对「相互作用」的判定口径一致；
- 归一化冲突不再自动合并，而是落 `needsReview` 标记，符合「医学领域不自动语义合并」的既定原则。

### 8.4 遗留

| 编号 | 事项 | 前置条件 |
|---|---|---|
| L2-1 | 真实模型增强的端到端验收（观测泛化词过滤率、降级率、构建耗时） | 需启用模型 + 管理员权限触发 `POST /rebuild?async=true` |
| L2-2 | D7 增强指标端点、D9 悬空边阈值、D14 清理回滚 | 按方案第三、四阶段推进 |