# SAG2 检索方案设计 V1.0（知识库检索 + 数据库检索）

| 项 | 内容 |
| --- | --- |
| 文档版本 | V1.0 |
| 编制日期 | 2026-12-12 |
| 适用仓库 | `e:\ICT\Medical`（Vue 3 + Vite 6 前端，Spring Boot 3.3.5 + Java 17 后端） |
| 方案定位 | 用 SAG2（Embedding-Free Multi-Hop Retrieval with BM25 and Decision Models）改造**知识库检索**与**数据库检索**两条链路 |
| 分层口径 | 沿用仓库五层：接入 / 网关 / 业务逻辑 / 数据处理 / 基础设施（见 [五层架构代码示例_V1.0.md](五层架构代码示例_V1.0.md)） |
| 关联文档 | [rag-optimization-plan.md](../testing/rag-optimization-plan.md)、[rag-p2.0-n2-execution-plan.md](../testing/rag-p2.0-n2-execution-plan.md)、[rag-kms-db-implementation-report-2026-12-05.md](../rag-kms-db-implementation-report-2026-12-05.md) |

---

## 1. 目标与范围

### 1.1 目标

1. **知识库检索**：去掉离线 Embedding 建库依赖，改为「SQLite BM25 词法索引 + 查询时多跳判定」，降低建库成本、提升多跳问答能力。
2. **数据库检索**：把「表结构 / 字段口径 / 指标定义 / 样例数据 / 已验证 SQL 模板」纳入同一套 BM25 索引，实现「检索元数据证据 → 生成受约束 SQL → 只读执行 → 结果回证」的数据库问答链路。
3. **平滑替换**：不删除现有向量通道，SAG2 作为可配置检索通道接入 `RagAnswerService`，支持灰度、对照与回退。

### 1.2 范围

| 在范围内 | 不在范围内 |
| --- | --- |
| 知识库段落 BM25 索引与增量更新 | 前端页面改造（前端仅调用既有接口） |
| 查询时 JEV 证据判定与动态扩词、多跳迭代 | 大模型训练 / 微调 |
| 数据库元数据目录构建与索引 | 生产数据库写操作、DDL 变更 |
| 受约束 SQL 生成、校验与只读执行 | 取代既有业务 Service 取数工具 |
| 评测集、指标与灰度开关 | 多模态（图片 / 音频）检索 |

### 1.3 术语对齐

| 术语 | 定义 |
| --- | --- |
| SAG2 | Embedding-Free Multi-Hop Retrieval with BM25 and Decision Models；无向量嵌入、无离线大模型建库 |
| BM25 | 词法排序函数，SQLite FTS5 内置 `bm25()` |
| JEV | Judge-Evidence，查询时轻量判定模型，判断候选段落是否为有效证据并抽取扩展词 |
| 跳（hop） | 一轮「检索 → 判定 → 扩词」为一个跳 |
| 元数据段落 | 数据库表 / 字段 / 指标 / 样例 / SQL 模板的结构化检索单元 |

---

## 2. 现状与差距

### 2.1 现有知识库检索链路

```
KnowledgeRagController
  → RagAnswerService（规划 → 检索 → 校验 → 上下文 → 生成 → 溯源）
      ├─ RagQueryPlanner（SINGLE_FACT / COMPARE / MULTI_HOP + Multi-Query）
      ├─ KnowledgeVectorStore（向量召回，父子块 PDR，MySQL 表 knowledge_chunk_vector）
      ├─ BM25 通道（care.rag.bm25，weight 0.4）
      ├─ RagFusion（RRF 融合）
      ├─ RagHydeGenerator（低召回补路）
      ├─ RagRetrievalValidator（ACCEPT / REWRITE / INSUFFICIENT）
      └─ RagTraceStore / RagMetrics
```

- 知识源：`docs/knowledge/*.md`（17 份）+ 运行时 `src/main/resources/knowledge/care-knowledge.md`、`knowledge-index.json`、`knowledge-lexicon.json`。
- Embedding 走 OpenAI 兼容 `/embeddings`，向量落 **MySQL** `knowledge_chunk_vector.vector_json`。
- 配置：`application.yml` L250-322 `care.rag.*`（top-n=4、pdr、multi-query、bm25、hyde、refusal、graph、agentic）。

### 2.2 现有数据库检索

- 未发现 Text2SQL / 表结构检索代码；智能体通过既有 Service / Mapper 取数。
- 数据库为 MySQL `ylysh_db`，MyBatis-Plus 访问，具备 `docs/security/db-least-privilege.md` 的只读账号基础。

### 2.3 差距结论

| 能力 | SAG2 要求 | 现状 | 差距 |
| --- | --- | --- | --- |
| 离线建库 | 纯 BM25、秒级、可增量 | 向量 + 离线 Embedding | 需新增 SQLite BM25 索引与增量任务 |
| 多跳检索 | 查询时扩词迭代 | 有 Planner / Graph 多跳框架，无「判定→扩词」闭环 | 需新增 JEV 判定与扩词循环 |
| 数据库检索 | 元数据证据检索 + 受约束取数 | 无 | 需新建元数据目录、SQL 生成与只读执行护栏 |
| 复用基础 | —— | 已有 BM25 通道、词表、Planner、Trace、E2E 脚本 | 可直接复用，避免重复建设 |

---

## 3. 总体架构（五层映射）

| 层 | SAG2 相关组件 | 落点 |
| --- | --- | --- |
| 接入层 | `KnowledgeRagController` 新增 `channel=sag2` 入参；数据库问答接口 | `controller/`、`ylysh-web/src/api/` |
| 网关层 | 身份校验、限流、TraceId 透传 | `config/`（AuthInterceptor / 限流 / CORS） |
| 业务逻辑层 | `Sag2AnswerService`（编排）、`Sag2RetrievalOrchestrator`（多跳）、`JevJudge`、`QueryExpander`、`SqlPlanService` | `service/rag/sag2/`、`service/knowledge/` |
| 数据处理层 | `Sag2IndexBuilder`、`Sag2ChunkRepository`、`DbSchemaCatalogBuilder`、`SqlGuard`、`ReadOnlyQueryExecutor` | `service/knowledge/`、`mapper/` |
| 基础设施层 | SQLite 索引文件、配置、只读数据源、评测脚本 | `application.yml`、`src/main/resources/sag2/`、`scripts/rag/` |

**核心原则**：检索通道与编排解耦——`Sag2RetrievalOrchestrator` 只依赖 `RetrievalChannel` 接口，知识库通道与数据库通道可独立灰度。

---

## 4. 知识库检索设计

### 4.1 离线建库（极轻量）

**输入**：`docs/knowledge/*.md` + `care-knowledge.md` + `knowledge-index.json` + `knowledge-lexicon.json`。

**分块**：复用现有 PDR 父子块策略（`split-threshold=260`），保持与向量通道一致的对齐口径，便于 A/B 对照。

**索引**：SQLite FTS5 虚表，原生 `bm25()`，无需 Embedding、无需 GPU。

```sql
CREATE TABLE IF NOT EXISTS sag2_chunk (
  chunk_id   TEXT PRIMARY KEY,
  source_type TEXT NOT NULL,        -- knowledge / schema / column / metric / sample / sql_template
  source_id  TEXT NOT NULL,
  title      TEXT,
  content    TEXT NOT NULL,
  doc_path   TEXT,
  token_count INTEGER,
  version    INTEGER NOT NULL DEFAULT 1,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_sag2_chunk_source ON sag2_chunk(source_type, source_id);

CREATE VIRTUAL TABLE IF NOT EXISTS sag2_fts USING fts5(
  chunk_id UNINDEXED,
  title,
  content,
  tokenize='trigram'      -- 中文按 trigram 切分；见 §9 风险 R1
);
```

**增量更新**：以 `(doc_path, content_hash)` 为幂等键，新增/变更段落只重建对应行与 FTS 行；不重算全库。提供：

```
Sag2IndexBuilder.rebuildAll()      // 全量，仅首次或修复用
Sag2IndexBuilder.upsert(docPath)  // 增量
Sag2IndexBuilder.remove(docPath)  // 删除
```

**触发时机**：应用启动后异步增量校验 + 知识库 CI（`docs/prompts/07-knowledge-versioning-ci-gate.md`）触发重建。

### 4.2 在线多跳检索流程

```
用户问题
  │
  ├─ 0. 规划：RagQueryPlanner.classifyIntent（复用）
  │
  ├─ 1. 第 0 轮粗召回：BM25 关键词检索 → top-N 候选（N=20）
  │
  ├─ 2. JEV 判定：对每个候选输出 {isEvidence, reason, keywords[]}
  │        └─ 过滤 isEvidence=false
  │
  ├─ 3. 扩词：合并有效证据的 keywords + 词表（KnowledgeLexicon）命中词
  │
  ├─ 4. 迭代：若未达停止条件，带扩展词进入下一轮 BM25（去重 + 轮次衰减）
  │
  ├─ 5. 停止条件（任一命中）：
  │     · 有效证据覆盖度 ≥ threshold（默认 0.6）
  │     · 达到 maxRounds（默认 3）
  │     · 本轮新增有效证据数 = 0
  │
  └─ 6. 排序：score = bm25_score×w1 + jev_score×w2 + lexicon_hit×w3 + round_decay×w4
           → top-K（默认 4）交给 RagAnswerService 既有「校验 → 上下文 → 生成 → 溯源」
```

**JEV 判定模型**：复用 `agent.llm.light-model`（轻量、低成本），结构化输出：

```json
{ "isEvidence": true, "confidence": 0.86, "keywords": ["低血糖", "进食"], "reason": "包含处置步骤" }
```

判定失败（超时 / 解析失败）时降级为「全部保留 + 词法排序」，并在 Trace 中标记 `jev_degraded=true`。

**与既有链路集成**：

- `RagAnswerService` 增加 `channel` 分支：`vector`（现状）/ `sag2` / `auto`（按配置与灰度选择）。
- 复用 `RagQueryPlanner`、`RagRetrievalValidator`、`RagTraceStore`、`RagMetrics`；融合阶段对 SAG2 结果可跳过 RRF（已是单一 BM25 多跳通道），但保留与向量通道的对照模式。

### 4.3 知识库检索接口契约

```java
public interface Sag2KnowledgeChannel {
    Sag2SearchResult search(Sag2Query query);
}

public record Sag2Query(
    String question,
    String intent,          // 来自 RagQueryPlanner
    int topN,               // 粗召回 N
    int maxRounds,
    double coverageThreshold,
    Map<String, Object> traceContext
) {}

public record Sag2SearchResult(
    List<Sag2Evidence> evidences,
    List<String> expandedKeywords,
    int rounds,
    boolean jevDegraded,
    double latencyMs
) {}
```

REST：`POST /api/rag/knowledge/answer` 增加可选 `channel`（默认 `auto`），响应体新增 `channel`、`rounds`、`evidences` 摘要（不影响既有字段）。

---

## 5. 数据库检索设计

### 5.1 总体流程

```
自然语言数据问题
  → 元数据多跳检索（同一套 BM25/JEV）
     表 → 字段 → 指标口径 → 样例 → SQL 模板
  → 证据组装（表/字段/口径/模板）
  → SQL 生成（受约束：表白名单、只读、禁 DML、行数上限）
  → SQL 校验（SqlGuard：语法、表/字段存在性、只读、代价预估）
  → 只读执行（ReadOnlyQueryExecutor，独立只读账号 + 超时 + 行数上限）
  → 结果回证（证据 + SQL + 结果摘要）
```

### 5.2 元数据目录（DbSchemaCatalogBuilder）

只读采集 `information_schema`，生成五类段落：

| 段落类型 | 内容 | 来源 |
| --- | --- | --- |
| `schema` | 表名、表注释、字段清单、主外键、索引 | `information_schema.TABLES/COLUMNS` |
| `column` | 字段名、类型、注释、枚举值、脱敏样例 | `COLUMNS` + 小样本 `SELECT DISTINCT` |
| `metric` | 指标名、口径定义、计算公式、适用表 | `docs/medication`、`care-knowledge.md`、`docs/eda-场景与边界.md` |
| `sample` | 脱敏样例行（每表 ≤ 5 行，敏感字段遮蔽） | 只读采样 |
| `sql_template` | 已验证 SQL 模板、参数位、适用问题类型 | 既有报表/评测脚本沉淀 |

敏感字段按 `docs/security/db-least-privilege.md` 与数据分级遮蔽；采样与目录构建均走只读账号。

### 5.3 受约束 SQL 生成与执行

**生成约束**（写进 system prompt 与代码校验）：

1. 仅允许 `SELECT`，禁止 `INSERT/UPDATE/DELETE/DDL/USE/SET`。
2. 仅允许元数据目录中登记的白名单表（配置 `care.sag2.db.allowed-tables`，缺省为空＝关闭数据库检索）。
3. 单条 SQL 最大返回行数（默认 200）、超时（默认 5s）。
4. 禁止 `SELECT *`，显式列名；聚合问题必须带口径字段。
5. 多跳场景优先复用 `sql_template`，参数化填充。

**SqlGuard 校验**：正则 + JSqlParser 语法解析 + 表/字段存在性校验 + `EXPLAIN` 代价粗判；任一失败即拒绝执行并回退为「仅返回元数据证据 + 建议 SQL」。

**执行**：`ReadOnlyQueryExecutor` 使用独立只读数据源（`spring.datasource.readonly.*`），连接池小、超时短；结果写入 `RagTraceStore` 留痕。

### 5.4 数据库检索接口契约

```java
public record DbQueryRequest(String question, boolean allowSqlExecution) {}

public record DbQueryResult(
    List<Sag2Evidence> evidences,
    String generatedSql,
    SqlGuardDecision guardDecision,
    List<Map<String, Object>> rows,
    String refusalReason,
    double latencyMs
) {}
```

REST：`POST /api/rag/database/answer`（需鉴权；默认 `allowSqlExecution=false`，仅返回证据与建议 SQL）。

---

## 6. 存储与数据模型

| 对象 | 位置 | 说明 |
| --- | --- | --- |
| 索引库 | `src/main/resources/sag2/sag2.db`（可配置 `care.sag2.index-path`） | SQLite，FTS5；生产可用独立文件挂载 |
| 元数据目录快照 | `sag2_chunk` 中 `source_type in (schema,column,metric,sample,sql_template)` | 与知识段落同库，统一检索 |
| 目录版本 | `sag2_catalog_meta(key,value)` | 记录采集时间、表数量、schema 版本 |
| 评测集 | `scripts/rag/cases/sag2_cases.jsonl` | 知识库多跳 + 数据库问答用例 |
| 留痕 | 复用 `RagTraceStore` | 记录 channel、rounds、SQL、耗时、降级标记 |

---

## 7. 配置项（care.sag2.*）

```yaml
care:
  sag2:
    enabled: false                 # 总开关，默认关闭，灰度开启
    channel: auto                  # auto / sag2 / vector
    index-path: ${user.dir}/src/main/resources/sag2/sag2.db
    top-n: 20                      # 第 0 轮粗召回
    max-rounds: 3                  # 最大跳数
    coverage-threshold: 0.6        # 覆盖度停止阈值
    top-k: 4                       # 最终交给生成的证据数
    jev:
      model: ${agent.llm.light-model}
      timeout-ms: 1500
      degrade-on-failure: true
    rank:
      bm25-weight: 1.0
      jev-weight: 0.6
      lexicon-weight: 0.3
      round-decay: 0.8
    db:
      enabled: false               # 数据库检索开关
      allowed-tables: []           # 表白名单，空＝仅元数据问答
      max-rows: 200
      query-timeout-ms: 5000
      sample-rows-per-table: 5
      sql-execution: false         # 是否允许真实执行
```

灰度：`care.sag2.channel=auto` + 按用户/租户百分比（复用现有 `care.rag.hyde.gray` 同款配置风格）。

---

## 8. 指标与验证

### 8.1 离线评测（新增，不改现有）

- 新增 `scripts/rag/sag2_offline_eval.py`：读取 `sag2_cases.jsonl`，输出：
  - 检索相关性（复用现有口径）、召回命中率、多跳成功率、平均跳数、JEV 精确率/召回率（人工抽检 ≥ 50 条标注）。
- 数据库集：SQL 可执行率、结果正确率（与预置答案比对）、拒绝率。

### 8.2 在线 E2E（扩展现有）

扩展 `scripts/rag/rag_e2e_test.py` 支持 `--channel sag2` 与 `--db-question`，指标含准确率、召回命中率、检索相关性、幻觉率、延迟 p95；退出码沿用 0/1/2。

### 8.3 单测

新增 `src/test/java/com/example/ylysh/service/rag/sag2/`：
- `Sag2IndexBuilderTest`（增量幂等、删除、中文 trigram 检索）
- `Sag2RetrieverTest`（跳数上限、覆盖度停止、去重、降级）
- `JevJudgeTest`（结构化解析、失败降级）
- `SqlGuardTest`（DML 拦截、非白名单表拦截、`SELECT *` 拦截）
- `Sag2AnswerServiceIntegrationTest`（与 RagAnswerService 编排兼容）

### 8.4 验收门槛

| 指标 | 门槛 |
| --- | --- |
| 知识库检索相关性 | ≥ 45%（对齐 rag-optimization-plan 目标），且不低于向量通道基线 |
| 多跳成功率（MULTI_HOP 用例） | ≥ 60% |
| JEV 精确率（抽检） | ≥ 85% |
| 数据库问答 SQL 可执行率 | ≥ 80% |
| 数据库问答结果正确率 | ≥ 75% |
| 非法 SQL 拦截率 | 100%（DML / 非白名单 / 超限） |
| 检索 p95 延迟 | ≤ 800ms（知识库）、≤ 1500ms（数据库，含执行另计） |
| 回归 | 现有 20 个 rag 测试类与既有 E2E 全绿 |

---

## 9. 风险与对策

| 编号 | 风险 | 影响 | 对策 |
| --- | --- | --- | --- |
| R1 | FTS5 trigram 对中文短词召回偏差 | 召回不足 | 索引前用 `KnowledgeLexicon` 做查询侧扩词；对照测试 trigram vs unicode61；必要时引入轻量分词（需评估依赖） |
| R2 | JEV 判定错误放大 | 证据污染 | 判定失败降级、Trace 留痕、人工抽检、阈值可配 |
| R3 | 多跳延迟放大 | 用户体验 | 限制 maxRounds=3、单轮超时、覆盖度早停、结果缓存 |
| R4 | SQL 注入 / 越权 | 数据安全 | 只读账号、表白名单、SqlGuard 双重校验、默认不执行、审计留痕 |
| R5 | 元数据目录与线上 schema 漂移 | 答案错误 | 目录版本号 + 采集时间、变更后自动重建、回答中附 schema 版本 |
| R6 | SQLite 并发写 | 建库冲突 | 单写多读，写操作加进程内锁/文件锁，建库异步执行 |
| R7 | 与既有向量通道口径不一致 | A/B 结论失真 | 分块策略、top-K、评测集完全复用现有口径 |

---

## 10. 分期计划与门禁

| 阶段 | 内容 | 交付物 | 门禁 |
| --- | --- | --- | --- |
| P0 索引基建 | SQLite 索引、`Sag2IndexBuilder`、增量/重建、单测 | 索引库 + 单测 | 现有 rag 回归全绿；索引可增量 |
| P1 知识库多跳 | JEV、扩词、多跳、排序、channel 接入 | `Sag2KnowledgeChannel` | 相关性 ≥ 基线；p95 ≤ 800ms |
| P2 数据库检索 | 元数据目录、SqlGuard、只读执行 | `Sag2DbChannel` | 非法 SQL 拦截率 100%；可执行率 ≥ 80% |
| P3 评测与灰度 | 离线评测、E2E 扩展、灰度开关 | 评测报告 | 全部验收门槛达标 |
| P4 收尾 | 文档、配置说明、清理向量依赖评估 | 交付报告 | 评审通过 |

回退方案：任意阶段可 `care.sag2.enabled=false` 或 `channel=vector`，不影响现有链路。

---

## 11. 依赖与红线

- **新增后端依赖**：SQLite JDBC（`org.xerial:sqlite-jdbc`，仅用于本地索引文件）；SQL 解析可用 JSqlParser。**前端零新增依赖**。
- **不改动**：既有向量通道行为、`RagAnswerService` 既有字段语义、前端页面。
- **不越权**：数据库检索默认只读 + 默认不执行 SQL。
- **不重复建设**：复用 `RagQueryPlanner`、`RagTraceStore`、`RagMetrics`、`KnowledgeLexicon`、现有 BM25 与分块逻辑。

---

## 12. 落地检查清单

- [ ] SQLite 索引库路径与部署方式确认（容器内文件/挂载卷）
- [ ] 中文分词策略（trigram / 词表扩词）对照测试结论
- [ ] JEV 使用 `light-model` 的配额与延迟实测
- [ ] 数据库白名单表与只读账号开通
- [ ] 敏感字段遮蔽规则与数据分级对齐
- [ ] 评测集标注（≥ 50 条 JEV 抽检、≥ 30 条数据库问答）
- [ ] 灰度方案与回退开关演练
