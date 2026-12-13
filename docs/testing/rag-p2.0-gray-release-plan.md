
# P2 图增强开启前灰度验证方案

| 项目 | 内容 |
|---|---|
| 文档名称 | rag-p2.0-gray-release-plan |
| 版本 | V1.0 |
| 编制日期 | 2026-12-13 |
| 状态 | **待评审**（评审通过后按阶段执行） |
| 适用仓库 | `e:\ICT\Medical`（`yinling-medguard`） |
| 前置文档 | [rag-p2.0-repair-plan.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-repair-plan.md)、[rag-p2.0-keypath-acceptance.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-keypath-acceptance.md)、[rag-p2.0-n1-model-replacement.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n1-model-replacement.md)、[rag-p2.0-d7-d9-d14-verification.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-d7-d9-d14-verification.md) |

---

## 一、背景与目标

P2 图增强代码已就绪（`LlmGraphEnricher` 实体归一化 + 关系降级、`KnowledgeGraphStore` 开关纳入重建判据/规则边优先去重/悬空回退），但**真实模型端到端产出不稳定**：N1 替换模型后产出率 2.1%→72.9%，而 D7/D9/D14 实测 48 次调用仅 1 条有效边（27% 超时 + 34 次空结果），故 `care.rag.graph.llm-extract=false` 维持关闭。

**本方案目标**：在开启 `llm-extract` 前，用可复现、可回滚的灰度步骤，验证「增强图质量达标 + 检索收益为正 + 成本/延迟可控」，再决定是否全量。

**核心难点**：图增强是**构建期**行为（重建时一次性抽边），不是请求期行为；因此灰度必须拆成**构建期灰度**与**检索期灰度**两段，不能只做查询分桶。

---

## 二、灰度对象与维度

| 阶段 | 灰度对象 | 维度 | 现状能力 | 缺口 |
|---|---|---|---|---|
| 构建期 | 参与增强的切片范围 | 按 `chunk_key` 稳定哈希分桶（百分比） | 仅 `enrich.max-calls` 顺序截断，无哈希分桶 | 需新增 `enrich.gray-percent` |
| 检索期 | 是否启用「图增强通道」 | 按 `question.hashCode()%100` 分桶 | `RagAnswerService.grayAllowed` 可复用风格；图通道无独立开关 | 需新增图通道灰度开关（检索期） |
| 影子期 | 增强图质量（不生效） | 离线评测，不影响线上 | `scripts/rag/_p2_enrich_probe.py`、`GraphRagQualityTest` | 需补图检索专属评测脚本 |

> **原则**：任何阶段都不允许「增强图已全量写入、但线上无灰度」的裸奔状态；检索期灰度必须能一键回到现状图通道。

---

## 三、前置开发项（灰度前必须完成）

| 编号 | 开发项 | 说明 | 规模 |
|---|---|---|---|
| G1 | `care.rag.graph.enrich.gray-percent`（0–100，默认 0） | `enrichIfNeeded` 候选切片按 `chunk_key` 稳定哈希取模分桶，保证同一切片在多次重建中归属稳定；0=不增强，100=全量。仅新增灰度判定，不改变抽取逻辑 | 小 |
| G2 | 图检索专属评测脚本 `scripts/rag/graph_quality_test.py`（或扩展 `GraphRagQualityTest`） | 固定 202 条真实语料 + 场景用例，输出 命中@3、链路完整性、无效检索率、可溯源率、检索 P95，并支持「纯规则图 vs 增强图」对照模式 | 中 |
| G3 | `needsReview`/模型边抽查导出 | `GET /api/admin/knowledge/graph/needs-review`（或导出脚本），按 `props.source=llm`、`props.needsReview=true` 列出待复核节点，供人工抽查 | 小 |
| G4 | 增强成本观测 | 在 `stats.enrich` 暴露 `modelCalls`、`promptTokens/completionTokens`、`wallMs`（D7 已有部分口径，补齐 Token 与耗时） | 小 |

> G1 未落地前，构建期灰度只能用 `max-calls` 顺序截断，**有偏且不可复现**，仅可作为应急，不得作为验收依据。

---

## 四、分阶段方案

### 阶段 P0：准备与基线冻结

| 项 | 内容 |
|---|---|
| 备份 | 备份 `knowledge_graph_node` / `knowledge_graph_edge` / `knowledge_index_meta` 三表，记录基线规模（评估库 802 节点 / 1713 边 / 4 元数据） |
| 基线指标 | 检索相关性 **53.58%**（20 用例）；图检索 P95（离线 6ms / 真实库 40ms）；e2e 延迟 p95；hallucination=0；准确率/召回 |
| 金标集 | 冻结图增强专属用例集（L4）：202 条语料 + 5 场景 20 用例 + 人工标注「应召回/不应召回」各 ≥20 条 |
| 环境 | 独立评估实例（`dev,eval`，增强关闭）+ 管理员测试账号（最小权限、≤3 天、用后回收） |
| 门禁 | 备份校验一致 + 基线报告留档 + 双人复核到场 |

### 阶段 P1：离线影子验证（不生效）

| 步骤 | 操作 |
|---|---|
| 1 | 在评估库开启 `llm-extract=true`、`enrich.gray-percent=100`，`POST /rebuild?async=true` 触发全量重抽 |
| 2 | 采集 `stats.enrich`：`candidates/called/succeeded/produced/empty/timedOut/failed`、构建总耗时、模型 Token |
| 3 | 运行 G2 图检索评测（纯规则图 vs 增强图对照）与 `rag_e2e_test.py` |
| 4 | G3 导出 `needsReview` 与模型边，人工抽查（≥50 条），统计误报率 |
| 5 | 检查悬空率：`knowledge_graph_edge` 中 `from_key/to_key` 悬空占比，验证 `max-dangling-ratio=0.01` 回退是否触发 |

**P1 门禁**（全部满足才进入 P2）：

| 指标 | 门槛 |
|---|---|
| JSON 合法率 | 100%（N1 已达标，复现） |
| 有效产出率 `produced/called` | ≥50%（现状真实 72.9%，留冗余） |
| 悬空率 | <1%（否则整批回退纯规则图） |
| 图检索质量 | 命中@3 ≥0.8、链路完整性=1.0、无效检索 ≤0.2、可溯源=1.0 |
| 图检索 P95 | ≤50ms |
| needsReview 误报率 | ≤20%（人工抽查） |
| 增强噪声 | 泛化词入图 = 0；无原文证据边 = 0 |

### 阶段 P2：构建期灰度（按切片分桶）

| 档位 | `enrich.gray-percent` | 观察周期 | 放行条件 |
|---|---|---|---|
| 1 | 5% | ≥1 天 | P1 全部门禁 + 图规模增量符合预期（≈候选切片×5%） |
| 2 | 10% | ≥2 天 | 检索期未开，仅观测构建质量/成本/耗时 |
| 3 | 25% | ≥2 天 | 同上 |
| 4 | 50% | ≥3 天 | 同上 |
| 5 | 100% | ≥3 天 | 构建耗时 ≤5 分钟预算；成本（Token/调用）在预算内 |

- 每档重建后复跑 P1 的评测脚本（G2）与 `stats.enrich` 对账；
- 记录「图规模增量 / 候选数 / 调用数 / Token / 构建耗时」曲线，异常即停；
- 本阶段**检索期不启用增强通道**，线上召回与基线一致。

### 阶段 P3：检索期灰度（按查询分桶，A/B）

前提：P2 到 100%，增强图已全量写入。

| 档位 | 图通道灰度比例 | 观察周期 | 放行条件 |
|---|---|---|---|
| 1 | 5% | ≥2 天 | 相关性 ≥ 基线，红线不破 |
| 2 | 10% | ≥3 天 | 相关性 ≥ 基线 +3pt |
| 3 | 50% | ≥3 天 | 相关性 ≥ 基线 +5pt |
| 4 | 100% | 持续观测 | 达标后转全量 |

- 灰度开关：`care.rag.graph.retrieval-gray-percent`（查询哈希分桶，复用 `RagAnswerService.grayAllowed` 同风格）；
- 对照组：未命中灰度的查询走现状图通道；
- 观测口径：`rag_e2e_test.py` 相关性/准确率/召回/grounded/hallucination + 服务端 p95 延迟。

**P3 门禁**：

| 指标 | 门槛 |
|---|---|
| 检索相关性 | ≥ 基线 53.58%（全量目标 ≥ +5pt） |
| 准确率 / 召回 / grounded | 不低于基线 |
| hallucination | ≤5% |
| 服务端 p95 延迟 | ≤8000ms（沿用项目红线） |
| 图检索 P95 | ≤50ms |

### 阶段 P4：全量与回滚演练

| 项 | 内容 |
|---|---|
| 全量 | `llm-extract=true`、`enrich.gray-percent=100`、`retrieval-gray-percent=100` |
| 回滚 | 一键 `llm-extract=false`：元数据 `graph_llm_extract` 变化触发全量重抽，回到纯规则图；或 `DELETE /api/admin/knowledge/graph/llm` 仅清模型边（D14 已实测） |
| 演练 | 清理后核对 802/1713/4 与实验前一致；检索指标回到基线；双人复核 |
| 留档 | 每档配置快照、指标报告、抽查记录归档至 `docs/testing/` 与 `scripts/rag/reports/` |

---

## 五、观测指标与工具

| 类别 | 指标 | 来源 |
|---|---|---|
| 构建 | `candidates/called/succeeded/produced/empty/timedOut/failed`、`budgetSkipped`、`wallMs` | `stats.enrich` / `stats.enrichTotal`（[KnowledgeGraphStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStore.java)） |
| 成本 | 模型调用次数、prompt/completion Token、耗时 | `stats.enrich`（需 G4 补齐 Token） |
| 图质量 | 节点/边规模、悬空率、模型边占比、`needsReview` 数量 | 三表 SQL + G3 导出 |
| 检索质量 | 命中@3、链路完整性、无效检索、可溯源、相关性 | G2 脚本 + `scripts/rag/rag_e2e_test.py` |
| 延迟 | 图检索 P95、服务端 p95 | G2 / e2e 报告 |
| 人工 | `needsReview` 抽查误报率 | G3 + 双人复核 |

---

## 六、回滚预案

| 触发条件 | 动作 | 预期恢复 |
|---|---|---|
| 有效产出率 <50% 或悬空率 ≥1% | 立即停止扩大灰度，`gray-percent` 回退上一档 | 构建质量恢复 |
| 图检索 P95 >50ms 或无效检索 >0.2 | 停止扩大灰度，`retrieval-gray-percent` 回退 | 检索延迟恢复 |
| 相关性跌破基线或 hallucination >5% | 一键 `retrieval-gray-percent=0`（关闭图通道） | 检索质量回基线 |
| 出现医学错误关系/严重噪声 | `llm-extract=false` 触发全量重抽纯规则图；必要时 `DELETE /llm` | 回到 802/1713/4 |
| 构建超时/内存异常 | `enrich.max-calls` 调小 + `timeout-seconds` 收紧；必要时异步重建 | 构建完成、规则结果保留 |

---

## 七、风险与对策

| 风险 | 对策 |
|---|---|
| 真实模型产出波动大（超时/空结果） | 预算+超时+悬空回退三重保护；先影子验证再灰度 |
| 增强切片选择有偏（顺序截断） | 用 G1 稳定哈希分桶替代 `max-calls` 顺序截断 |
| 增强图全局一份，检索期无法对照 | P2 只做构建期灰度；P3 用查询分桶 + 图通道开关 |
| 医学错误关系进入图谱 | D5 关系线索词降级 + `needsReview` 人工抽查 + `DELETE /llm` 快速清理 |
| 构建成本超预算 | Token/耗时观测 + 分档控制 + 5 分钟预算 |
| 评估集与线上分布不一致 | 金标集冻结 + 线上灰度 A/B 双重验证 |

---

## 八、配置清单（灰度相关）

```yaml
care:
  rag:
    graph:
      llm-extract: ${CARE_RAG_GRAPH_LLM_EXTRACT:false}        # 总开关
      enrich:
        concurrency: ${CARE_RAG_GRAPH_ENRICH_CONCURRENCY:6}
        timeout-seconds: ${CARE_RAG_GRAPH_ENRICH_TIMEOUT_SECONDS:10}
        max-calls: ${CARE_RAG_GRAPH_ENRICH_MAX_CALLS:48}
        gray-percent: ${CARE_RAG_GRAPH_ENRICH_GRAY_PERCENT:0}   # 【新增 G1】构建期分桶
      llm-strict-relation: ${CARE_RAG_GRAPH_LLM_STRICT_RELATION:true}
      llm-stop-words: ${CARE_RAG_GRAPH_LLM_STOP_WORDS:}
      max-dangling-ratio: ${CARE_RAG_GRAPH_MAX_DANGLING_RATIO:0.01}
      retrieval-gray-percent: ${CARE_RAG_GRAPH_RETRIEVAL_GRAY_PERCENT:0}  # 【新增】检索期分桶
```

---

## 九、验收清单

| 编号 | 验收项 | 方式 | 通过标准 |
|---|---|---|---|
| V1 | 影子图构建 | `POST /rebuild?async=true` + `stats.enrich` | 构建 ≤5 分钟，指标对账一致 |
| V2 | 增强质量门禁 | G2 评测 + SQL 悬空率 | 见 P1 门禁 |
| V3 | needsReview 抽查 | G3 导出 + 人工 | 误报率 ≤20% |
| V4 | 构建期灰度分档 | 5%→100% 逐档重建 | 各档门禁达标、无异常 |
| V5 | 检索期 A/B | 查询分桶 + e2e | 相关性 ≥ 基线 +5pt，红线不破 |
| V6 | 回滚演练 | 关闭开关 / `DELETE /llm` | 恢复 802/1713/4 与基线指标 |
| V7 | 全量留档 | 配置快照 + 报告 | 双人复核签署 |

---

## 十、进度记录

| 时间 | 事件 | 状态 |
|---|---|---|
| 2026-12-13 | 方案 V1.0 编制 | 待评审 |
| 2026-12-13 | G1 `enrich.gray-percent` 构建期哈希分桶 | 已完成（[KnowledgeGraphStore.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/KnowledgeGraphStore.java)；单测 31 例全绿，行覆盖 85.4%、分支 81.1%） |
| 2026-12-13 | G2 图检索专属评测脚本 `scripts/rag/graph_quality_test.py` | 已完成（42 例 Python 单测全绿，覆盖 99%；202 条语料金标校验通过） |
| — | G3 needsReview 导出 / G4 成本观测 | 未开始 |
| — | P0 准备与基线冻结 | 未开始 |
| — | P1 影子验证 | 未开始 |
| — | P2 构建期灰度 | 未开始 |
| — | P3 检索期灰度 | 未开始 |
| — | P4 全量与回滚演练 | 未开始 |

---

## 十一、结论

1. 图增强开启必须走「**影子 → 构建期分桶 → 检索期分桶 → 全量**」四步，任何一步不得跳过；
2. 前置开发项 G1（构建期哈希分桶）是灰度可复现的关键，G2（图检索评测）是质量门禁的关键，二者未落地不得开启 `llm-extract=true`；
3. 保留两条独立回滚路径（关总开关触发全量重抽 / `DELETE /llm` 清模型边），任一异常可分钟级回退；
4. 本方案只定义验证流程，不改变现有代码；G1/G3 为新增配置与接口，需按项目约束双人复核后合入。
