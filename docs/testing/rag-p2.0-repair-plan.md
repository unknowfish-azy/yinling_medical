# P2.0 修复方案（D1 专项修复 + 图增强全量范围）

- 版本：v1.0（2026-12-11）
- 适用范围：`e:\ICT\Medical`（`yinling-medguard`）
- 关联文档：[rag-optimization-plan.md](file:///e:/ICT/Medical/docs/testing/rag-optimization-plan.md)、[rag-p2-graph-enhancement-evaluation.md](file:///e:/ICT/Medical/docs/testing/rag-p2-graph-enhancement-evaluation.md)
- 当前状态：**D1~D9、D14 已完成并通过验收，N1 模型替换已闭环**（[keypath-acceptance](file:///e:/ICT/Medical/docs/testing/rag-p2.0-keypath-acceptance.md)、[n1-model-replacement](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n1-model-replacement.md)）；增强产出率 72.9%，`llm-extract` 待灰度后开启

---

## 一、执行摘要

| 项 | 结果 |
|---|---|
| D1 根因 | `GraphRetriever` 生产构造器缺少 `@Autowired`，Spring 选中 private 无参构造器 → `store=null` → 图谱检索线上恒为空 |
| 修复改动 | 生产构造器补 `@Autowired`（1 处注解 + 注释）；新增 `GraphRetrieverWiringTest` 装配契约回归 |
| 专项验证 | `/api/knowledge/ask` 返回 `graphUsed=true`、`entities=[卒中,前兆]`、`relations=24`、`paths=8` |
| 回归 | 图谱相关 26 个测试全绿；端到端 20/20 通过，相关性 53.58%、幻觉 0%、服务端 P95 105ms |
| 前端 | `/`、`/index.html` 与主 JS 资源均 200；管理端图谱页需管理员凭据，留待预发布阶段补做可视化回归 |
| P2.0 剩余 | 阻断项 D2~D5、工程化 D6~D9/D14、优化项 D10/D11/D13 |

**结论**：D1 已恢复知识图谱在线可用能力；P2.0 其余项按本文第四节分批实施，未完成前不建议打开 `care.rag.graph.llm-extract`。

---

## 二、D1 根因深度分析

### 2.1 现象

- 问答响应 `retrieval.graphUsed=false`，`entities=[]`、`relations=[]`、`paths=[]`。
- 评估库 `rag_retrieval_trace` 近 2 小时 **92 条记录 `seeds_json` 全为空**，含「中风有哪些前兆」这类必然命中词表实体的问题。
- 但 `knowledge_graph_*` 表中 802 节点 / 1713 边齐全，启动日志也打印「知识图谱加载完成」。

### 2.2 根因链

```
GraphRetriever 有两个构造器
├── public GraphRetriever(KnowledgeGraphStore store)   ← 生产用，未标 @Autowired
└── private GraphRetriever()                           ← 关闭态，store=null、enabled=false
        ↓
Spring 判定存在多个构造器且无 @Autowired 标注 → 选择无参构造器实例化
        ↓
@Value("${care.rag.graph.enabled:true}") 把 enabled 注入为 true（覆盖构造器里的 false）
        ↓
store 仍为 null → ready() = enabled && store != null && store.ready() = false
        ↓
search() 首行 return Result.EMPTY → 图谱对 RAG 零贡献
```

运行态证据（一次性探针反射读取）：`store.ready=true`、`retriever.ready=false`、`field store=null`。

### 2.3 为什么既有测试未发现

所有图谱单测（`GraphRetrieverTest`、`GraphRagQualityTest`、`RagAnswerGraphTest`）均手动 `new GraphRetriever(store)` 或 mock，绕过了 Spring 装配；缺失「容器装配契约」这一层测试。

### 2.4 同类缺陷排查结论

全仓按「`disabled()` 关闭态工厂 + 私有无参构造器」模式扫描，命中 3 个类：

| 类 | 生产构造器是否 `@Autowired` | 结论 |
|---|---|---|
| `GraphRetriever` | ❌ 缺失 | **缺陷本体，已修复** |
| `RagQueryPlanner` | ✅ 有 | 安全 |
| `RagRetrievalValidator` | ✅ 有 | 安全 |

其余私有构造器均为纯静态工具类，无 Spring 托管，不涉及注入。

---

## 三、第一阶段实施记录（D1）

### 3.1 改动清单

| 文件 | 改动 | 说明 |
|---|---|---|
| [GraphRetriever.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/knowledge/graph/GraphRetriever.java#L52-L62) | 生产构造器补 `@Autowired`；补 Javadoc 说明为何必须显式标注 | 与 `RagQueryPlanner` / `RagRetrievalValidator` 保持一致 |
| [GraphRetrieverWiringTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/service/knowledge/graph/GraphRetrieverWiringTest.java)（新增） | 最小容器装配断言：`ready()` 为真且能完成实体链接 | 缺陷回归锁 |

### 3.2 防回归测试设计

```java
// 最小容器：不依赖数据库，精准复现 Spring 的构造器选择
context.registerBean(KnowledgeGraphStore.class, () -> store);
context.register(GraphRetriever.class);
context.refresh();

assertTrue(retriever.ready());                       // 若退回无参构造器，此处为 false
assertEquals(List.of("华法林"), result.seedNames()); // 装配正确时实体链接可用
```

### 3.3 专项验证结果

| 验证项 | 命令/入口 | 结果 |
|---|---|---|
| 装配回归 | `mvn -o test -Dtest=GraphRetrieverWiringTest` | 1/1 通过 |
| 图谱单元回归 | `GraphRetrieverTest / KnowledgeGraphStoreTest / RagAnswerGraphTest / KnowledgeGraphAdminControllerTest` | 25/25 通过 |
| 在线图谱检索 | `POST /api/knowledge/ask`「中风有哪些前兆」 | `graphUsed=true`、`entities=[卒中,前兆]`、`relations=24`、`paths=8` |
| 条件查询接口 | `KnowledgeGraphAdminControllerTest`（stats/rebuild/query/chunks） | 5/5 通过（运行时需管理员凭据，见 §8.3） |
| 前端加载 | `GET /`、`/index.html`、`/assets/index-*.js` | 均 200 |
| 端到端回归 | `python scripts/rag/rag_e2e_test.py` | 20/20，相关性 53.58%，幻觉 0%，服务端 P95 105ms |

---

## 四、P2.0 全量修复范围

### 4.1 范围总览（按优先级）

| 阶段 | 编号 | 问题 | 优先级 | 依赖 |
|---|---|---|---|---|
| 一（已完成） | D1 | 构造器注入缺陷 | P0 阻断 | 无 |
| 二 | D2 | 开关不触发重建 | P0 阻断 | D1 |
| 二 | D3 | 仅变更切片增强，首次开启需强制重建 | P0 阻断 | D2 |
| 二 | D4 | 无实体归一化，泛化词入图 | P0 高危 | D1 |
| 二 | D5 | `INTERACTS_WITH` 无线索词兜底 | P0 高危 | 无 |
| 三 | D6 | 串行同步、无超时与预算 | P1 | D2 |
| 三 | D7 | 增强无可观测指标 | P1 | 无 |
| 三 | D8 | `LlmGraphEnricher` 无单测 | P1 | D5 |
| 三 | D9 | 全表替换 + 悬空边静默丢弃 | P1 | D7 |
| 三 | D14 | 关闭开关后 LLM 数据无清理路径 | P1 | D2 |
| 四 | D10 | LLM 节点缺 `weight/category`，排序劣势 | P2 | D4 |
| 四 | D11 | 增强召回被 `topN` 截断 | P2 | D1 |
| 四 | D13 | 图谱同分排序缺细粒度信号 | P2 | 无 |

### 4.2 第二步：阻断项修复指引

#### D2｜开关状态纳入重建判据

- **根因**：`KnowledgeGraphStore.rebuild` 跳过条件仅比较「文档哈希 + `KnowledgeGraphExtractor.VERSION` + 词表版本」，`care.rag.graph.llm-extract` 不在判据内；`enrichIfNeeded` 又只处理 `plan.reextract()`。
- **改动点**：`KnowledgeGraphStore`
  1. 新增常量 `META_LLM_EXTRACT = "graph_llm_extract"` 与字段 `llmExtract`；
  2. `rebuild` 跳过条件追加 `llmExtract == metaBool(META_LLM_EXTRACT)`；
  3. `upsertMeta` 写入当前开关值；`clearAll` 一并清空。
- **验证**：关闭状态建图 → 打开开关 → `POST /api/admin/knowledge/graph/rebuild`，期望 `reused=false`、`extractedChunks>0`。
- **回滚**：删除新增元数据键即可退回旧判据，不涉及表结构。

#### D3｜首次开启的强制重建路径

- **根因**：同上，`enrichIfNeeded` 只遍历 `plan.reextract()`。
- **改动点**：`rebuild` 增加「开关从关到开」的判定，命中时把全部切片视为 `reextract`（或提供 `POST /rebuild?force=true` 显式入口，并在响应 `message` 中标注「因开关切换强制全量重建」）。
- **验证**：开关切换后首次 rebuild 的 `extractedChunks` 应等于切片总数 202。
- **风险前置**：强制全量会触发约 100 次模型调用，必须先完成 D6 的并发与预算，否则禁止开放 `force`。

#### D4｜实体归一化

- **根因**：`LlmGraphEnricher` 按模型返回的 `name` 直接建 `entity:`/`concept:` 节点，`aliases=List.of(name)`；与词表只做精确同名去重。
- **改动点**：新增 `EntityNormalizer`（纯函数，便于单测），按序执行：
  1. **字符归一**：全半角、大小写、首尾空白；
  2. **词表回链**：归一后命中 `aliasToEntity` 则复用词表节点，不新建；
  3. **停用词过滤**：`医生/医嘱/剂量/不适/服药/下次服药/口服药/保健品/注意事项` 等泛化词直接丢弃；
  4. **包含关系**：新名称包含词表实体名（或反之）时，**不自动合并**，写入 `props.needsReview=true` 并计入待人工确认清单（医学领域自动合并代价高）。
- **验证**：抽样 15 条候选，泛化词入图数量应为 0；与词表存在包含关系的新名全部带 `needsReview` 标记。
- **回滚**：归一化是纯写前处理，置 `care.rag.graph.llm-extract=false` 即回到规则抽取。

#### D5｜交互关系线索词兜底

- **根因**：规则抽取要求同句命中 `INTERACTION_CUES` 才升级为 `INTERACTS_WITH`；LLM 关系只要 `evidence` 能在正文定位就按模型声明类型落库。
- **改动点**：`LlmGraphEnricher.enrich` 中，模型声明 `INTERACTS_WITH` 时校验 `evidence` 是否命中 `INTERACTION_CUES`，未命中降级为 `CO_OCCURS` 并在 `props` 记录 `downgraded=true`。
- **验证**：构造「模型声明相互作用但证据句无线索词」的用例，断言落库关系为 `CO_OCCURS`。
- **回滚**：降级为纯布尔开关 `care.rag.graph.llm-strict-relation=true`。

### 4.3 第三步：工程化修复指引

| 编号 | 改动点 | 关键配置 | 验收 |
|---|---|---|---|
| D6 | `enrichIfNeeded` 改并发执行（固定线程池 4~8）、单切片超时 8~10s、全局预算 `max-llm-calls`；`/rebuild` 改异步任务 + `taskId` 查询 | `care.rag.graph.enrich.{concurrency:4,timeout-seconds:10,max-calls:120}` | 全量增强 ≤5 分钟；超时切片数可查；`/rebuild` 立即返回 taskId |
| D7 | 增加计数器：调用数/成功数/丢弃数/降级数/耗时；写入 `stats()` 与指标端点 | — | `graph/stats` 可见 `enrich` 区块 |
| D8 | 新增 `LlmGraphEnricherTest`：JSON 非法、证据不可定位、超上限、异常降级、类型映射、线索词降级 | — | 覆盖率覆盖上述 6 分支，全绿 |
| D9 | 节点替换改为「先写新版本 → 校验边端点完整率 → 再切换」；悬空边比例超阈值（如 1%）时构建失败并保留旧图 | `care.rag.graph.max-dangling-ratio:0.01` | 注入 5% 悬空边时构建回滚且告警 |
| D14 | 新增 `DELETE /api/admin/knowledge/graph/llm`（仅清理 `props.source=llm` 的节点与边）或 rebuild 时自动按开关清理 | — | 关闭开关 + 清理后 `stats.bySource` 无 `llm` |

### 4.4 第四步：优化项（观察后再做）

| 编号 | 方案 | 判据 |
|---|---|---|
| D10 | LLM 实体写入 `weight`（按出现频次或词表同类均值）、`category` 由模型给出或落 `未分类` | 仅在 D4 完成后评估 |
| D11 | 复核 `GraphRetriever` 返回 `topN*2` 与 `fuse` 截断 `topN` 的配额，必要时给图谱独立配额 | 以灰度 A/B 结果决定 |
| D13 | 同分排序增加二级键：`seedCount` → 图分数 → 条目标题与问题的二元组覆盖率 | 「老人跌倒后头痛要紧吗」应命中《跌倒后先看什么》 |

---

## 五、回归测试用例集

### 5.1 核心场景

| ID | 场景 | 输入/操作 | 期望 |
|---|---|---|---|
| C-01 | 装配契约 | `@SpringBootTest` / 最小容器 | `GraphRetriever.ready()=true` |
| C-02 | 在线图谱检索 | `ask("中风有哪些前兆")` | `graphUsed=true`、`entities` 含「卒中」 |
| C-03 | 多概念交叉 | `ask("华法林和阿司匹林一起吃会出血吗")` | `relations>0`，路径含两实体 |
| C-04 | 负样本 | `ask("今天股市会涨吗")` | `graphUsed=false`、拒答、无引用 |
| C-05 | 图谱自检 | `GET /api/admin/knowledge/graph/stats` | `nodes=802`、`byRelation` 完整 |
| C-06 | 条件查询 | `GET /api/admin/knowledge/graph/query?q=…&hops=2&limit=4` | `pathCompleteness=1.0`、每步 `snippet` 可定位 |
| C-07 | 条目查询 | `GET /api/admin/knowledge/graph/chunks?q=…` | 返回标题与路径，不泄漏正文 |
| C-08 | 增量重建 | `POST /rebuild`（文档未变） | `reused=true`，耗时 <50ms |
| C-09 | 开关切换 | 关闭 → 打开 `llm-extract` → `rebuild` | `reused=false`、`extractedChunks>0`（D2/D3 验收） |
| C-10 | 前端加载 | `GET /`、`/index.html`、主 JS | 均 200，控制台无 404 |
| C-11 | 端到端 | `rag_e2e_test.py` | 20/20，相关性 ≥45%，幻觉 ≤5% |

### 5.2 边界场景

| ID | 场景 | 期望 |
|---|---|---|
| E-01 | 模型未配置 | `available()=false`，跳过增强，规则图正常 |
| E-02 | 模型超时 | 单切片按超时降级，不阻断构建，计数 +1 |
| E-03 | 模型返回非 JSON | 丢弃该切片结果，构建继续 |
| E-04 | `evidence` 不在正文 | 该实体/关系被丢弃，不落库 |
| E-05 | 实体名不在正文 | 拒绝入图（D4 增补校验） |
| E-06 | 泛化词（医生/剂量） | 被停用词表拦截（D4） |
| E-07 | 模型声明相互作用无线索词 | 降级为 `CO_OCCURS`（D5） |
| E-08 | 空知识库 rebuild | 清空图谱并返回 `chunks=0`，不报错 |
| E-09 | 图谱表缺失 | 降级为空图，问答不中断 |
| E-10 | 并发 rebuild | 串行化，后到请求等待而非重复执行 |
| E-11 | 悬空边 >1% | 构建失败保留旧图 + 告警（D9） |
| E-12 | 关闭开关后清理 | `source=llm` 节点/边为 0（D14） |

### 5.3 执行命令

```powershell
# 单元与装配回归
mvn -o -B test "-Dtest=GraphRetrieverWiringTest,GraphRetrieverTest,KnowledgeGraphStoreTest,GraphRagQualityTest,RagAnswerGraphTest,KnowledgeGraphAdminControllerTest"

# 全量回归（提交前）
mvn -o -B test

# 端到端（服务已在 18081 启动）
python scripts\rag\rag_e2e_test.py --base-url http://127.0.0.1:18081 --token $env:RAG_TOKEN
```

---

## 六、上线前后验收标准

### 6.1 上线前（预发布环境必须全绿）

| 指标 | 阈值 | 采集方式 |
|---|---|---|
| 装配契约 | `retriever.ready()=true` | 启动日志 + 健康探针 |
| 图谱在线率 | `graphUsed=true` 占比 ≥60%（含实体类问题） | `rag_retrieval_trace.seeds_json` 非空比例 |
| 路径完整性 | `pathCompleteness=1.0` | `graph/query` |
| 悬空边比例 | <1% | 构建报告 |
| 图谱检索 P95 | <50ms | `GraphRagQualityTest` / 指标 |
| 端到端 | 20/20；相关性 ≥45%；幻觉 ≤5%；P95 ≤8000ms | `rag_e2e_test.py` |
| 单测 | 全绿（既有 1 个无关失败除外） | `mvn test` |

### 6.2 上线后（发布窗口内观察）

| 项 | 判据 | 处置 |
|---|---|---|
| 错误率 | 5xx 无新增；图谱异常日志为 0 | 超阈值回滚 |
| 延迟 | 服务端 P95 ≤ 基线 ×1.5 | 超阈值关闭 `llm-extract` |
| 图谱贡献 | 灰度组 `graphUsed` 与命中率高于对照组 | 不达标回退灰度 |
| 数据一致性 | `stats.nodes/edges` 与库表一致 | 不一致触发重建 |

### 6.3 灰度门禁

- 灰度 10%：按 `question.hashCode()%100 < 10` 稳定取模；
- 观察 48 小时：召回命中、上下文匹配、P95、`graphUsed`；
- 达标（召回不降、P95 增幅 ≤20%）后放量 50% → 100%；任一不达标即关闭开关并清理 `source=llm` 数据。

---

## 七、优先级、依赖与风险应对

### 7.1 依赖关系

```
D1（已修复）
 ├── D2 ── D3 ── D6 ── D14
 ├── D4 ── D10
 ├── D5 ── D8
 ├── D7 ── D9
 └── D11 / D13（独立，可并行观察）
```

**关键路径**：D2 → D3 → D6。未完成 D6 前禁止开启强制全量增强（会串行调用约 100 次模型、耗时约 42 分钟）。

### 7.2 风险与前置应对

| 风险 | 触发条件 | 影响 | 前置措施 | 回滚 |
|---|---|---|---|---|
| 增强结果不稳定 | 模型超时/非法 JSON（实测 13.3%） | 图中节点时有时无 | D6 超时隔离 + D7 指标 | 关闭 `llm-extract` |
| 图膨胀与噪声 | D4 未做即开启 | 泛化词成强种子，召回变差 | 必须先完成 D4 | 清理 `source=llm` |
| 医学错误关系 | D5 未做即开启 | 错误的「相互作用」进入回答 | 必须先完成 D5 | 同上 |
| 构建长时间挂起 | 串行 + 无预算 | admin 请求超时、auto-build 占线程 | D6 异步 + 预算 | 重启实例 |
| 数据残留 | 关闭开关 | LLM 节点/边仍参与检索 | D14 清理接口 | 手动重建 |
| 二次注入缺陷 | 新增组件采用「多构造器 + disabled()」 | 静默失效 | 强制新增装配契约测试 | — |

---

## 八、全流程实施指引

### 8.1 本地开发验证

1. 修改后在 IDE 运行目标测试类（§5.3）；
2. `mvn -o -q -B -DskipTests package`；
3. 本地起服：`java -jar target\yinling-medguard-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev,eval --server.port=18081 --agent.llm.enabled=false`；
4. `POST /api/auth/login`（`wang/123456`）取家属 token → `POST /api/knowledge/ask` 核对 `graphUsed`；
5. 跑端到端脚本。

> 注意：jar 被运行中的 Java 进程占用会导致 `repackage` 失败（`Unable to rename ... .jar`）。先停实例再打包：
> `Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -like '*yinling-medguard*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }`

### 8.2 集成测试

- `mvn -o -B test`（全量）：既有 1 个无关失败 `AuthPathExclusionTest.publicPathsAreActionScoped` 不计入；
- 图谱子集必须全绿（含新增装配契约测试）；
- 端到端 `rag_e2e_test.py` 作为门禁，退出码必须为 0。

### 8.3 预发布验证

1. 使用预发布库（非评估库）执行迁移与构建；
2. 用**测试管理员账号**完成管理端可视化回归：知识图谱页加载、`stats` 卡片、`query` 路径展示、`chunks` 列表；
3. 执行 §6.1 全部指标；
4. 记录 `graph_built_at`、`extractVersion`、`llmExtract` 三项元数据，作为发布基线。

> 当前环境仅有家属演示账号，管理员凭据不可得，因此管理端页面未做可视化回归，仅以 `KnowledgeGraphAdminControllerTest`（5 用例）覆盖接口契约。

### 8.4 正式上线

1. 发布前：确认 `care.rag.graph.llm-extract=false`（默认），先只上线 D1 修复；
2. 观察 24 小时：`graphUsed` 比例、P95、错误率；
3. 按 §6.3 灰度开启增强；
4. 每次变更记录 SHA/Tree 哈希，推送时同步所有标签（项目既有约束）。

### 8.5 回滚预案

| 层级 | 操作 | 影响 |
|---|---|---|
| L1 配置回滚 | `care.rag.graph.llm-extract=false` 并重启 | 增强停用，规则图仍可用 |
| L2 数据回滚 | 调 D14 清理接口或重建图谱 | 清除 LLM 节点/边 |
| L3 代码回滚 | 回退至 D1 修复前的镜像 | 图谱恢复为「恒空」状态，问答主链路不受影响 |

---

## 九、交互动作设计参考（基于 `D:\SmartOpsAgent` 智维 agent）

参考实现：`agent/desktop/models.py`（动作契约）、`agent/recovery_contracts/models.py`（回执与判定）、`agent/desktop/policy.py`（策略）、`agent/tools/models.py`（工具模型）。

### 9.1 可借鉴的四条硬规矩

1. **动作白名单 + 目标约束**：`ACTIONS` 为封闭枚举，`target` 只允许明确标识（禁止坐标/模糊目标）；本项目中对应「重建/增强/回滚」三类运维动作，目标只能是 `graph_version` 或 `topic_scope`。
2. **构造即校验、拒绝即抛错、不静默兜底**：契约对象在构造时校验字段、枚举与不变量，非法直接抛 `ContractError`。
3. **预算冻结常量**：`max_probe_calls=12`、`per_probe_timeout_ms=1000`、`run_deadline_ms=30000`、`evidence_ttl_ms=15000`；对应本项目的增强预算（并发、单调用超时、总时长、证据有效期）。
4. **三态判定 + 回执状态机**：`VERDICTS=VERIFIED/CONTRADICTED/INSUFFICIENT`、`RECEIPT_STATES=NOT_ISSUED/ACTIVE/INVALIDATED/EXPIRED`，并附 `REASON_CODES`（`MISSING/STALE/WRONG_TARGET/WRONG_REVISION/CONFLICT/TIMEOUT/MALFORMED`）与 `digest`（sha256）用于审计。

### 9.2 映射到图谱运维动作

| 动作 | 目标（target） | 前置校验 | 预算 | 回执 |
|---|---|---|---|---|
| `query` | `graph_version` | 图已就绪、种子非空 | 单次 ≤2s | `VERIFIED` / `INSUFFICIENT` |
| `rebuild` | `graph_version` | 文档哈希、抽取器版本、词表版本、`llm-extract` 四元一致 | 总时长 ≤5min | `ACTIVE` → `VERIFIED` / `INVALIDATED` |
| `enrich` | `topic_scope` | D4/D5 已启用、预算未超 | `max_calls=120`、单次 10s | `VERIFIED` / `CONTRADICTED` |
| `rollback` | `graph_version` | 存在 `source=llm` 数据 | 单次 ≤30s | `VERIFIED` |

### 9.3 拒绝码建议（与参考实现对齐）

| 码 | 含义 | 本项目触发条件 |
|---|---|---|
| `R1_WRONG_TARGET` | 目标非法 | 未指定 `graph_version` / 越权 `topic_scope` |
| `R2_BUDGET_EXCEEDED` | 预算超限 | 增强调用数 >120 或总时长 >5min |
| `R3_EVIDENCE_MISSING` | 证据不可定位 | `snippet` 不在原文（D5 前置校验） |
| `R4_REVISION_STALE` | 版本不一致 | 文档哈希/抽取器版本/词表版本/开关四元不匹配（D2） |
| `R5_CONFLICT` | 并发冲突 | 已有 rebuild 持有 `buildLock` |
| `R6_DISABLED` | 能力被关闭 | `graph.enabled=false` 或 `llm-extract=false` |

### 9.4 回执字段（建议）

```json
{
  "action": "rebuild",
  "target": {"graph_version": "1.1", "llm_extract": true},
  "verdict": "VERIFIED",
  "reason_code": null,
  "receipt_state": "ACTIVE",
  "started_at": "2026-12-11T18:00:00+08:00",
  "finished_at": "2026-12-11T18:03:20+08:00",
  "budget": {"max_calls": 120, "used_calls": 98, "deadline_ms": 300000},
  "metrics": {"nodes": 1433, "edges": 2375, "dangling_ratio": 0.002, "dropped_evidence": 6},
  "digest": "sha256:…"
}
```

> 落地建议：上述契约以**只读接口 + 日志**形式先行（不引入新的执行框架），待 D6/D14 完成后再收敛为统一的运维动作网关；契约对象须「构造即校验」，禁止静默兜底。

---

## 十、附录：验证数据与记录

| 项 | 数据 |
|---|---|
| D1 修复前 | `graphUsed=false`，92/92 轨迹 `seeds_json` 空；`retriever.ready=false`、`store=null` |
| D1 修复后 | `graphUsed=true`，`entities=[卒中,前兆]`，`relations=24`，`paths=8` |
| 图谱规模 | 802 节点 / 1713 边（CHUNK 202、TOPIC 476、ENTITY 68、CONCEPT 56） |
| 端到端 | 20/20；相关性 53.58%；幻觉 0%；服务端 P95 105ms |
| 图谱单测 | 26/26 通过（含新增装配契约 1 条） |
| 抽样评估 | 候选 100/202（49.5%）；JSON 合法率 86.7%；实体保留率 93.6%；单切片 avg 25.5s |
| 数据文件 | [p2_enrich_probe.json](file:///e:/ICT/Medical/scripts/rag/reports/p2_enrich_probe.json)、[rag_e2e_20261211-180941.json](file:///e:/ICT/Medical/scripts/rag/reports/rag_e2e_20261211-180941.json) |

> 说明：本方案仅完成第一阶段代码改动（D1 修复 + 回归测试），第二至四阶段为待实施清单；未提交任何代码，工作区既有无关变更未触碰。