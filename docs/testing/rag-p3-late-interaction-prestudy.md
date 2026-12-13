
# RAG P3 预研：细粒度 late-interaction（ColBERT 类）检索设计

| 项目 | 内容 |
|---|---|
| 文档名称 | rag-p3-late-interaction-prestudy |
| 版本 | V0.1（预研） |
| 编制日期 | 2026-12-13 |
| 状态 | **预研设计，不改主链路**（对应 `docs/testing/rag-optimization-plan.md` §三 P3） |
| 适用仓库 | `e:\ICT\Medical`（main 分支） |
| 前置 | P0/P1 已实施（相关性 53.58%）；P2 图增强代码就绪（默认关） |

---

## 一、背景与定位

P0/P1 后检索相关性由 28.67% 提升至 **53.58%**（口径修正后，全库 oracle 上限 65.11%），剩余缺口主要来自**召回与排序的粒度**：当前是「切片级单向量 + 内存余弦」，一条切片只被压成一个向量，问题中的关键实体/数值/否定词与切片正文的细粒度匹配信号被平均掉。

P3 的目标是评估并（如可行）引入 **late-interaction（ColBERT 类）检索**：把文档与查询都表示为 **token 级多向量**，用 MaxSim 类交互打分，保留词项级匹配证据，从而在不改生成层的前提下提升相关性。

**本期只交付预研设计文档**，不新增/改动任何主链路代码；是否进入 POC 由本文档的决策门槛决定。

---

## 二、现状与差距（证据）

| 维度 | 现状 | 与 late-interaction 的差距 |
|---|---|---|
| 文档表示 | 每切片 1 条向量，存 `knowledge_chunk_vector.vector_json`（JSON 数组）+ `dim` | 需每切片 N 条 token 向量 |
| 向量模型 | `LlmClientService.embed` → OpenAI 兼容 `/embeddings` 远程 API；模型由 `agent.llm.embedding-model` 指定（`application.yml:146`，默认空） | 需支持 **多向量输出**（ColBERT/BGE-M3 类）或自训练 token 编码 |
| 相似度 | 进程内余弦排序（`KnowledgeVectorStore.java:348-378`），硬阈值 `MIN_SEMANTIC_SCORE=0.25` | 需 MaxSim / 词项级交互 |
| 索引 | 无 HNSW/IVF，仅普通索引 `idx_embedding_model`（`V46__knowledge_chunk_vector.sql`） | 需近似近邻或倒排候选生成 |
| 关键词通道 | 「bm25」实为内存词表加权（`CareKnowledgeService.search`）；真 BM25 在可选 SAG2（SQLite FTS，默认关） | 可直接复用为候选生成器 |
| 融合排序 | `RagFusion.fuse` RRF（K=60），**无独立 rerank** | 需新增 `COLBERT` 通道或作为 reranker |
| 图谱 | `GraphRetriever` BFS，融合非 RRF、无显式权重 | 保持独立，不纳入本次 |
| 评测 | `scripts/rag/rag_e2e_test.py`：相关性=问题↔引用（标题+正文）二元组覆盖率；最新 53.58% | 复用同口径 + 增 token 级诊断指标 |

**结论**：全库无 token 级检索、无近邻索引、无 rerank；P3 属**新检索范式 + 新存储结构**，成本高，故先预研。

---

## 三、技术选型对比

| 方案 | 表示 | 打分 | 存储放大 | 工程复杂度 | 适用性 |
|---|---|---|---|---|---|
| **ColBERTv2 + PLAID** | 每 token 1 向量（可蒸馏/量化） | 压缩域 MaxSim | 高（N×） | 高（需 C++ 引擎/ONNX） | 效果标杆，运维重 |
| **BGE-M3（dense+sparse+multi-vector）** | 多向量 + 词项稀疏权重 | MaxSim + 稀疏混合 | 高 | 中（ONNX 本地推理，可复用现有嵌入链路） | **推荐起步** |
| **jina-colbert-v2** | 多向量 | MaxSim | 高 | 中（远程 API） | 快速验证，受网络/成本约束 |
| **自研轻量 ColBERT-style** | 复用现有嵌入模型 + token 池化投影 | MaxSim（torch/ONNX 小模型） | 中 | 中高（需训练/校准） | 长期可控 |
| **保持现状 + 增 rerank** | 单向量 | 交叉编码器重排 | 低 | 低 | 作为对照基线 |

**推荐路径**：先用 **BGE-M3（ONNX 本地、离线批量编码）** 做 POC，对比「现有单向量」与「多向量 MaxSim」在同一评测集上的 recall@k / ndcg@k / 相关性；若收益不足则回退到「保持现状 + 交叉编码器 rerank」这一低风险方案。

---

## 四、方案设计（目标形态）

### 4.1 索引结构

新增 token 向量表（示意，实际类型以所选模型维度与量化方式为准）：

| 表 | 关键列 | 说明 |
|---|---|---|
| `knowledge_chunk_token_vector` | `chunk_key`、`token_idx`、`token_text`、`vector_json`、`dim`、`model`、`content_hash` | 每切片 N 行；`model`+`content_hash` 决定失效重建 |
| `knowledge_token_posting`（可选） | `token_text`、`chunk_key`、`token_idx` | 倒排候选生成（布尔命中） |
| `knowledge_chunk_vector`（现有） | 不变 | 保留单向量通道，用于降级与融合对照 |

- **候选生成**：优先复用现有 BM25/词表加权 + 单向量召回得到候选池（top-M，M 取 50–200），再对候选池做 MaxSim 精排，控制打分开销。
- **量化**：token 向量用 int8 标量量化或二值化（ColBERT 常见 2bit），把存储放大压到可接受区间（预估 token 数为切片数的 5–15 倍，需实测）。
- **索引**：MySQL 不适合近邻检索；POC 阶段用**内存索引**（FAISS IP/Flat 或 SQLite+倒排），线上化再评估 Qdrant/Milvus/独立向量库，避免把索引耦合进业务库。

### 4.2 打分与融合

```
score_colbert(q, d) = Σ_{i ∈ tokens(q)} max_{j ∈ tokens(d)} cos(q_i, d_j)
```

- 归一化后与现有通道做 RRF 融合：在 `RagFusion` 增加 `COLBERT` 通道常量与可配置 `weight`。
- 两阶段：**粗筛候选（现有链路）→ MaxSim 精排（新增）**，避免全库 token 级暴力计算。
- 保留 `MIN_SEMANTIC_SCORE`/`semantic-min` 语义阈值口径，MaxSim 分数映射到同一量纲后复用阈值（需标定）。

### 4.3 与现有链路的集成点（仅设计，不实施）

- 编码侧：知识库重建时并行产出 token 向量（新增独立组件，复用 `KnowledgeVectorStore` 的失效/版本口径）。
- 检索侧：`RagAnswerService.searchLoop` 在 `hybridRetrieve` 后增加「late-interaction 精排」分支，受开关控制。
- 融合侧：`RagFusion.fuse` 增加通道；图谱条目逻辑不变。
- 开关：`care.rag.colbert.enabled=false`（默认关）、`care.rag.colbert.candidate-m=100`、`care.rag.colbert.weight`、`care.rag.colbert.model`。

---

## 五、成本评估

| 项 | 影响 | 估算/说明 |
|---|---|---|
| 存储 | token 向量使向量数据量放大约 5–15× | 需按实测切片数 × 平均 token 数 × 维度 × 字节数（量化后）核算；独立表便于归档/重建 |
| 编码 | 重建时 embedding 调用量显著上升 | 建议**本地 ONNX 批量编码**，避免逐 token 远程 API 调用与限流 |
| 延迟 | MaxSim 为 O(\|q\|×\|d\|) 交互 | 粗筛候选池 + 量化 + 早停；p95 目标仍 ≤8000ms，需实测 |
| 内存 | 内存索引占用 | 需纳入压测（参考并发 16 现有 p95≈3ms 的余量） |
| 运维 | 新组件/新索引/新失效链路 | 复用现有重建开关与版本元数据口径，降低复杂度 |

---

## 六、评测口径

1. **复用** `scripts/rag/rag_e2e_test.py` 同口径（20 用例 / 5 场景；相关性＝问题↔引用（标题+正文）二元组覆盖率），保证与 53.58% 基线可比。
2. **新增离线诊断**（POC 阶段）：recall@k、precision@k、ndcg@k、MaxSim 分数分布、候选池命中率、token 命中贡献 top 词。
3. **门禁**：检索相关性 ≥ 基线 +5 个百分点且 recall@k 不降、p95 ≤8000ms、幻觉率 ≤5%、准确率 ≥90%。
4. **对照**：与「现状单向量」「现状 + 交叉编码器 rerank」两组对照，确认增益来自 token 级交互而非额外候选。

---

## 七、灰度与回滚

- 开关默认 `false`，异常一键关闭即回到现状（`care.rag.colbert.enabled=false`）。
- 灰度：按 `query.hashCode()%100` 稳定分桶（与既有 HyDE/缓存同风格），先 5%→10%→50%。
- 双写/影子：POC 阶段离线双跑不生效；灰度期可「影子模式」只比对不返回。
- 回滚：配置级，无需回退代码；索引可保留但停止读取。

---

## 八、风险与开放问题

| 风险 | 缓解 |
|---|---|
| 多向量模型与现有单向量口径不一致，融合阈值难标定 | 固定模型版本 + 离线标定 + 灰度小流量 |
| 存储/延迟放大超预期 | 候选池粗筛 + 量化 + 内存索引；先压测再全量 |
| 中文医疗文本 token 化（分词/数值/缩写）效果不确定 | POC 用真实评测集验证；必要时叠加词表/sparse 混合 |
| 重建成本上升影响知识库更新时效 | 增量重建 + 异步 + 版本元数据失效 |
| 远程 embedding API 多向量支持与限流 | 优先本地 ONNX；保留远程降级路径 |

**开放问题**：① 现有 `agent.llm.embedding-model` 是否支持多向量？② 生产是否允许引入独立向量库/内存索引？③ token 向量保留周期与归档策略？

---

## 九、分阶段实施建议

| 阶段 | 内容 | 交付 | 门槛 |
|---|---|---|---|
| **P3 预研（本文档）** | 选型、结构、成本、评测、灰度设计 | 本设计文档 | 评审通过 |
| POC（如立项） | 离线构建 token 索引，评测集对比三方案 | 离线对比报告 | 相关性 +≥5pt 且 recall 不降 |
| 影子模式 | 线上双跑不生效 | 影子比对报告 | 延迟/内存达标 |
| 灰度 | 开关 + 分桶 | 灰度观测 | 质量红线不破 |
| 全量/回滚 | 决策 | 全量或回滚 | 达标全量，不达标回滚 |

**本次交付边界**：仅完成「P3 预研」阶段，不新增代码、不改主链路。

---

## 十、结论

- late-interaction 与现状「切片级单向量 + 无 rerank」相比，理论上有助于提升细粒度匹配相关性，但**存储/延迟/运维成本显著**，且依赖多向量模型与索引工程。
- 建议以 **BGE-M3 多向量 + 候选池粗筛 + 量化内存索引** 做低成本 POC，并以「现状 + 交叉编码器 rerank」作为低风险对照；POC 达标后再评估线上化。
- 在 POC 结论产出前，不进入主链路改造。
