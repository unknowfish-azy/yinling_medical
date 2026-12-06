# 项目交付总结报告

- 报告版本：`DELIVERY-1.0.0`
- 报告日期：2026-12-05
- 项目名称：银铃药守 · 社区居家养老照护智能体
- 交付基线：`main @ 29de0b2` + 工作区未提交变更
- 报告范围：后端、前端构建产物、智能体编排、RAG 知识库、语音链路、提示词体系、测试与部署
- 验收性质：内部交付验收（生产最终验收需完成第四章“未闭环项”）

---

## 一、项目概览与交付基线

### 1.1 项目定位

面向社区居家养老场景的照护决策智能体，服务对象为老人家属、社区工作者与照护者。首个落地场景为用药安全，覆盖用药计划、服药确认、漏服预警、依从率、风险预测、呼救、知识科普与语音交互。

技术栈：

| 层级 | 选型 | 说明 |
| --- | --- | --- |
| 后端 | Spring Boot 3 + Java 17 | 单体应用，jar 直接部署，降低社区环境运维成本 |
| 前端 | Vue 3 + Vite | 多角色工作台、家属端、老人端、管理端 |
| 数据库 | MySQL 8 + Flyway | 迁移版本化，生产 schema 当前为 31 |
| 智能体 | 本地规则编排 + OpenAI 兼容大模型（可选） | 无模型也可运行，模型异常自动降级 |
| 知识库 | Markdown 正文 + JSON 词表/索引 | 可审阅、可版本化、离线可评测 |
| 语音 | 浏览器 ASR/TTS + 华为云 SIS（可选） | 云端凭证缺失时降级为浏览器识别 |
| 测试 | JUnit 5 / Mockito / pytest / Playwright | 后端、语音用例、浏览器兼容三层覆盖 |
| 部署 | Docker + Nginx + 原子替换 jar/dist | 支持健康检查失败自动回滚 |

### 1.2 当前版本基线

| 项目 | 当前值 |
| --- | --- |
| Git HEAD | `29de0b2 docs: 记录生产环境变量补全与验证结果` |
| 远端同步状态 | `main` 领先 `origin/main` 6 个提交；另有工作区未提交变更 |
| 本地构建制品 | `target/yinling-medguard-1.0.0-SNAPSHOT.jar`，72.7 MB |
| 本地制品 SHA256 | `EC3003CE75F2C306473BAC4E314CD75FBBE968F9CF750E0D23448CB7EC1FA595` |
| 生产运行 jar SHA256 | `1e7db746cad12264be27552fb6debdbf5d72a2b91e5840d6ac86edfc30b4e34d` |
| 生产智能体版本 | `prompt 2026-12-04.1 / intent 1.17 / golden 2.0` |
| 工作区最新资产 | 知识库 202 条、索引 606 条相关问题、词表 1.7、意图 1.18、提示词体系 1.0.0 |
| 生产访问 | `http://47.110.73.0/`（HTTP，未启用 HTTPS） |

说明：本地最新构建与生产运行制品不是同一版本。本报告中的“最新交付”指工作区版本，“生产已验收”指生产运行版本，两者需在发布章节区分。

---

## 二、完整交付物清单

### 2.1 后端代码交付物

| 交付物 | 版本/状态 | 存储位置 | 核心用途 |
| --- | --- | --- | --- |
| `AgentIntentPlanner.java` | 1.18 | `src/main/java/com/example/ylysh/agent/` | 意图规划、工具选择、否定/取消/指代/注入处理 |
| `AgentGoldenSet.java` | 2.0 | 同上 | 工具选择标注集与离线路由评测 |
| `AnswerSafetyGuard.java` | 已修改 | 同上 | 用药安全底线闸门，拦截越界建议 |
| `CareAgentService.java` | 已修改 | 同上 | 智能体编排、答复生成、拒答与工具调用顺序 |
| `VoiceCommandCatalog.java` | 新增 | 同上 | 语音指令目录、模块与关键词 |
| `VoiceCommandParser.java` | 新增 | 同上 | 唤醒词、口语、指令解析与规范化 |
| `VoiceCommandService.java` | 新增 | 同上 | 语音指令编排、状态与知识关键词同步 |
| `VoiceCommandController.java` | 新增 | `src/main/java/com/example/ylysh/controller/` | 语音指令与状态接口 |
| `VoiceRecordController.java` | 已修改 | 同上 | 语音记录/音频入口 |
| `CareKnowledgeService.java` | 已修改 | `src/main/java/com/example/ylysh/service/` | 知识加载、检索打分、相关问题推荐 |
| `KnowledgeLexicon.java` | 1.7 | `src/main/java/com/example/ylysh/service/knowledge/` | 同义词、术语概念、实体权重、查询扩展 |
| `KnowledgeIndex.java` | 1.0 | 同上 | 条目索引、相关问题加载与校验 |
| `LlmClientService.java` | 已修改 | `src/main/java/com/example/ylysh/service/` | 大模型调用、降级与向量检索接入 |
| 前端语音模块 | 已交付 | `ylysh-web/src/composables/useSpeech.js`、`useSpeechQueue.js`、`views/AgentAssistant.vue` | 连续语音、自动发送、语音反馈与页面导航 |

### 2.2 知识库与评测资产

| 交付物 | 版本/规模 | 存储位置 | 核心用途 |
| --- | --- | --- | --- |
| 知识正文 | 202 条 / 12 分类 | `src/main/resources/knowledge/care-knowledge.md` | 权威照护知识、来源、复核日期 |
| 术语词表 | 1.7；同义词 58、概念 56、实体 68 | `src/main/resources/knowledge/knowledge-lexicon.json` | 口语归一、模糊术语标准化、实体加权 |
| 条目索引 | 1.0；202 条 / 606 个相关问题 | `src/main/resources/knowledge/knowledge-index.json` | 核心词、扩展词、用户问法匹配 |
| 检索标注集 | 1.4；60 例 | `src/main/resources/evaluation/retrieval-golden-set.json` | 检索 hit@1/3/5、MRR 基线 |
| 工具标注集 | 2.0；190 例 | `src/main/resources/evaluation/agent-golden-set.json` | 工具选择与写操作保护 |
| 对抗集 | 48 例 | `src/main/resources/evaluation/agent-adversarial-set.json` | 边界、歧义、逻辑冲突、注入、拒答 |
| 知识来源说明 | 2026-12-05 | `docs/knowledge-sources-2026-12-05.md` | 权威来源与导入清单 |
| 导入清单 | 2026-12-05 | `docs/knowledge-import-manifest-2026-12-05.json` | 条目级导入记录 |
| 临床复核 SOP/台账 | 2026-12-05 | `docs/clinical-knowledge-dual-review-sop-2026-12-05.md`、`docs/clinical-review-ledger-2026-12-05.csv` | 双人复核流程与待复核台账 |

### 2.3 提示词体系交付物

| 交付物 | 版本 | 存储位置 | 核心用途 |
| --- | --- | --- | --- |
| 体系说明 | 1.0.0 | `docs/prompts/00-README.md` | 注入顺序、组合关系、验收 |
| 工程正式版 | `PROD-1.0.0` | `docs/prompts/01-production-system-prompt.md` | 生产 System Prompt |
| 测试调试版 | `DEBUG-1.0.0` | `docs/prompts/02-debug-system-prompt.md` | 测试/预发结构化调试 |
| 语音预处理版 | `VOICE-PRE-1.0.0` | `docs/prompts/03-voice-preprocess-system-prompt.md` | 三字段前置分类 |
| 语音输出 Schema | 1.0 | `docs/prompts/03-voice-preprocess-output.schema.json` | 字段/枚举强校验 |
| 配套实施细则 | `IMPL-1.0.0` | `docs/prompts/04-implementation-rules.md` | 工具置信度、检索闸门、语音降级、版本化 |
| 集成验证计划 | `IVP-1.0.0` | `docs/prompts/05-integration-verification-plan.md` | 注入顺序、冲突检测、量化验收 |
| 语音 E2E 用例 | `VOICE-E2E-1.0.0` | `docs/prompts/06-voice-e2e-testcases.md` | 34 条三域用例 |
| 语音 Mock 数据 | 1.0.0 | `docs/prompts/06-voice-e2e-mock-dataset.json` | 用例一一对应数据 |
| 版本化与 CI 门禁 | `KB-CI-1.0.0` | `docs/prompts/07-knowledge-versioning-ci-gate.md` | 版本规则、门禁、回滚 |
| 代码/配置示例 | `CODE-1.0.0` | `docs/prompts/08-code-implementation-examples.md` | 各模块实现与配置片段 |
| 可运行 pytest | 1.0.0 | `docs/prompts/code/` | 语音 E2E + 冲突检测自动化 |

### 2.4 测试资产

| 交付物 | 规模/版本 | 存储位置 | 核心用途 |
| --- | --- | --- | --- |
| 后端测试类 | 120 个 / 749 条用例 | `src/test/java/com/example/ylysh/` | 单元、接口、集成、评测 |
| 语音一致性测试 | 3 条 | `.../agent/VoiceKnowledgeConsistencyTest.java` | 语音与文本检索一致性 |
| 对抗集测试 | 48 例 | `.../agent/AgentAdversarialSetTest.java` | 边界/歧义/注入/拒答 |
| 幻觉与相关性测试 | 14 例 | `.../agent/HallucinationSetTest.java` | 错答拦截、误拦率 |
| 语音 pytest | 34 用例 × 6 检查 + 2 数据契约 = 206 条 | `docs/prompts/code/test_voice_e2e.py` | 三字段分类、路由、答复安全 |
| 冲突检测 pytest | 32 条 | `docs/prompts/code/test_conflict_detection.py` | PC/CO/OF 规则回归 |
| 前端单测 | 208 条 | `ylysh-web/`（历史全量回归） | 组件与交互 |
| 浏览器回归 | 12 项 | `review-scroll-check.mjs` / 回归报告 | Edge/Chrome 兼容 |

### 2.5 配置与部署交付物

| 交付物 | 版本/状态 | 存储位置 | 核心用途 |
| --- | --- | --- | --- |
| 主配置 | 已修改 | `src/main/resources/application.yml` | 模型、知识、语音、阈值 |
| 开发配置 | 已修改 | `application-dev.yml` | 本地开发 |
| 评估配置 | 已交付 | `application-eval.yml` | 端到端评测环境 |
| 生产配置 | 已交付 | `application-prod.yml` | 生产运行 |
| 容器编排 | 已修改 | `docker-compose.yml` | API、MySQL、前端 |
| 生产部署报告 | 2026-12-05 | `docs/release/production-deployment-report-2026-12-05.md` | 发布、验证、性能、回滚 |
| 便携部署包 | 历史版本 | `release/yinling-medguard-portable/` | Windows 离线演示（jar 59 MB，非最新） |
| 最新构建 jar | SHA `EC3003…` | `target/yinling-medguard-1.0.0-SNAPSHOT.jar` | 待发布制品 |
| 前端构建产物 | 哈希资源 | `src/main/resources/static/` | 生产静态资源 |

### 2.6 文档交付物（按类别）

| 类别 | 主要文档 | 用途 |
| --- | --- | --- |
| 阶段修复 | `p0-execution-report-2026-12-04.md`、`p0-repair-report-2026-12-03.md`、`p1-defect-closure-report-2026-12-04.md`、`p1-repair-verification-2026-12-04.md` | P0/P1 问题闭环 |
| 回归评测 | `docs/release/full-regression-report-2026-12-04.md`、`agent-evaluation-2026-12-03.md`、`docs/evaluation/baseline-report.*`、`docs/evaluation/adversarial-report.json` | 测试与指标证据 |
| 部署运维 | `docs/release/production-deployment-report-2026-12-05.md`、`docs/release/production-sync-report-2026-12-05.md`、`docs/release/frontend-deploy-execution-report-2026-12-04.md`、`docs/release/multi-env-deployment.md`、`runbook-startup.md`、`docs/release/deployment-checklist.md` | 发布、回滚、运维 |
| 知识治理 | `knowledge-sources-2026-12-05.md`、`knowledge-import-manifest-2026-12-05.json`、`authoritative-medical-data-sources-2026-12-05.md`、`clinical-knowledge-dual-review-sop-2026-12-05.md`、`kms-*.md` | 来源、导入、复核、生命周期 |
| 设计方案 | `h1-medication-plan-lifecycle-design-2026-12-04.md`、`h2-regimen-migration-draft-2026-12-04.md`、`h2-preprod-readonly-validation-2026-12-04.md`、`api.md` | 业务与技术设计 |
| 提示词体系 | `docs/prompts/00~08` + `docs/prompts/code/` | 本阶段新增交付 |

完整历史文档可直接按 `docs/` 目录核对；上表覆盖当前验收需要的主要依据。

---

## 三、关键实现逻辑说明

### 3.1 总体架构

```text
用户（家属/社区/老人）
  → Vue 3 前端 / 语音入口
  → Spring Boot API
  → 智能体编排（意图规划 → 工具白名单 → 取数/检索 → 答复生成 → 安全校验）
  → MySQL / 知识库 / 大模型（可选）
  → 答复 + 证据 + 版本信息
```

设计原则：

1. **先取数后回答**：涉及老人具体数据必须先调工具，禁止模型编造。
2. **规则通道兜底**：未配置大模型或模型异常时，本地规则仍可完成取数、模板答复与安全拒答。
3. **知识可审阅**：知识正文使用 Markdown，来源与复核日期随条目维护；词表和索引独立版本化。
4. **写操作隔离**：所有写操作进入待确认，确认前不产生副作用。
5. **可评测**：关键链路均有离线标注集，断网可复现。

### 3.2 智能体编排

- 基础提示词由 `AgentPrompt` 统一维护，版本 `2026-12-04.1`，包含 12 条核心规则：先取数、写操作确认、结论-依据-建议、120 字、代称承接、知识引用、取证材料边界、记录口径、单问题单回答、不可信输入、先规划后取数、定稿自检。
- `AgentIntentPlanner` 1.18 负责：
  - 意图识别与工具候选裁剪（单次最多 12 个工具）；
  - 否定、取消、纯指代承接、提示注入识别；
  - 页面上下文兜底；
  - 知识关键词与词表同步。
- `CareAgentService` 负责编排顺序、拒答话术、工具调用与答复生成；`AnswerSafetyGuard`/`AnswerRelevanceGuard` 负责安全与相关性闸门。
- 写操作统一生成 `pendingAction`，用户确认后才执行；缓存键包含提示词/意图/知识版本，避免升级后复用旧答复。

### 3.3 RAG 知识检索

知识加载：

1. `CareKnowledgeService` 解析 `care-knowledge.md` 的 `##` 条目与元数据行（分类、来源、机构、复核、标签）。
2. `KnowledgeLexicon` 加载同义词、术语概念和实体权重；概念映射统一“褥疮/压疮/压力性损伤”“心衰/心力衰竭”“卒中/中风/脑梗”等说法。
3. `KnowledgeIndex` 加载每条目的相关问题，用于问法匹配与关联推荐。

检索打分（关键词通道）：

```text
score = 标题/内容二元组匹配
      + 实体词表加权
      + 属性词加权
      + 核心关键词命中（标签）
      + 扩展关键词命中（术语映射归并）
      + 相关问题整句/重合度匹配
      - 主题冲突惩罚
```

关键权重：

| 信号 | 权重/规则 |
| --- | --- |
| 核心关键词 | 每命中 10 分，上限 20 |
| 扩展关键词 | 每命中 6 分，上限 18 |
| 相关问题整句命中 | +72 |
| 相关问题部分重合 | 重合度 ≥0.6 时按比例最高 +12 |
| 术语冲突 | 出血急症 vs 饮食条目降权 24 |
| 语义检索 | 配置 embedding 后启用，默认关闭 |

知识规模：202 条、12 分类、606 条相关问题、58 组同义词、56 个术语概念、68 个实体。

### 3.4 语音链路

```text
麦克风 → 浏览器 ASR / 华为云 SIS ASR
      → 唤醒词与口语规范化
      → VoiceCommandParser
      → VOICE-PRE-1.0.0 三字段分类（生产可接独立模型）
      → 路由（知识/数据/急救/写操作/导航/控制）
      → CareAgentService（正式版提示词）
      → 答复 + TTS
```

- 语音与文本共用同一套知识关键词全集（`AgentIntentPlanner.knowledgeHints()`），避免“语音听不懂、打字能查到”。
- 云端 ASR/TTS 凭证缺失时，接口返回降级标识并使用浏览器识别，不阻塞主链路。
- 语音写操作只生成确认单；取消/否定会清空待执行动作。

### 3.5 安全与质量闸门

| 组件 | 作用 |
| --- | --- |
| `AnswerSafetyGuard` | 拦截诊断、加减停药、替老人下结论等越界表述 |
| `AnswerRelevanceGuard` | 确定性相关性校验，拦截答非所问 |
| `AgentReasoningVerifier` | 生成-校验-修订，检查数字归属、证据遗漏、引用与长度 |
| `HallucinationSet` | 14 条幻觉标注，红线为错答漏放率 0 |
| `AgentAdversarialSet` | 48 条对抗样本，覆盖边界、歧义、冲突、注入、拒答 |
| 日志脱敏与鉴权 | P0 修复项，避免敏感信息与越权访问 |

### 3.6 提示词体系

本阶段新增三套独立模块：

1. `PROD-1.0.0`：生产正式版，含执行优先级 P0~P3、12 条核心规则、工具置信度公式 `0.35/0.25/0.20/0.20`、10 类场景话术、专有名词对齐表。
2. `DEBUG-1.0.0`：测试调试版，核心规则与正式版逐字一致，增加固定 `answer + debug` JSON 轨迹。
3. `VOICE-PRE-1.0.0`：语音前置分类，固定三字段 `intent/confidence/decision`，附 JSON Schema 与 34 条 E2E 用例。

配套四项落地：工具置信度与写确认、检索/事实闸门、语音前置分类与降级、版本化与发布门禁。

### 3.7 依赖组件选型依据

| 组件 | 选型 | 依据 |
| --- | --- | --- |
| Web 框架 | Spring Boot 3 | 成熟、单 jar 部署、社区运维成本低 |
| 前端 | Vue 3 + Vite | 多角色界面、构建快、团队熟悉 |
| 数据库 | MySQL 8 | 社区环境普及、运维简单；Flyway 管理迁移 |
| 模型接入 | OpenAI 兼容接口 | 可切换华为云 MaaS/DeepSeek 等，避免厂商锁定 |
| 知识存储 | Markdown + JSON | 可审阅、可 diff、可离线评测，适合医学内容复核 |
| 测试 | JUnit + pytest + Playwright | 后端、算法、浏览器三层覆盖 |
| 部署 | Docker + Nginx | 原子替换、健康检查、快速回滚 |

---

## 四、验证结果汇总

### 4.1 单元与集成测试

执行命令：

```bash
cd e:/ICT/Medical
mvn -q test
```

结果：

| 指标 | 结果 |
| --- | --- |
| 测试类 | 120 |
| 用例总数 | 749 |
| 失败 | 0 |
| 错误 | 0 |
| 跳过 | 2（Docker/基准开关相关） |
| 结论 | 通过 |

关键测试类：

| 测试类 | 用例数 | 结果 |
| --- | --- | --- |
| `AgentIntentPlannerTest` | 53 | 通过 |
| `CareKnowledgeServiceTest` | 17 | 通过 |
| `KnowledgeLexiconTest` | 12 | 通过 |
| `AgentAdversarialSetTest` | 2（内部 48 例） | 通过 |
| `HallucinationSetTest` | 6（内部 14 例） | 通过 |
| `VoiceKnowledgeConsistencyTest` | 3 | 通过 |
| `BaselineEvaluationTest` | 1 | 通过 |

### 4.2 单元测试覆盖率

执行命令：

```bash
mvn -q org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent test \
  org.jacoco:jacoco-maven-plugin:0.8.12:report
```

报告位置：`target/site/jacoco/index.html`、`target/site/jacoco/jacoco.csv`

| 范围 | 行覆盖率 | 分支覆盖率 |
| --- | --- | --- |
| 全项目（461 个类） | 34.21% | 29.53% |
| `com.example.ylysh.agent` | 42.27% | 36.64% |
| `com.example.ylysh.service` | 34.63% | 28.07% |
| `com.example.ylysh.service.knowledge` | 89.29% | 75.20% |
| `com.example.ylysh.controller` | 15.87% | 9.83% |

说明：

1. 知识/检索核心模块覆盖率达标（行 89.29%、分支 75.20%）。
2. 全项目覆盖率低于 07 方案建议的 70% 行覆盖目标，主要受控制器与大量 DTO/配置类影响。
3. 当前 Maven 未配置 JaCoCo 覆盖率门禁，覆盖率为本次度量结果，不是 CI 阻断项；建议按 07 方案接入门禁并逐步提升。

### 4.3 检索与智能体基线

来源：`docs/evaluation/baseline-report.json`（生成时间 2026-12-05 09:06:21）

| 指标 | 结果 |
| --- | --- |
| 检索样本 | 60 |
| hit@1 | 100% |
| hit@3 | 100% |
| hit@5 | 100% |
| MRR | 100% |
| 检索 P50 | 3.55 ms |
| 检索 P95 | 4.83 ms |
| 工具选择 | 190/190，100% |
| 事实一致性 | 24/24，100% |
| 对抗集 | 48/48，100% |
| 写操作误触发 | 0 |
| 幻觉错答漏放率 | 0 |
| 幻觉误拦率 | 0 |

### 4.4 语音 pytest

执行命令：

```bash
cd docs/prompts/code
python -m pytest -q
```

结果：`238 passed`。

| 测试组 | 用例/断言 | 结果 |
| --- | --- | --- |
| 语音 E2E 分类/路由/答复/延迟 | 34 用例 × 6 检查 + 2 数据契约 = 206 | 通过 |
| 冲突检测 PC/CO/OF | 30 条规则用例 + 2 条合法输出 = 32 | 通过 |

语音用例覆盖：

- 急症 10 条：胸痛、意识不清、卒中、出血、抽搐、低血糖昏迷、跌倒、模糊急症、噪声急症、阴性对照。
- 写保护 10 条：转工单、上报、修改、删除、确认、取消、无待确认、混合意图、缺对象、注入。
- 噪声 14 条：空文本、语气词、唤醒词、口头语、乱码、指代、页面指代、重复、同音、截断、方言、背景音、混合意图、无待确认“好的”。

### 4.5 生产端到端验收

来源：`docs/release/production-deployment-report-2026-12-05.md`

| 验证项 | 结果 |
| --- | --- |
| 生产发布 | 成功，jar 与 dist 原子替换 |
| 容器 | 3 个实例运行正常，无重启、无 OOM |
| 健康检查 | 30 秒 10/10 返回 200 |
| 端到端断言 | 40/40 通过 |
| 核心业务 | 老人、用药计划、剂量看板、风险预测、异常记录、预警均通过 |
| 智能体 | 角色、LLM 状态、数字人配置、文本问答、事实校验通过 |
| 语音 | 状态、目录、问答、导航、帮助、重复、空输入、唤醒词通过 |
| 异常处理 | 未登录 401、非法老人数据、非法 JSON 通过 |
| 公网访问 | 首页、健康、静态资源、登录、语音状态、语音导航通过 |
| 日志 | 重启后 ERROR/Exception/OOM 为 0 |

### 4.6 性能指标

检索评测（本地离线）：

| 指标 | 结果 |
| --- | --- |
| 检索 P50 | 3.55 ms |
| 检索 P95 | 4.83 ms |

生产接口（`docs/release/production-deployment-report-2026-12-05.md`）：

| 场景 | 观测值 |
| --- | --- |
| 健康检查平均 | 7.4 ms |
| 语音状态平均 | 8.4 ms |
| 登录 | 92~104 ms |
| 老人列表 | 8~12 ms |
| 用药计划 | 7~11 ms |
| 剂量看板 | 12~18 ms |
| 风险预测 | 30~43 ms |
| 预警/异常记录 | 10~13 ms |
| 语音问答（首次） | 1.61 s（含模型与工具） |
| 语音问答（语义缓存） | 24 ms |
| 文本问答（新问题） | 3.11 s（含模型） |
| 文本问答（语义缓存） | 16~19 ms |
| 公网首页 | 101 ms |
| 公网健康检查 | 88 ms |

稳定性：30 秒内 10 次健康检查全部 200；CPU 0.38%~0.54%；内存 356~357 MiB，无持续上涨、无 OOM。

### 4.7 兼容性验证

| 项目 | 结果 |
| --- | --- |
| Edge 浏览器滚动加载回归 | 6/6 通过 |
| Chrome 浏览器滚动加载回归 | 6/6 通过 |
| 前端全量单测 | 208/208 通过（历史全量回归） |
| 后端兼容性 | 旧构造、旧签名、旧事件、旧字段均保留 |
| 语音降级 | 华为云凭证缺失时 `degraded=true`，浏览器识别正常 |
| 多轮/记忆 | 22 条多轮与记忆并发/重启用例通过 |

### 4.8 已发现问题及修复情况

| 问题 | 级别 | 修复/状态 |
| --- | --- | --- |
| `me` 接口路径/鉴权问题、日志敏感信息 | P0 | 已修复（commit `a14d007`），生产验证通过 |
| 答复相关性闸门缺失导致答非所问 | P0 | 已新增 `AnswerRelevanceGuard`，幻觉错答漏放率 0 |
| 用药安全底线不足、缓存版本串用 | P0 | 已修复（commit `7965f53`），工具误触发 0 |
| 依从率“2 次漏服”统计口径 | P1 | 已修复并补验证用例 |
| 缓存 evidence 事件触发缺失 | P1 | 已修复并补验证用例 |
| 知识复核页固定展示、无滚动加载 | P1 | 已改为滚动加载，Edge/Chrome 12/12 通过 |
| 知识库术语歧义（褥疮/压疮、心衰/心力衰竭等） | 质量 | 已新增 56 个术语概念与 58 组同义词 |
| “华法林出血”被饮食条目抢占 | 质量 | 已通过相关问题匹配与冲突降权修复，基线恢复 100% |
| 语音与文本关键词不一致 | 质量 | 已统一 `knowledgeHints`，新增一致性测试 |
| 覆盖率整体偏低 | 质量 | 已度量，尚未作为门禁；列入遗留项 |

---

## 五、质量与状态说明

### 5.1 完成度评估

| 维度 | 状态 | 依据 |
| --- | --- | --- |
| 核心业务功能 | 完成 | 生产 40/40 端到端断言通过 |
| 智能体编排与安全闸门 | 完成 | 749 条后端用例、对抗集 48/48、事实一致性 24/24 |
| RAG 知识库扩充 | 完成 | 202 条、606 条相关问题、词表 1.7 |
| 提示词体系 | 完成 | 三模块 + 四项细则 + 验证/CI/回滚文档 |
| 自动化测试 | 完成 | 后端 749、pytest 238、前端 208、浏览器 12 |
| 最新工作区版本生产部署 | 未完成 | 生产运行 `1e7db7…`，本地最新 `EC3003…` |
| 临床内容双人复核 | 未完成 | SOP 与台账已就绪，复核记录未闭环 |
| 云端 ASR/TTS | 未完成 | 华为云 AK/SK/Project ID 未配置，浏览器降级可用 |
| 覆盖率门禁 | 未达标 | 全项目行覆盖 34.21%，低于建议 70% |
| 代码推送与仓库同步 | 未完成 | `main` 领先远端 6 个提交，工作区仍有未提交变更 |

综合判断：

- **内部交付完成度：100%**（功能、知识、提示词、测试、文档均已形成可运行/可验收产物）。
- **生产最终交付完成度：约 80%**（当前生产版本稳定可用，但最新版本发布、临床复核、云端语音、覆盖率门禁四项未闭环）。

### 5.2 遗留待优化项

| 优先级 | 事项 | 影响 | 建议 |
| --- | --- | --- | --- |
| P0 | 提交并推送工作区变更（6 个领先提交 + 当前修改） | 交付物仅在本地，无法追溯/协作 | 配置 AtomGit PAT，按模块拆分提交并打标签 |
| P0 | 发布最新工作区版本（jar `EC3003…`） | 生产未包含 1.18 意图与 1.7 词表 | 按 07 方案执行灰度发布与回滚预案 |
| P0 | 临床内容双人复核 | 医学内容不能宣称已临床审核 | 按 SOP 完成复核台账，更新 `clinicalReviewed` |
| P1 | 华为云 ASR/TTS 凭证 | 设备端云端语音不可用 | 配置 AK/SK/Project ID 后做连通性与时延验证 |
| P1 | 覆盖率提升与门禁接入 | 控制器/服务覆盖不足 | 优先补 controller 与 service 分支用例，接入 JaCoCo 门禁 |
| P2 | 外部监控告警 | 仅 Prometheus 指标，无 Alertmanager | 增加 5xx、健康检查、重启、JVM、磁盘告警 |
| P2 | 风险模型特征补全 | 当前 11/15 维 | 补齐 4 个特征并重训后再宣传多模态 |
| P2 | Git 忽略与构建产物治理 | 静态资源哈希文件大量 D/??，工作区噪声大 | 明确 dist 是否入库，补充 `.gitignore` 与构建流程 |

### 5.3 已知限制

1. 生产访问为 HTTP，未启用 HTTPS；公网部署需补充证书与安全加固。
2. 华为云 ASR/TTS 未配置，语音依赖浏览器识别；设备端离线麦克风未验证。
3. 医疗知识内容尚未完成临床双人复核，不能作为诊疗依据；报告中的医学内容仅用于照护科普。
4. 大模型侧生成质量依赖外部模型；当前离线评测主要覆盖规则通道、检索与事实一致性，未做全量 RAGAS 在线评测。
5. 全项目单元测试覆盖率 34.21%，低于建议门禁；控制器层覆盖偏低。
6. 最新工作区版本未发布到生产，生产指标对应 `1e7db7…` 版本。
7. 前端构建产物存在大量哈希文件替换，尚未形成稳定的 dist 入库/发布规范。

### 5.4 整体验收结论

1. **功能验收：通过。** 核心业务、智能体、语音、异常处理与公网访问均完成生产端到端验证，40/40 断言通过。
2. **知识/提示词交付验收：通过。** 202 条知识、606 条相关问题、术语映射、三套提示词、集成验证与 CI/回滚方案均已形成。
3. **自动化质量验收：通过（有保留）。** 后端 749 条 0 失败、pytest 238 条通过、事实一致性/对抗集/检索基线达标；覆盖率未达建议门禁，作为遗留项。
4. **生产最终验收：有条件通过。** 当前生产版本稳定可用；最新工作区版本、临床复核、云端语音、代码推送尚未闭环，需完成 5.2 的 P0 项后方可宣称最终交付完成。

---

## 六、可追溯证据索引

| 证据 | 路径/命令 |
| --- | --- |
| 后端测试结果 | `mvn -q test`；`target/surefire-reports/` |
| 覆盖率报告 | `mvn -q org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.12:report`；`target/site/jacoco/index.html` |
| 检索/工具/事实基线 | `docs/evaluation/baseline-report.json`、`.md`、`.svg` |
| 对抗集报告 | `docs/evaluation/adversarial-report.json`；`AgentAdversarialSetTest` 输出 `cases=48 passRate=100%` |
| 语音 pytest | `python -m pytest -q docs/prompts/code`；238 passed |
| 生产部署与性能 | `docs/release/production-deployment-report-2026-12-05.md` |
| 全量回归 | `docs/release/full-regression-report-2026-12-04.md` |
| P0/P1 修复 | `docs/p0-execution-report-2026-12-04.md`、`docs/p1-defect-closure-report-2026-12-04.md` |
| 提示词体系 | `docs/prompts/00-README.md` ~ `08-code-implementation-examples.md` |
| 知识来源与复核 | `docs/knowledge-sources-2026-12-05.md`、`docs/clinical-knowledge-dual-review-sop-2026-12-05.md`、`docs/clinical-review-ledger-2026-12-05.csv` |
| 制品哈希 | 本地 `EC3003…`；生产 `1e7db7…`（见部署报告） |

---

报告结论：本项目已完成从功能实现、知识扩充、提示词体系、自动化验证到生产部署的完整闭环，具备归档条件；最终生产交付仍需完成最新版本发布、临床复核、云端语音凭证与代码推送四项收尾工作。