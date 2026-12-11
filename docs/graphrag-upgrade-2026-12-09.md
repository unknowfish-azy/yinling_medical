# GraphRAG 知识图谱增强升级实施报告（2026-12-09）

> 范围：`/api/knowledge/ask` 知识问答 + 智能体 `knowledge.search` 工具；本期不改前端。
> 抽取方式：规则 + 词表为主，模型增强（`LlmGraphEnricher`）可选且默认关闭。
> 依据：《GraphRAG 知识图谱增强升级实施计划》（计划文件未修改）。

## 一、结论摘要

1. 在原有「切片 + 向量」链路之上新增知识图谱层：节点（实体/概念/主题/切片）与边（MENTIONS / CO_OCCURS / INTERACTS_WITH / HAS_ATTRIBUTE / SAME_TOPIC），每条边都带 `chunkKey + snippet + offset` 原文溯源。
2. 检索侧新增实体链接与多跳 BFS：返回种子、关联边、证据路径与 `pathCompleteness`，多概念问题按 `seedCount` 加分；向量检索保持原样，图谱作为补充。
3. 新增模型自主检索：`RagQueryPlanner` 判断是否检索、给出检索词；`RagRetrievalValidator` 用相关性/完整性/可用性三指标决定「采纳 / 改写重试 / 不足」，改写只重试一次且重复改写会被阻止；决策落 `rag_retrieval_trace` 并进入 `RagMetrics`。
4. 全量测试 1318 项、失败 1 项（既有 `AuthPathExclusionTest` 与演示登录放行路径不同步，与本升级无关）；GraphRAG 相关 9 个测试类 61 项全部通过。
5. 实测（真实 202 条知识条目抽图）：复杂问题命中率@3 = 0.90（目标 ≥0.8）、链路完整性 = 1.0（目标 =1.0）、答案可溯源率 = 1.00（目标 ≥0.95）、无效检索率 = 0.00（目标 ≤0.2）；图构建 30~41ms（目标 <2s）、图检索 P95 = 2~3ms（目标 <50ms）。

## 二、现状与缺口（改造前）

```
用户问题
  → CareKnowledgeService.search()   关键词/标签/词表加权 + 可选语义分
  → KnowledgeVectorStore.search()   切片向量 + 内存余弦 TopN
  → RagAnswerService.retrieve()     向量优先、关键词补齐、标题去重、TopN 截断
  → generate()                      编号切片拼上下文，只允许依据资料生成
  → AgentReasoningVerifier          答复复核（不新增事实的修订）
  → appendCitations()               末尾参考来源
```

| 缺口 | 影响 |
| --- | --- |
| 只有切片与向量，没有实体、关系、属性 | 跨条目关联只能靠标题/标签相似 |
| 无多跳检索 | 「华法林 + 阿司匹林 + 出血」这类多概念交叉问题只能靠单条命中 |
| 检索是否必要、召回是否够用没有显式判断 | 无命中直接返回未收录，不会改写查询重试，决策无留痕 |
| `knowledge.search` 与 `/api/knowledge/ask` 各自为战 | 两条链路不共享图谱证据 |

## 三、改造点总览

| 要求 | 落地 |
| --- | --- |
| 知识图谱构建 | `KnowledgeGraphExtractor`（规则+词表）+ `KnowledgeGraphStore`（落库/加载/增量）+ V48 三张表；每条边带原文证据 |
| 图谱增强检索 | `GraphRetriever`：实体链接（别名最长优先）、多跳（≤2 跳，可配）、多概念加分、路径证据；结果并入问答与智能体工具 |
| 模型自主检索与校验 | `RagQueryPlanner` + `RagRetrievalValidator` + 检索循环 + `RagTraceStore` + `RagMetrics` 扩展 |
| 工程与验收 | 8 个新增测试类 + 质量评测 + 本报告 + `docs/api.md` 更新；兼容/降级矩阵见第十节 |

## 四、数据模型（V48，仅新增表）

`src/main/resources/db/migration/V48__knowledge_graph_rag_trace.sql`

### 4.1 `knowledge_graph_node`

| 列 | 说明 |
| --- | --- |
| `node_key` PK | `entity:华法林` / `concept:卒中` / `topic:出血` / `chunk:抗条目标题` |
| `node_type` | ENTITY / CONCEPT / TOPIC / CHUNK |
| `name` / `category` / `aliases` | 展示与实体链接 |
| `props_json` | 实体属性表；chunk 节点存正文、来源、机构、复核日期、证据等级、标签 |
| `content_hash` | chunk 节点增量判断 |
| `updated_at` | 更新时间 |

索引：`idx_node_type(node_type)`、`idx_node_name(name)`。

### 4.2 `knowledge_graph_edge`

| 列 | 说明 |
| --- | --- |
| `edge_key` UNIQUE | `md5(from|relation|to|chunkKey|snippet)`，幂等写入 |
| `from_key` / `to_key` | 节点键 |
| `relation` / `weight` | 关系与路径权重（MENTIONS 1.0、INTERACTS_WITH 0.8、HAS_ATTRIBUTE 0.6、CO_OCCURS 0.5、SAME_TOPIC 0.4） |
| `chunk_key` / `snippet` / `offset_start` / `offset_end` | 原文溯源四要素 |
| `content_hash` | 按切片复用抽取结果 |
| `props_json` | 别名、属性键值、共享标签、来源（rule/llm） |

索引：`idx_edge_from`、`idx_edge_to`、`idx_edge_relation`、`idx_edge_chunk`。
不建「词表 related」这类无原文落点的边；`related` 只用于查询扩展。

### 4.3 `rag_retrieval_trace`

`request_id / scene / user_id / elder_id / question / normalized / decision / reason / source / attempt / queries_json / seeds_json / hit_titles_json / validation_json / latency_ms / created_at`，按时间与决策建索引。表不可用时写入静默降级，不影响问答。

## 五、图谱构建与增量更新

包 `com.example.ylysh.service.knowledge.graph`：

1. `KnowledgeGraphNode` / `KnowledgeGraphEdge` / `KnowledgeGraph`：不可变内存图，同时维护出边与入边索引（检索双向可达）；`chunk()` 兼容「带前缀节点键 / 裸切片键 / 条目标题」三种写法；`locateEvidence(chunkKey, snippet)` 校验证据能否在正文或标签中定位。
2. `KnowledgeGraphExtractor`（纯函数、可单测）：
   - 实体/概念：词表 name+aliases 最长优先匹配，生成 `MENTIONS` 边并记录句子级 snippet 与偏移；
   - 属性：属性键或其值片段出现在正文时生成 `HAS_ATTRIBUTE`；
   - 关系：同切片共现 → `CO_OCCURS`，同句/同条含「同服/联用/间隔」等线索升级为 `INTERACTS_WITH`；
   - 同主题：共享实体或标签 ≥2 生成 `SAME_TOPIC`，证据片段必须是本条目原文可核对的形式（实体名不在原文时退回实体别名，找不到则放弃该边）；
   - 标签（>2 字且非停用词）建 `topic:` 节点，补足词表外覆盖；
   - 上限：单切片 20 实体 / 60 对共现 / 3 条同主题 / 40 条属性边；出口按 `edge_key` 去重，避免唯一键冲突；
   - `planReuse(chunks, existingByChunkKey)`：把切片分为「复用 / 重抽 / 删除」三组。
3. `KnowledgeGraphStore`：启动加载、`ApplicationReadyEvent` 异步构建；文档哈希 + 抽取器版本 + 词表版本三者未变时跳过重建；未变切片复用旧边，仅新增/变更切片重抽；节点整体重建并清理已移除切片的边；任何异常降级为空图，不阻断问答。
4. `LlmGraphEnricher`（`care.rag.graph.llm-extract=false` 默认关闭）：只对词表实体命中 <2 的切片做轻量增强，`evidence` 必须是正文子串，否则丢弃；失败按切片吞掉。
5. `CareKnowledgeService.lexiconSnapshot()`：抽取、实体链接、查询规划共用同一份词表，避免版本漂移。

## 六、图谱检索（`GraphRetriever`）

```java
Result search(String question, int topN);          // 使用配置的默认跳数
Result search(String question, int topN, int hops);
record Result(List<Seed> seeds, List<ScoredChunk> chunks,
              List<Relation> relations, List<Path> paths) {
    boolean empty();
    double pathCompleteness();                     // 完整证据路径 / 全部路径
    String expandedQuery(String original);         // 种子别名 + related 的改写建议
}
record ScoredChunk(KnowledgeChunk chunk, double score, int seedCount,
                   List<Path> paths, List<String> matchedEntities) {}
record Path(List<String> seeds, List<Step> steps, double score, boolean complete) {}
record Step(String from, String relation, String to, Evidence evidence) {}
record Evidence(String chunkKey, String chunkTitle, String snippet, String source,
                String issuer, String reviewedAt, String evidenceLevel,
                int offsetStart, int offsetEnd) {}
```

- 实体链接：问题归一化后按节点 name/aliases 最长匹配，最多 8 个种子；无命中返回空，不产生噪声。
- 多跳：BFS 最大 2 跳（可配）、单次最多 48 节点、64 条路径、每切片最多 3 条路径；逐跳衰减 0.7，低于 0.05 不再扩展。
- 多概念：同一 chunk 被多个种子到达时按 `seedCount` 加分（每个额外种子 +0.2）。
- 每个返回切片至少有一条「种子 → 切片、每一步带 chunkKey+snippet」的完整路径；路径不完整不会被当成证据（构造保证，测试验证）。

## 七、模型自主检索与召回校验

### 7.1 `RagQueryPlanner`

- 模型可用且 `care.rag.agentic.llm-plan=true` 时，一次轻量模型调用（温度 0，严格 JSON：`retrieve / reason / queries≤3 / entities`）。
- 解析失败或超时回退规则：寒暄致谢类 → SKIP；命中知识词或长度 ≥4 → RETRIEVE；模型判 SKIP 但命中词表关键词或医疗实体时覆盖为 RETRIEVE 并记录原因。
- 检索词去重、单条 ≤60 字、最多 3 条，第一条永远是用户原话。
- `disabled()` 供兼容构造器与开关关闭使用。

### 7.2 `RagRetrievalValidator`

- 相关性：top1 精确命中、语义分达标或存在图谱路径；
- 完整性：命中正文非空、图谱种子覆盖率、多概念问题要求 ≥2 个种子同时到达同一切片；
- 可用性：非全部过期、有来源、正文 ≥30 字；
- 决策：命中且通过 → ACCEPT；为空且有改写候选 → REWRITE；否则 INSUFFICIENT；
- 可选模型复核（`llm-validate=true`）只在边界区间调用一次，不推翻高置信 ACCEPT；
- `disabled()` 永远 ACCEPT。

### 7.3 检索循环（`RagAnswerService`）

1. 空问题直接返回未收录（行为不变）。
2. 规划 SKIP → 返回引导语（`tier=chat`），不检索、不调生成模型，记 trace。
3. 第 1 次检索沿用「关键词 + 向量 + 融合」，图谱作为补充：已在命中列表中的切片只附加 `entities`/`paths`/`graphScore`/`graphSeedCount` 与首条证据 `snippet`，不改动原有排序；图谱独有切片在多概念（`seedCount≥2`）且无标题精确命中时置顶，否则插到第 2 位；列表已满且 `seedCount<2` 时不插入，最终仍按 `topN` 截断。
4. 校验 REWRITE 且 attempt < 上限（默认 2）时用改写词重试一次；改写词归一化后与原词相同、或命中标题集合未变 → 标记 `duplicateAvoided` 并停止。
5. 仍为空或 INSUFFICIENT → 返回未收录答复，记录 action / attempt / 原因。
6. 生成上下文新增不超过 400 字的「图谱关联」块（只列路径与条目标题）；`AgentPrompt` 增加第 7 条约束：关联链路只用于组织资料，不得据此推断资料之外的新结论。
7. 引用增加 `chunkKey`，图谱命中追加 `snippet`；指标记录 `sourced`（可溯源）。

### 7.4 `RagTraceStore` 与 `RagMetrics`

- `RagTraceStore`：`record(Trace)` 写 `rag_retrieval_trace`，失败仅告警一次；`recent(limit)` 供管理端；`noop()` 供测试与兼容构造。
- `RagMetrics` 新增 `recordRetrieval(decision, attempts, graphUsed, paths, completePaths)`、`record(..., sourced, ...)` 与 `recordInvalidAttempt()`；快照新增 `retrievalCalls / skipRate / rewriteRate / insufficientRate / invalidRetrievalRate / avgAttempts / graphHitRate / chainCompleteRate / sourceTraceRate`。

## 八、接口变更

### 8.1 `POST /api/knowledge/ask`（响应只增字段）

新增 `entities`、`relations`、`paths`、`retrieval`；`tier` 新增 `chat`（寒暄跳过检索），`precise / related / unknown` 语义不变。

```json
{
  "answer": "……",
  "tier": "related",
  "citations": [{ "title": "抗凝药出血时怎么办", "source": "《…》", "chunkKey": "抗凝药出血时怎么办" }],
  "chunks": 3,
  "fromLlm": true,
  "grounded": true,
  "latencyMs": 812,
  "entities": ["华法林", "阿司匹林"],
  "relations": [{ "from": "entity:华法林", "relation": "MENTIONS", "to": "chunk:抗凝药出血时怎么办", "weight": 1.0, "chunkKey": "抗凝药出血时怎么办", "snippet": "……" }],
  "paths": [{ "seeds": ["华法林"], "score": 0.7, "complete": true, "steps": ["……"] }],
  "retrieval": {
    "decision": "RETRIEVE",
    "reason": "",
    "source": "llm",
    "attempts": 1,
    "queries": ["华法林牙龈出血怎么办"],
    "validation": { "action": "ACCEPT", "relevance": 0.9, "completeness": 0.8, "usability": 1.0 },
    "graphUsed": true,
    "duplicateAvoided": false,
    "traceId": "b1f0…"
  }
}
```

### 8.2 管理端图谱接口（`KnowledgeGraphAdminController`）

| 方法 | 路径 | 语义 |
| --- | --- | --- |
| GET | `/api/admin/knowledge/graph/stats` | 节点/边数量、关系分布、词表/抽取器版本、文档哈希、ready、构建时间 |
| POST | `/api/admin/knowledge/graph/rebuild` | 增量重建，返回 nodes/edges/reusedChunks/extractedChunks/elapsedMs |
| GET | `/api/admin/knowledge/graph/query?q=华法林出血&hops=2&limit=4` | 实体种子、关联边、完整路径与证据、链路完整性、改写建议 |
| GET | `/api/admin/knowledge/graph/chunks?q=…` | 图谱命中的条目与路径（验收展示） |

### 8.3 RAG 运维接口（`KnowledgeRagController`）

| 方法 | 路径 | 变化 |
| --- | --- | --- |
| GET | `/api/admin/knowledge/rag/stats` | 响应增加 `graph`（图自检），`metrics` 增加检索决策指标 |
| POST | `/api/admin/knowledge/rag/rebuild` | 不变（向量索引重建） |
| GET | `/api/admin/knowledge/rag/traces?limit=20` | 新增：近期检索决策轨迹 |

### 8.4 智能体 `knowledge.search`

- 先关键词检索，再图谱检索并合并（最多 3 条）；`data` 增加 `entities / relations / paths / retrieval`。
- 命中为空时用 `GraphRetriever.expandedQuery()` 做一次确定性改写重试（不额外调模型）。
- 有图谱时 summary 末尾追加一行「关联：A—B—《条目标题》」；无图谱行为与升级前一致。

## 九、数据流

```
POST /api/knowledge/ask
  → RagQueryPlanner.plan            SKIP → 引导语（tier=chat，记 trace）
  → CareKnowledgeService.search     关键词/标签/词表加权
  → KnowledgeVectorStore.search     向量召回（未就绪自动跳过）
  → RagAnswerService.fuse           向量优先 + 关键词补齐 + 图谱补充
  → GraphRetriever.search           实体链接 → 多跳 → 带证据路径
  → RagRetrievalValidator.evaluate  ACCEPT / REWRITE（重试一次）/ INSUFFICIENT
  → generate                       编号切片 + ≤400 字「图谱关联」块
  → AgentReasoningVerifier          不新增事实的复核
  → appendCitations                 title + source + chunkKey（图谱命中带 snippet）
  → RagMetrics / RagTraceStore      决策、尝试次数、路径完整性、可溯源率、耗时
```

图谱构建数据流：`CareKnowledgeService.library()` → `planReuse`（复用/重抽/删除）→ `extract`（实体/属性/共现/同主题）→ `replaceNodes` + `deleteEdgesOf` + `insertEdges` → `load()` → 内存图；三元组（文档哈希、抽取器版本、词表版本）均未变时跳过。

## 十、兼容与降级

| 场景 | 行为 |
| --- | --- |
| `CARE_RAG_GRAPH_ENABLED=false` / 图未构建 / 迁移缺失 | 图谱检索返回空，向量+关键词链路与升级前一致 |
| `CARE_RAG_AGENTIC_ENABLED=false` | planner/validator 使用 disabled 实现，不判跳过、不改写 |
| 模型不可用 | planner 规则兜底、validator 纯规则、生成退回原文模板 |
| trace 表不可用 | 静默跳过落库（仅告警一次），响应仍带决策与 traceId |
| 旧客户端 | 响应字段只增不改；`tier` 旧值语义不变 |
| 回滚 | 删除新增类/配置即可；V48 仅新增表，保留不影响旧版本 |
| 既有测试与降级入口 | `RagAnswerService` 保留 5 参构造（planner/validator/graph/trace 全部 disabled）与 6 参媒体构造；生产始终走 10 参 `@Autowired` 构造 |

新增配置（`application.yml` → `care.rag`）：

```yaml
care:
  rag:
    top-n: ${CARE_RAG_TOP_N:4}
    graph:
      enabled: ${CARE_RAG_GRAPH_ENABLED:true}
      auto-build: ${CARE_RAG_GRAPH_AUTO_BUILD:true}
      max-hops: ${CARE_RAG_GRAPH_MAX_HOPS:2}
      max-nodes: ${CARE_RAG_GRAPH_MAX_NODES:48}
      llm-extract: ${CARE_RAG_GRAPH_LLM_EXTRACT:false}
    agentic:
      enabled: ${CARE_RAG_AGENTIC_ENABLED:true}
      max-attempts: ${CARE_RAG_AGENTIC_MAX_ATTEMPTS:2}
      llm-plan: ${CARE_RAG_AGENTIC_LLM_PLAN:true}
      llm-validate: ${CARE_RAG_AGENTIC_LLM_VALIDATE:true}
      trace-persist: ${CARE_RAG_TRACE_PERSIST:true}
```

## 十一、实施步骤（均已完成）

1. V48 迁移；图模型、抽取器、图存储；`CareKnowledgeService.lexiconSnapshot()`。
2. `GraphRetriever`：实体链接、多跳、路径与证据。
3. `RagQueryPlanner` / `RagRetrievalValidator` / `RagTraceStore` / `RagPrompt`；`RagMetrics` 扩展。
4. `RagAnswerService` 检索循环与 `RagAnswer` 字段；保留兼容构造器。
5. 管理端图接口与 trace 接口；`stats` 增加 `graph`。
6. `AgentToolRegistry.knowledge()` 接入图谱与一次确定性改写。
7. 新增/更新测试并跑定向与全量测试，记录指标（见下）。
8. 本文档与 `docs/api.md` 更新。

## 十二、测试清单与结果

| 文件 | 覆盖点 | 结果 |
| --- | --- | --- |
| `service/knowledge/graph/KnowledgeGraphExtractorTest` | 实体/概念/属性/关系抽取；offset 与 snippet 可定位；`INTERACTS_WITH` 线索；边键唯一；增量分组；空输入 | 9/9 通过 |
| `service/knowledge/graph/GraphRetrieverTest` | 单跳、两跳、多概念加分、无种子返回空、路径证据可定位、`expandedQuery`、未就绪/关闭 | 7/7 通过 |
| `service/knowledge/graph/KnowledgeGraphStoreTest` | 未变跳过重建、变更只重抽、删除清边、库表异常降级、空库清空、stats、开关关闭 | 7/7 通过 |
| `service/rag/RagQueryPlannerTest` | 模型 JSON 正常/畸形/异常回退；寒暄 SKIP；医疗实体覆盖；改写去重与上限 | 9/9 通过 |
| `service/rag/RagRetrievalValidatorTest` | ACCEPT/REWRITE/INSUFFICIENT；边界才调模型；高置信不推翻；关闭降级 | 7/7 通过 |
| `service/rag/RagAnswerGraphTest` | SKIP 不检索不生成；图谱证据入响应与上下文；改写只重试一次；trace 落库；异常降级 | 6/6 通过 |
| `service/rag/GraphRagQualityTest` | 真实 202 条：命中率、链路完整性、可溯源率、无效检索率、构建/检索延迟 | 6/6 通过 |
| `controller/KnowledgeGraphAdminControllerTest` | stats/rebuild/query/chunks 入参与返回 | 5/5 通过 |
| `controller/KnowledgeRagControllerTest`（更新） | `RagAnswer` 新字段、trace 接口 | 5/5 通过 |
| `migration/FlywayMigrationTest`（更新） | 校验三张新表存在 | 随全量执行 |

运行命令：

```powershell
mvn -f e:\ICT\Medical\pom.xml -q "-Dtest=KnowledgeGraphExtractorTest,GraphRetrieverTest,KnowledgeGraphStoreTest,RagQueryPlannerTest,RagRetrievalValidatorTest,RagAnswerGraphTest,GraphRagQualityTest,KnowledgeGraphAdminControllerTest,KnowledgeRagControllerTest" "-Dmaven.compiler.useIncrementalCompilation=false" test
mvn -f e:\ICT\Medical\pom.xml -q "-Dmaven.compiler.useIncrementalCompilation=false" test
```

> PowerShell 下 `-D` 参数必须整体加引号，否则带点的属性名会被拆成生命周期阶段而报错；
> 工作区并行改动较多时增量编译会损坏 `target` 产物（类缺失、Unable to create test class），加 `-Dmaven.compiler.useIncrementalCompilation=false` 或先 `mvn clean` 可避免。

- 定向：9 个测试类 61 项全部通过（含 `KnowledgeRagControllerTest`）。
- 全量：`Tests run: 1318, Failures: 1, Errors: 0, Skipped: 2`。唯一失败为 `AuthPathExclusionTest.publicPathsAreActionScoped`（`/api/auth/elder/demo-login` 不在「/login、/register」白名单内），该接口与放行清单属于工作区既有的演示登录改动，与 GraphRAG 无关，未在本次改动。
- 收尾复测：工作区存在并行开发（多模态、PDR 子块），交付前在最新工作树上重跑定向与全量各一次，结果与上表一致；全量总数随并行模块增长（1295 → 1318），失败面未扩大。

## 十三、实测指标（GraphRagQualityTest，真实 202 条）

| 指标 | 口径 | 目标 | 实测 |
| --- | --- | --- | --- |
| 复杂问题命中率@3 | 10 条多概念/多跳标注问题 Top3 命中比例 | ≥ 0.8 | **0.90（9/10）** |
| 关联链路完整性 | 返回路径中「每步 snippet 可在原文定位」的比例 | = 1.0 | **1.0（核对 150 条路径，全部可定位）** |
| 答案可溯源率 | 有答案请求中，引用全部带 `chunkKey` 的比例 | ≥ 0.95 | **1.00（10/10）** |
| 无效检索率 | （正样本无命中 + 负样本有命中）/ 总检索次数 | ≤ 0.2 | **0.00（0/13）** |
| 图构建耗时 | 202 条全量抽取 + 内存图装配 | < 2s | **30~41ms（多次复测）** |
| 图检索延迟 | 10 条问题 × 3 轮，P95 | < 50ms | **2~3ms** |
| 图规模 | 上述语料抽取结果 | — | **802 节点 / 1713 边** |

未命中的 1 条金标问题为「二甲双胍要不要查肾功能」的排序问题（`二甲双胍` 单词种子可到《二甲双胍与肾功能和造影剂》，但被更泛化的条目挤出 Top3），已在测试输出中保留明细，后续可通过调整图谱插入位次或多概念加分优化，未降低阈值。

## 十四、变更文件清单

新增：

- `src/main/resources/db/migration/V48__knowledge_graph_rag_trace.sql`
- `src/main/java/com/example/ylysh/service/knowledge/graph/`：`KnowledgeGraphNode`、`KnowledgeGraphEdge`、`KnowledgeGraph`、`KnowledgeGraphExtractor`、`KnowledgeGraphStore`、`GraphRetriever`、`LlmGraphEnricher`
- `src/main/java/com/example/ylysh/service/rag/`：`RagQueryPlanner`、`RagRetrievalValidator`、`RagTraceStore`、`RagPrompt`
- `src/main/java/com/example/ylysh/controller/KnowledgeGraphAdminController.java`
- 测试：`KnowledgeGraphExtractorTest`、`GraphRetrieverTest`、`KnowledgeGraphStoreTest`、`RagQueryPlannerTest`、`RagRetrievalValidatorTest`、`RagAnswerGraphTest`、`GraphRagQualityTest`、`KnowledgeGraphAdminControllerTest`

修改：

- `CareKnowledgeService`：新增 `lexiconSnapshot()`，供抽取/链接/规划共用词表
- `RagAnswerService`：检索循环（规划→检索→图谱补充→校验/改写→生成）、`RagAnswer` 新增 `entities/relations/paths/retrieval`、引用带 `chunkKey`
- `RagMetrics`：检索决策与链路指标
- `KnowledgeRagController`：ask 响应新字段、`stats.graph`、`/traces`
- `AgentToolRegistry`：`knowledge.search` 接入图谱与一次确定性改写
- `AgentPrompt`：新增「图谱关联只用于组织资料」约束
- `application.yml`：`care.rag.graph.*`、`care.rag.agentic.*`
- `KnowledgeRagControllerTest`、`FlywayMigrationTest`：同步新字段与新表

## 十五、残余风险与后续项

1. **词表覆盖有限**：图谱边仅来自词表实体/概念、标签与原文线索；词表外的新主题只能靠 `topic` 节点覆盖，已预留 `LlmGraphEnricher`（默认关闭）作为补充手段。
2. **命中率的排序敏感**：复杂问题命中率受融合顺序影响；本次 0.90 达标，但单条排序仍有优化空间（见第十三节未命中明细）。
3. **trace 保留策略**：`rag_retrieval_trace` 随请求增长，本期不做自动清理，建议纳入运维定时归档。
4. **多模态与本功能并行**：工作区存在并行开发的多模态检索（`MediaVectorStore`），RagAnswerService 媒体召回追加在文本与图谱之后，不占文本 `topN`；全量测试中多模态用例已通过，未发现相互影响。
5. **医疗安全边界不变**：无命中仍拒答、不新增剂量建议、图谱链路只用于组织资料。

## 十六、文档联动说明

- 本报告对应计划第十节产物，`docs/api.md` 已新增 4.8 节「GraphRAG 知识问答与图谱运维」：`/api/knowledge/ask` 响应字段、`retrieval` 决策语义、`/api/admin/knowledge/rag/**` 与 `/api/admin/knowledge/graph/**` 全部接口及降级矩阵。
- `E:\ICT\docs\现有AI能力清单_V1.0.md` 作为评估快照**未修改**；其中 §4「知识问答/RAG」的能力描述与指标已由本次升级更新，引用时以本报告第十三节为准。
