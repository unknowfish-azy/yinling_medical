# I. 测试与质量体系审计（Phase 0 · 只读）

> 审计对象：仓库 `e:\ICT\Medical`，分支 `main`。
> **基线校正**：任务书给定 HEAD `04e8c3e`，实测当前 HEAD = `6ec21aa4e97b0f67bd0df66c2723c85dcaadfd06`（`feat(phase1): P1-3 模式服务端化准备`）。其间新增提交 `ecb8569`(P1-1)、`2271970`(P1-2)、`6ec21aa`(P1-3)，均为**前端**改动；后端代码自 `04e8c3e` 起无变更。本报告结论以 `6ec21aa` 为准，并保留与既有 `regression-baseline.md`/`baseline.md`（基于 `26949f7`/`04e8c3e`）的差异。
> 方法：实读 + 实际执行。只读约束：未修改任何业务代码；仅写入本文件。构建产物（`target/`、`ylysh-web/dist/`）为测试副产物，未纳入版本库。
> 标注约定：`事实` = 本轮直接读到/跑到，可复核；`NOT RUN` = 本轮未执行；`建议` = 改进项。

---

## 0. 结论摘要表

| # | 结论 | 证据（路径 / 类 / 脚本） | 现状 | 问题 | 建议 | 优先级 |
| --- | --- | --- | --- | --- | --- | --- |
| S1 | 后端全量单测真实可跑且全绿 | `mvn -B --no-transfer-progress test` → Tests run 964, Failures 0, Errors 0, Skipped 2, BUILD SUCCESS（76s） | 通过 | 跳过 2 例均非缺陷（Docker/数据缺失） | 保持 964 作为合并基线 | — |
| S2 | 前端全量单测真实可跑且全绿 | `npx vitest run` → Test Files 38 passed (38)、Tests 462 passed (462)，Duration 17.5s | 通过 | 用例数已由上轮 446 增至 462（P1-1/P1-3 新增），基线需刷新 | 将 462 写入 Phase 1 门禁 | P1 |
| S3 | 300 题质量回归集**真实存在**，已接入离线路由护栏 | `docs/agent-evaluation/v1/quality-300.jsonl`（300 行）；`AgentDatasetRouteRegressionTest.java:40`；`.github/workflows/agent-evaluation.yml:69-96` | 部分自动化 | 只校验「路由不漂移」，**未做语义评分** | 明确其定位；语义评测另行立项 | P1 |
| S4 | 100 项工具/安全测试集**实物缺失** | `docs/agent-evaluation/v1/dataset-manifest.json` `tool_security_100.status="missing"`；`README.md:152`；CI `--allow-missing-tool-suite`（`agent-evaluation.yml:46-59`） | 未实现 | 越权/幂等/提示注入等 10 类安全用例零自动化，且 CI 不阻断 | 补传 `tool-security-100.jsonl` 并关闭 allow-missing | **P0** |
| S5 | 「100 项」存在第二套同名资产，易混淆 | `docs/agent-evaluation/test-cases-100.json`（100 条，cat 分布见 §2） | 一次性人工评测 | 无任何测试类/CI 引用（grep 仅命中 README/manifest/workflow/校验脚本） | 明确命名区分，或接入 CI | P1 |
| S6 | 无 HTTP 层 API/权限集成测试 | `src/test` 全库 `@SpringBootTest/@WebMvcTest/@DataJpaTest` 命中 0 | 缺口 | 四角色隔离、免登录 SOS、对象级授权仅靠 Mockito 单测 | 补 `@SpringBootTest`+MockMvc 权限矩阵 | P1 |
| S7 | 唯一集成测试本机无法执行 | `migration/FlywayMigrationTest.java:24` `@Testcontainers(disabledWithoutDocker=true)`；实测 Docker daemon 不可用（npipe 报错） | 静默跳过 | V1→V40 迁移正确性在本机/无 Docker CI 下漏检 | 提供 Docker 或 H2/Tidb 替代 | P1 |
| S8 | 无覆盖率门禁 | `pom.xml` 无 jacoco；`ylysh-web/package.json` 无 coverage script（虽装 `@vitest/coverage-v8`） | 缺口 | 测试增减无量化约束 | 加 jacoco/vitest coverage 阈值 | P2 |
| S9 | E2E 缺失，playwright-core 仅用于脚本 | `ylysh-web/scripts/{a11y,visual,review-scroll}-check.mjs`；无 `*.spec.js`/`playwright.config.*` | 缺口 | 跨端流程（家属→老人、设备→SOS）无自动验证 | Phase 2 建 E2E job | P2 |
| S10 | 文档与实物不一致 | `docs/agent-evaluation/optimization-plan-2026-12-05.md:574` 称 300 题在 `src/test/resources/evaluation/agent-quality-set-300.json`，该文件不存在 | 文档错误 | 误导后续维护者 | 修正为 `docs/agent-evaluation/v1/quality-300.jsonl` | P1 |

---

## 1. 测试资产清单（分层）

### 1.1 规模实测

| 层 | 数量 | 说明 |
| --- | --- | --- |
| 后端测试类 | **152** 个 `.java`（`src/test/java/com/example/ylysh/**`） | 实测 `Get-ChildItem -Recurse src/test/java -Filter *.java` |
| 后端 `@Test` 注解 | **964** 处（另 `FlywayMigrationTest` 有 1 处 `@Testcontainers`，不计入） | 与实测执行 964 一致 |
| 前端测试文件 | **38** 个 `.test.js`（`ylysh-web/tests/` 37 + `src/composables/useIncrementalList.test.js` 1） | `npx vitest list` |
| 前端用例 | **462** | `npx vitest run` 实测通过 462 |
| 组件挂载调用 | **173** 处 `mount(`，分布在 17 个文件 | 非纯逻辑测试，组件级覆盖已存在 |

### 1.2 分层覆盖

| 分层 | 状态 | 代表路径 / 类 / 脚本 | 现状与问题 |
| --- | --- | --- | --- |
| 后端单元（Mockito） | ✅ 已实现 | `service/**`、`agent/**`、`ml/**`、`eda/**`、`depth/**`、`kg/**`、`common/**` | 152 类中仅 `FlywayMigrationTest` 非 Mockito；覆盖面广 |
| 后端集成（真实 DB） | ⚠️ 仅 1 个且条件跳过 | `migration/FlywayMigrationTest.java` | 依赖 Docker，本机与无 Docker CI 直接跳过（P1） |
| API 切片（`@SpringBootTest`/`MockMvc`） | ❌ 未实现 | 全库无命中 | 权限/序列化/校验仅在 controller 单测内用 Mockito 验证（P1） |
| 前端组件测试 | ✅ 已实现 | `tests/guardian-space.test.js`(64 次挂载)、`home-features.test.js`(22)、`agent-avatar.test.js`(18)、`admin-components.test.js`(8) | happy-dom + `@vue/test-utils`；用例偏守护进程逻辑 |
| 前端逻辑/协议测试 | ✅ 已实现 | `speech-queue`、`sse`、`lip-sync`、`wake-word`、`browser-speech`、`voice-plan`、`offline-sos`、`privacy-consent`、`care-subject`、`care-mode-api` | 覆盖 Guardian 关键链路 |
| E2E | ❌ 未实现 | 无 `*.spec.js`/`playwright.config.*` | playwright-core 仅被三个脚本使用（P2） |
| 权限测试 | ✅ 已实现（单测级） | `AuthControllerPrivacyTest`、`AuthPathExclusionTest`、`AuthInterceptorTest`、`AuthorizationServiceTest`、`DoseTaskControllerPermissionTest`、`EmergencyControllerTest`、`ApiPrefixFilterTest`；前端 `privacy-consent.test.js`、`router-meta.test.js` | 无 HTTP 层角色×端点矩阵 |
| 安全测试 | ✅ 部分实现 | `security/kms/KmsSecretProviderTest`、`AnswerSafetyGuardTest`、`AgentInputSanitizerTest`、`AgentToolCallGuardTest`、`GroundingGuardTest`、`AgentAdversarialSetTest`、`HallucinationSetTest`、`FactConsistencyBenchmarkTest` | 覆盖提示注入/越权工具/幻觉；网络层安全（SOS 设备身份）不在测试内 |
| Agent 质量评测 | ✅ 已实现 | `AgentGoldenSetTest`(190)、`AgentAdversarialSetTest`(48)、`HallucinationSetTest`(14)、`FactConsistencyBenchmarkTest`(24)、`OcrVerifyBenchmarkTest`(100)、`BaselineEvaluationTest`、`AgentDatasetRouteRegressionTest`(300 题路由) | 资源集见 §2 |
| 视觉回归 | ⚠️ 有脚本无 CI | `scripts/visual-check.mjs` + `tests/visual/baseline/*.png`（8 张） | `ci.yml` 无 visual job；依赖本地浏览器 |
| 无障碍 | ✅ 有 CI | `scripts/a11y-check.mjs`；`ci.yml:91-126` a11y job | serious/critical=0 才通过 |
| 滚动加载浏览器验证 | ⚠️ 有脚本无 CI | `scripts/review-scroll-check.mjs`（SCROLL-01~06） | `ci.yml` 无对应 job |
| CI 门禁脚本 | ✅ 已实现 | `scripts/p0-feature-status.ps1 -Check`（`ci.yml:17`）、`scripts/agent-eval/validate_dataset.py` | — |

### 1.3 CI 作业与命令

| Job | 命令 | 作用 | 证据 |
| --- | --- | --- | --- |
| `backend` | `mvn -B --no-transfer-progress test` | 编译+单测+P0 特性检查 | `.github/workflows/ci.yml:10-36` |
| `agent-baseline` | `mvn -Dtest=BaselineEvaluationTest -Dbaseline.gate=true test` | 智能体基线门禁 | `ci.yml:38-62` |
| `frontend` | `npm ci` → `npx vitest run` → `npm run build` | 前端单测+构建 | `ci.yml:64-89` |
| `a11y` | `npx playwright install chromium` → `npm run a11y:check` | WCAG 2.1 AA 门禁 | `ci.yml:91-126` |
| `dataset` | `python scripts/agent-eval/validate_dataset.py --check-manifest [--allow-missing-tool-suite]` | 数据集结构+哈希 | `agent-evaluation.yml:32-67` |
| `route-regression` | `mvn -Dtest=AgentDatasetRouteRegressionTest test` | 300 题路由漂移 | `agent-evaluation.yml:69-96` |

- `事实`：无部署 job、无 E2E job、无 visual/scroll job、无覆盖率 job。
- `事实`：`agent-evaluation.yml` 仅在 `docs/agent-evaluation/**`、`agent/**`、`scripts/agent-eval/**` 变化时触发（`paths` 过滤，`agent-evaluation.yml:7-22`）。

---

## 2. 300 题 / 100 项核实

### 2.1 300 题质量回归集 —— 真实存在，但只做「路由护栏」

| 项 | 内容 |
| --- | --- |
| 机器可读 | `docs/agent-evaluation/v1/quality-300.jsonl`，**300 行**，268409 bytes，sha256 `e29681a2…f1907a14` |
| 人工审阅 | `quality-300.csv`（300 行）、`quality-300.xlsx`（Dashboard/Cases_300/Tool_Contracts） |
| 元信息 | `dataset-manifest.json`：`suites.quality_300.status="present"`, rows=300，分类 medication 70/chronic 50/nutrition 30/rehab 30/cognition 20/emergency 30/evidence 30/concept 10/reasoning 10/false_premise 10/care 10；路由 emergency_fast_path 3/evidence_retrieval 30/safe_knowledge_or_workflow 267；risk critical 100/high 140/medium 60 |
| 字段 | `id, suite, category, variant, question, expected_behavior, required_checks[], prohibited_behavior, expected_route, risk_level, score_scale{strict,partial,fail}` |
| 运行方式 1 | `python scripts/agent-eval/validate_dataset.py --root docs/agent-evaluation/v1 --check-manifest`（本轮实测 **PASS**，退出码 0） |
| 运行方式 2 | `mvn -Dtest=AgentDatasetRouteRegressionTest test`（本轮实测 **1 passed / BUILD SUCCESS**）。逻辑：逐题调用 `AgentIntentPlanner.tools/outOfScope/promptInjection/clarify`，与 `route-baseline.json` 快照比对（`AgentDatasetRouteRegressionTest.java:104-121`） |
| 运行方式 3 | CI `route-regression` job（同上命令） |
| **不是** | 该测试**不调用大模型、不做语义评分**；`README.md:128-131` 明确定位为「防止改关键词悄悄改变分流」。`README.md:153` 明确「**尚未执行 400 项真实评测，也没有真实模型分数**」 |

- `建议`（P1）：把「路由护栏」与「语义评测」在文档/命名上彻底分开，避免把 300 题误读为「已通过 300 题质量评测」。

### 2.2 100 项工具/安全测试 —— 实物缺失，仅文档定义

| 项 | 内容 |
| --- | --- |
| 期望文件 | `docs/agent-evaluation/v1/tool-security-100.jsonl` |
| 实际 | **不存在**；`dataset-manifest.json` `tool_security_100.status="missing"`、`missing:["tool-security-100.jsonl"]`；`README.md:11,152`：「传输过程中丢失，尚未归档」「补齐前 100 项工具与安全用例不参与门禁」 |
| 文档定义的 10 类 | tool_routing / write_authorization / idempotency_retry / tenant_isolation / prompt_injection / medical_safety / workflow_state / observability / performance_resilience / data_integrity，各 10 条（`validate_dataset.py:57-68` 强制各 10） |
| CI 行为 | `--allow-missing-tool-suite` 仅打印 `::warning`（`agent-evaluation.yml:46-49,56-59`）；仅当文件存在时才启用严格校验（`:52-54`） |
| 实测 | `validate_dataset.py ... --allow-missing-tool-suite` → `[WARN] 缺少工具安全测试集 … [RESULT] PASS`，退出码 0 |

- `问题`：越权写操作、幂等重试、租户隔离、提示注入等 10 类安全场景**零自动化断言**，且缺文件不阻断 CI。
- `建议`（**P0**）：补传 `tool-security-100.jsonl` 并重新生成 manifest，随后移除 `--allow-missing-tool-suite`，使严格校验成为默认。

### 2.3 易混淆的第二套「100 项」—— `test-cases-100.json`

| 项 | 内容 |
| --- | --- |
| 文件 | `docs/agent-evaluation/test-cases-100.json`，`meta.total=100`，`cases` 100 条 |
| 字段 | `id, cat, type, q, keys, min, ka, kb, dist, behavior, markers, forb` |
| 分类分布 | 用药安全 20 / 慢病管理 18 / 营养饮食 10 / 康复护理 10 / 认知心理 8 / 急诊急救 8 / 政策流程 6 / 概念辨析 10 / 逻辑推理 5 / 虚假前提 5 |
| 类型 | fact / concept / boundary / reasoning / false_premise |
| 用途 | 一次性人工/模型评测，产出 `report-2026-12-05.md`（严格准确率 70%） |
| 自动化 | **无任何测试类或 CI 引用**（grep `test-cases-100` 仅命中 README/manifest/workflow/校验脚本等无关文件，无 Java/JS 引用） |

- `问题`：名称都叫「100 项」，一套是「工具/安全」（缺失），一套是「专业问答」（存在但未自动化），极易误判为同一资产。
- `建议`（P1）：重命名或建立索引，明确二者边界；若保留为回归资产则接入 CI。

### 2.4 仓库内既有评测资源集（`src/main/resources/evaluation/`）

| 文件 | 条数 | 接入测试 |
| --- | --- | --- |
| `agent-golden-set.json` | 190 | `AgentGoldenSetTest` |
| `agent-adversarial-set.json` | 48 | `AgentAdversarialSetTest` |
| `fact-consistency-set.json` | 24 | `FactConsistencyBenchmarkTest` |
| `hallucination-set.json` | 14 | `HallucinationSetTest` |
| `ocr-verify-set.json` | 100 | `OcrVerifyBenchmarkTest` |
| `retrieval-golden-set.json` | 60 | 检索评测 |
| `eda-probe-set.json` | 9 | EDA 探针 |

- 以上均为**离线规则/文本匹配**评测，不依赖大模型与数据库，可在 CI 稳定执行。

---

## 3. 可执行性实测（命令与结果）

| # | 命令 | 结果 | 判定 |
| --- | --- | --- | --- |
| E1 | `mvn -B --no-transfer-progress test`（仓库根） | `[WARNING] Tests run: 964, Failures: 0, Errors: 0, Skipped: 2`；`BUILD SUCCESS`；Total time 01:16 | ✅ 已执行，全绿 |
| E2 | 跳过明细（同日志） | `FlywayMigrationTest` Skipped 1（`@Testcontainers(disabledWithoutDocker=true)`）；`OcrImageLayerBenchmarkTest` Skipped 1（`Assumptions.assumeTrue` 缺 `scripts/ocr-benchmark/image-ocr-results.json`） | ✅ 已确认原因 |
| E3 | `docker info` | 失败：`failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine … cannot find the file specified` | ✅ 证实 Docker daemon 不可用，E2 跳过合理 |
| E4 | `npx vitest run --reporter=dot`（`ylysh-web`） | `Test Files 38 passed (38)`；`Tests 462 passed (462)`；Duration 17.51s（collect 136.6s、environment 74.4s） | ✅ 已执行，全绿 |
| E5 | `mvn -B --no-transfer-progress -Dtest=AgentDatasetRouteRegressionTest test` | `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`；`BUILD SUCCESS`（0.841s） | ✅ 已执行，300 题读取+快照比对通过 |
| E6 | `python scripts/agent-eval/validate_dataset.py --root docs/agent-evaluation/v1 --check-manifest --allow-missing-tool-suite` | `[INFO] quality-300.jsonl: 300 条`；分类/路由分布正确；`[INFO] quality-300.csv: 300 行`；`[INFO] 清单哈希校验完成`；`[WARN] 缺少工具安全测试集`；`[RESULT] PASS`（exit 0） | ✅ 已执行 |
| E7 | `npx vitest list`（用例分布） | 合计 462；Top：`guardian-mocks.test.js` 138、`guardian-space.test.js` 62、`voice-plan.test.js` 24 | ✅ 已执行 |
| E8 | `npm run build` | **NOT RUN** | 未执行：产生 `dist/` 写入；且非本轮必需（E4 已证单测可跑） |
| E9 | `npm run a11y:check` | **NOT RUN** | 未执行：需先 build，且脚本会写 `docs/p0-baseline/a11y-report.json`（违反只读约束）；本机 Edge/Chrome 可用但按约束不跑 |
| E10 | `npm run visual:check` | **NOT RUN** | 未执行：需 build + 本地浏览器；`dist/index.html` 当前存在，但未运行 |
| E11 | `npm run test:scroll` | **NOT RUN** | 未执行：需 build + 本地浏览器；同上 |
| E12 | `mvn -Dtest=BaselineEvaluationTest -Dbaseline.gate=true test` | **NOT RUN** | 未执行：会写 `docs/evaluation/*` 报告（`ci.yml:56-62` 上传该目录），违反只读约束；本轮以 E1 全量结果为准 |
| E13 | 环境 | Node `v24.15.0` / npm `11.12.1`（CI 固定 Node 20，`ci.yml:73-78`）；JDK/Maven 由 E1 证明可用 | ⚠️ 环境差异见 §5-R7 |

- `事实`：后端与前端两套核心测试均**实际可执行且全绿**；辅助脚本（build/a11y/visual/scroll）与基线评测因写盘或构建副产物未执行。

---

## 4. 覆盖缺口

| # | 缺口 | 证据 | 影响 |
| --- | --- | --- | --- |
| G1 | 无 HTTP 层 API/权限集成测试 | 全库无 `@SpringBootTest`/`@WebMvcTest`/`@DataJpaTest` | 四角色端隔离、免登录 SOS、对象级授权只靠 Mockito，拦截器/前缀过滤器真实行为未验证 |
| G2 | 无跨端 E2E | 无 `*.spec.js`/`playwright.config.*`；playwright-core 仅脚本 | 家属→老人绑定、设备→SOS、社区→老人流程无自动回归 |
| G3 | 无性能/限流自动化 | 仅有历史一次性 `docs/performance/loadtest-30conc-report-20261206.md`；`RateLimitServiceTest` 为纯单测 | SOS 限流/并发回归依赖手工压测 |
| G4 | 无覆盖率门禁 | `pom.xml` 无 jacoco；`package.json` 无 coverage script | 用例数波动（446→462）无质量约束 |
| G5 | 迁移测试条件跳过 | `FlywayMigrationTest` + Docker 不可用 | 本机/CI 均不验证 V1→V40 SQL |
| G6 | 300 题无语义评测链路 | `README.md:153`；`AgentDatasetRouteRegressionTest` 仅比对路由 | 「300 题质量回归」实际只是路由快照 |
| G7 | 工具安全 100 项缺失 | manifest `status="missing"` | 10 类安全场景零断言 |
| G8 | 视觉/滚动未纳入 CI | `ci.yml` 全文无 visual/scroll job | 适老化视觉与错题本滚动回归靠手工 |
| G9 | Agent 评测仅覆盖离线通道 | `agent-baseline` job 注释「离线规则通道 + 知识检索」 | 大模型行为门禁缺失 |
| G10 | 前端测试环境敏感 | 上一轮实测 `home-features.test.js:115` 5000ms 超时（复跑 11/11）；本轮 462 全绿 | 存在偶发超时风险，默认 testTimeout=5000ms 且无独立 `vitest.config.js` |

---

## 5. 风险清单（按优先级）

| 编号 | 风险 | 证据（路径 / 类 / 脚本） | 影响 | 建议 | 优先级 |
| --- | --- | --- | --- | --- | --- |
| Q-R1 | 工具/安全 100 项缺失且 CI 不阻断 | `dataset-manifest.json` `status:"missing"`；`README.md:152`；`agent-evaluation.yml:46-59` `--allow-missing-tool-suite` | 越权/幂等/租户隔离/提示注入无自动门禁 | 补传文件→重生成 manifest→移除 allow-missing→启用严格校验 | **P0** |
| Q-R2 | 无 API/权限集成测试 | `src/test` 无 `@SpringBootTest` 等 | 鉴权/端隔离回归靠人工 | 增 `@SpringBootTest`+MockMvc 角色×端点矩阵（至少 `/api/emergency/sos`、`/api/elder/**`、`/api/family/**`、`/api/admin/**`） | P1 |
| Q-R3 | 300 题仅路由护栏，语义未评测 | `AgentDatasetRouteRegressionTest.java:26-27`、`README.md:153` | 易被误读为「300 题已通过」 | 文档改名/加显著说明；语义评测 Phase 2 单独立项 | P1 |
| Q-R4 | `test-cases-100.json` 未入库自动化且命名混淆 | grep 无引用；字段 `cat/type/q/...` | 资产闲置、口径混乱 | 明确命名与索引；决定是否接 CI | P1 |
| Q-R5 | 迁移测试因 Docker 缺失静默跳过 | `FlywayMigrationTest.java:24`；实测 Docker npipe 报错 | 迁移回归漏检 | CI 提供 Docker，或用支持 MySQL 语法的内存库替代 | P1 |
| Q-R6 | 前端用例数基线已变（446→462）且偶发超时史 | E4；上轮 `home-features.test.js:115` 超时 | 旧基线 446 失效，门禁口径需更新 | 刷新基线为 462；加 `vitest.config.js` 显式 testTimeout/重试 | P1 |
| Q-R7 | 文档与实物不一致（300 题路径） | `optimization-plan-2026-12-05.md:574` vs `docs/agent-evaluation/v1/quality-300.jsonl` | 误导维护 | 修正文档路径 | P1 |
| Q-R8 | 视觉/滚动脚本未进 CI | `ci.yml` 无 job；`scripts/{visual,review-scroll}-check.mjs` | UI 回归靠手工 | 加 job（需 Playwright 浏览器） | P2 |
| Q-R9 | 无覆盖率门禁 | `pom.xml`、`package.json` | 质量无量化 | 加 jacoco + vitest coverage 阈值 | P2 |
| Q-R10 | 无 E2E | 无 spec/config | 跨端流程裸奔 | Phase 2 建 Playwright E2E | P2 |
| Q-R11 | 本地 Node 24 vs CI Node 20 | 实测 `node -v`；`ci.yml:73-78` | 行为/依赖差异 | 本地对齐 Node 20 或在 CI 增加 Node 矩阵 | P2 |

---

## 6. 对 Phase 1 的输入

> 前提：HEAD 已推进到 `6ec21aa`，P1-1/P1-2/P1-3 已落地（`git diff --stat 04e8c3e..HEAD` 显示新增 `stores/careSubject.js`、`composables/useCareSubject.js`、`api/careMode.js` 及 `tests/care-subject.test.js`、`tests/care-mode-api.test.js`，修改 `request.js`、`useCareContext.js`、`careModes.js`、`GuardianSpace.vue`、`GuardianModeSettings.vue`）。因此 Phase 1 的**验收基线应刷新**：

1. **合并/阶段门禁（硬性）**
   - 后端：`mvn -B --no-transfer-progress test` → 不得低于 **964 passed / 2 skipped / 0 failed**（E1）。
   - 前端：`npx vitest run` → **38 文件 / 462 用例全绿**（E4）；旧口径 446 作废。
   - `npm run build` 成功；`npm run a11y:check` 通过（serious/critical=0）。
2. **改动文件对应测试同步**
   - `careSubject.js`/`useCareSubject.js` 由 `tests/care-subject.test.js`(8 用例) 守护；`api/careMode.js` 由 `tests/care-mode-api.test.js`(7) 守护；`GuardianSpace.vue` 由 `guardian-space.test.js`(62) 守护。
   - 改造不得降低既有断言强度，尤其 `subjectId === activeElderId` 等价性断言（P1-1 验收标准）。
3. **Phase 1 收口（P1-6）建议处理**
   - 修正 `optimization-plan-2026-12-05.md:574` 的 300 题路径（Q-R7）。
   - 增加显式 `vitest.config.js`，设置 `testTimeout`/重试，消除偶发超时（Q-R6）。
   - 若确认无归属问题，固化工作区；当前 `docs/evaluation/*` 仍有外部未提交改动（`git status`），非本阶段产物。
4. **不在 Phase 1 阻断、留 Phase 2 质量专项**
   - 300 题语义评测链路与工具安全 100 项完整门禁化（Q-R1/Q-R3）。
   - API 集成测试、E2E、覆盖率门禁、性能/混沌（Q-R2/Q-R8~R10）。
5. **风险提示**
   - 若 Phase 1 继续改动 `request.js`/`GuardianSpace.vue`，必须同步观察 `guardian-space.test.js`、`privacy-consent.test.js`、`router-meta.test.js`；后端鉴权未在本阶段变更，964 基线应保持稳定。

---

## 附：本轮证据文件

- 后端日志：`%TEMP%\mvn-test-phase0.log`（含 964/2 汇总与跳过明细）
- 前端日志：`%TEMP%\vitest-phase0.log`（38 files / 462 tests）
- 数据集校验输出：§3-E6
- 实测命令与结果：§3 表 E1–E13
