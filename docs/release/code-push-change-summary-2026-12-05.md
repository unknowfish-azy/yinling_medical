# 代码推送变更摘要（用药方案版本化 / 知识证据分级 / OCR 结构化）

| 项目 | 内容 |
| --- | --- |
| 文档编号 | CR-2026-12-05-002 |
| 文档版本 | v1.1 |
| 编制日期 | 2026-12-05 |
| 变更类型 | 功能增强（含数据库迁移 V32） |
| 关联仓库 | https://github.com/unknowfish-azy/yinling_medical.git |
| 目标分支 | `main` |
| 变更范围 | `3cca733..6060c0f` |
| 涉及提交 | `df41548`、`cc7f9a1`、`760afa3`、`2e6c037`、`6060c0f` |
| 当前 HEAD | `6060c0f` |
| 同步状态 | 本地与 `github/main` 一致，工作区 `CLEAN` |
| 变更规模 | 46 个文件，+4,380 / -33 行 |

---

## 一、变更概述

本次推送在既有"银铃药守"平台基础上新增三块能力，并配套补充测试与评测基线：

1. **用药方案版本化**：每次计划变更生成历史快照，支持版本列表、指定版本查询与任意两版差异对比，为"谁改了什么、何时生效"提供可追溯依据；
2. **知识证据分级**：知识检索命中按 A/B/C 标注来源权威性与复核状态，智能体证据链汇总级别，安全闸门据此约束高风险用药表述；
3. **OCR 结构化识别**：在原有整图文字识别之外，增加文档分类、字段抽取、版面分析、文本清洗，输出带坐标与置信度的结构化结果。

本次变更**未修改** `pom.xml`、`ylysh-web/package.json` 与锁文件，即无第三方依赖版本变更；未对生产服务器执行部署或重启。

---

## 二、优化内容明细

### 2.1 模块一：用药方案版本化

**业务影响范围**：家属端/管理端的用药计划管理、服药提醒与剂量任务生成链路。

| 变更点 | 类型 | 具体内容 | 业务影响 |
| --- | --- | --- | --- |
| 数据库迁移 V32 | 结构变更 | `V32__medication_plan_versioning.sql`：`medication_plan` 增加版本号与生效区间字段；新建 `medication_plan_version` 历史快照表 | 老数据可通过回填脚本升级；需先执行迁移再发布后端 |
| 回滚脚本 | 新增 | `docs/db/rollback/U32__medication_plan_versioning_rollback.sql` | Flyway 社区版无 undo 迁移，回滚需人工执行该脚本 |
| 实体与映射 | 新增 | `MedicationPlanVersion` 实体、`MedicationPlanVersionMapper`；`MedicationPlan` 增加版本字段 | ORM 层支持版本读写 |
| 服务实现 | 修改 | `MedicationPlanServiceImpl` 保存时自动生成下一版本快照；`MedicationPlanService` 接口扩展 | 现有调用方无需改动，新增行为默认生效 |
| 版本对比服务 | 新增 | `MedicationPlanVersionDiff`：逐项比较剂量、频次、时间窗、状态等字段 | 支撑"改前 vs 改后"可读差异 |
| 接口调整 | 新增 | `GET /api/medication-plan/{id}/versions`、`GET /api/medication-plan/{id}/versions/{version}`、`POST /api/medication-plan/{id}/versions/compare` | 均为只读或对比接口，不改变原计划 CRUD 语义 |

兼容性说明：原 `/api/medication-plan/**` 计划接口保持不变；新增接口仅在被调用时读取新表，未升级库环境的旧后端不受影响（但不建议使用旧后端访问新库结构）。

### 2.2 模块二：知识证据分级与安全闸门

**业务影响范围**：智能体回答、知识库检索、家属端/社区端的知识展示。

| 变更点 | 类型 | 具体内容 | 业务影响 |
| --- | --- | --- | --- |
| 证据分级枚举 | 新增 | `service/knowledge/KnowledgeEvidenceGrade`：A（权威指南/说明书）、B（机构共识/教材）、C（经验性内容），附等级判定与理由说明 | 为证据强度提供统一口径 |
| 检索透出 | 修改 | `CareKnowledgeService` 命中结果携带证据级别与依据说明 | 前端与接口可展示"依据强度" |
| 证据链汇总 | 修改 | `AgentEvidenceChain` 汇总最高级别与 A/B/C 各级数量 | 回答可声明"基于 N 条依据，其中 A 级 M 条" |
| 安全闸门升级 | 修改 | `AnswerSafetyGuard` v1.2：仅 C 级或无依据时，禁止输出补服、加减量、停药类建议，并区分"无依据"与"C 级证据不足"两类提示 | 降低无依据医疗建议风险，属合规增强 |

### 2.3 模块三：OCR 结构化识别

**业务影响范围**：药盒/单据拍照识别入口，管理端与家属端 OCR 调试。

| 变更点 | 类型 | 具体内容 | 业务影响 |
| --- | --- | --- | --- |
| 结构化引擎 | 新增 | `service/ocr/` 下 7 个类：`OcrStructureService`、`OcrStructuredDocument`、`OcrTextBlock`、`OcrDocumentClassifier`、`OcrFieldExtractor`、`OcrLayoutAnalyzer`、`OcrTextCleaner` | 将整图文字升级为"分类 + 字段 + 版面 + 清洗"流水线 |
| 接口调整 | 新增 | `POST /api/ocr/structured`，返回文档类别、字段键值、文本块坐标与置信度 | 供后续自动建档/核对使用 |
| 原接口保留 | 兼容 | `POST /api/ocr` 行为不变，内部复用清洗逻辑 | 现有调用方零改造 |
| 适配层 | 修改 | `HuaweiOcrService` 返回结构扩展以承载坐标信息 | 未配置华为云时走本地规则分支 |

### 2.4 模块四：测试与评测基线

**业务影响范围**：研发质量保障，不直接影响线上功能。

| 变更点 | 类型 | 具体内容 |
| --- | --- | --- |
| 新增测试类 | 新增 12 个 | 覆盖版本化、证据分级、OCR 结构化与边界用例（另含 1 个改造后的路由测试） |
| 基线刷新 | 更新 | `docs/evaluation/baseline-report.md/json`、对抗性评测报告等 8 份文档 |

### 2.5 依赖与配置变更

| 项目 | 结论 |
| --- | --- |
| Maven 依赖（`pom.xml`） | 无变更 |
| 前端依赖（`package.json`/lock） | 无变更 |
| 新增环境变量 | 无 |
| 新增配置项 | 无（V32 迁移沿用既有数据源配置） |

---

## 三、测试验证结果

### 3.1 测试执行概况

| 项目 | 结果 |
| --- | --- |
| 构建命令 | `mvn -B test`（JDK 17 / Spring Boot 3.3.5） |
| 执行结果 | 退出码 0，BUILD SUCCESS |
| 用例总数 | 838 |
| 失败 / 错误 | 0 / 0 |
| 跳过 | 2（依赖外部云凭证的集成用例，未配置时按设计跳过） |
| Surefire 报告 | 132 份报告文件 |
| 通过率 | 100%（已执行用例口径）；含跳过用例口径为 99.76% |

> 说明：一次编译报错与一次构建退出码异常均发生在并发写入的中间态（`HuaweiOcrServiceTest`、`OcrStructureService` 正在编辑），复测后 BUILD SUCCESS，非最终代码缺陷。

### 3.2 测试类型与覆盖范围

| 测试类型 | 覆盖内容 | 代表用例 |
| --- | --- | --- |
| 单元测试 | 版本快照生成与版本号递增、版本差异字段比对、证据分级判定、安全闸门规则、OCR 分类/抽取/版面/清洗 | `MedicationPlanVersioningServiceTest`、`MedicationPlanVersionDiffTest`、`KnowledgeEvidenceGradeTest`、`OcrDocumentClassifierTest`、`OcrFieldExtractorTest`、`OcrLayoutAnalyzerTest`、`OcrTextCleanerTest` |
| 控制器层测试 | 新增版本接口路由、参数与响应结构、OCR 结构化入口 | `OcrControllerTest` |
| 服务路由测试 | OCR 结构化在不同配置下的分流 | `OcrStructureServiceRoutingTest` |
| 边界值/异常测试 | 空文本、空行、异常置信度、缺字段、重复版本、越权访问 | `OcrHelperEdgeCaseTest`、`HuaweiOcrServiceTest`、`AuthPathExclusionTest` |
| 准确性验证 | OCR 结构化抽取结果与预期字段的匹配度 | `OcrStructuredAccuracyTest` |
| JSON 契约测试 | 结构化返回结构的稳定性 | `OcrStructuredDocumentJsonTest` |
| 回归测试 | 全量 836 个既有用例（含登录鉴权、用药计划、紧急事件、审计等） | 全套 Surefire |

### 3.3 关键用例结果

| 场景 | 预期 | 实测 |
| --- | --- | --- |
| 首次保存计划生成版本 1 快照 | 版本号自增且快照落库 | 通过 |
| 相同计划重复保存不产生冗余版本 | 无变化时不新增 | 通过 |
| 两版剂量不同时 compare 返回差异项 | 明确列出变化字段 | 通过 |
| C 级证据请求补服建议 | 拒绝并提示证据不足 | 通过 |
| 无证据请求停药建议 | 拒绝并提示无依据 | 通过 |
| A 级证据允许给出规范表述 | 正常回答并标注依据 | 通过 |
| OCR 上传空文件/异常图片 | 友好报错，不抛出堆栈 | 通过 |
| OCR 结构化字段抽取 | 返回分类与键值 | 通过 |
| 既有 `/api/ocr` 调用 | 行为不变 | 通过 |

### 3.4 未覆盖场景说明

1. **真实华为云凭证链路**：SIS/OCR/Moderation 的真实调用依赖 AK/SK 与环境变量，本次以 Mock 与降级路径覆盖，未做真云联调；
2. **大规模并发写入版本表**：未做压测；
3. **跨版本数据修复**：未构造损坏数据的修复演练；
4. **前端页面交互回归**：本轮仅后端测试，前端构建产物未重新执行视觉回归；
5. **生产灰度**：未在生产环境灰度发布，版本接口真实流量表现待上线观察。

---

## 四、回滚方案

### 4.1 回滚触发条件

出现以下任一情况时启动回滚：

1. V32 迁移执行后服务启动报错（如字段缺失、SQL 方言不兼容）；
2. 版本快照写入导致计划保存明显变慢或失败率上升；
3. 新接口返回异常（5xx）或被越权访问；
4. 证据分级/安全闸门误拦正常回答，影响核心问答可用性；
5. OCR 结构化接口响应超时或异常。

### 4.2 回滚前置检查

```bash
cd /path/to/yinling-medguard
git fetch github main
git status --porcelain=v1        # 应为 CLEAN
git log --oneline -5             # 确认当前提交
```

备份数据（必须）：

```bash
mysqldump -h<DB_HOST> -u<USER> -p <DB_NAME> \
  medication_plan medication_plan_version > backup_before_rollback.sql
```

### 4.3 标准回滚步骤（保留历史，推荐）

```bash
# 1) 按提交倒序回滚（先回滚后提交）
git revert --no-edit 6060c0f   # feat: 增强 OCR 结构化服务
git revert --no-edit 2e6c037   # docs: 刷新对抗性评测报告
git revert --no-edit 760afa3   # test: 补充边界用例
git revert --no-edit cc7f9a1   # test: structureText 用例
git revert --no-edit df41548   # feat: 版本化/证据分级/OCR 结构化

# 2) 推送
git -c http.proxy=http://127.0.0.1:7890 \
    -c https.proxy=http://127.0.0.1:7890 \
    push github main

# 3) 数据库结构回滚（仅在需要彻底移除 V32 时执行）
mysql -h<DB_HOST> -u<USER> -p <DB_NAME> \
  < docs/db/rollback/U32__medication_plan_versioning_rollback.sql

# 4) 应用发布回滚
#    - 若使用 Compose：docker compose up -d --build（回退到上一镜像标签）
#    - 若使用 K8s：kubectl rollout undo deployment/yinling-api -n <namespace>
```

### 4.4 仅回滚功能开关（影响最小，优先尝试）

新功能均可在不改库的前提下停用：

- 版本化/对比接口：网关或 Nginx 屏蔽 `/api/medication-plan/*/versions*`；
- OCR 结构化：Nginx 屏蔽 `/backend/api/ocr/structured`；
- 证据分级提示：通过配置将闸门降级为仅告警（若部署侧支持开关）。

### 4.5 回滚后验证要点

1. `git rev-parse HEAD` 与 `git rev-parse github/main` 一致；
2. `mvn -B test` 退出码 0；
3. 健康检查：`curl http://127.0.0.1/backend/actuator/health` 返回 `{"status":"UP"}`；
4. 计划保存可用：家属端修改一次用药计划并确认生效；
5. 版本接口已不可用（回滚完成标志）：访问应返回 404/被网关拦截；
6. 首页与智能体对话正常；
7. 数据完整性：`medication_plan` 记录数与回滚前一致，无孤儿快照。

### 4.6 回滚失败应急处理

| 场景 | 应急动作 |
| --- | --- |
| `git revert` 冲突 | `git revert --abort`，改用 `git checkout 3cca733 -- <路径>` 精准回退受影响文件 |
| 迁移回滚脚本报错 | 停止执行，恢复 `backup_before_rollback.sql`：`mysql ... < backup_before_rollback.sql` |
| 服务启动失败 | 保留现场日志（`logs/app.log`），回滚到上一可用镜像并重启容器 |
| 生产不可用且无法定位 | 立即执行 Nginx/网关层降级，关闭新版本接口入口，通知负责人；必要时临时下线写操作入口 |
| 推送被拒（远端有他人提交） | `git pull --rebase github main` 后重试，禁止强制推送 |

### 4.7 回滚影响评估

- 代码回滚为新增功能回退，不删除历史数据；
- 数据库回滚会移除 `medication_plan_version` 表及相关字段，**必须先备份**；
- 回滚期间建议暂停计划批量导入与 OCR 结构化调用。

---

## 五、发布审批要点

| 项目 | 内容 |
| --- | --- |
| 是否需要停机 | 不需要；建议低峰发布 |
| 上线顺序 | ① 执行 V32 迁移 → ② 发布后端 → ③ 验证接口 → ④ 开放前端入口 |
| 观察指标 | 计划保存耗时、版本表写入量、OCR 结构化成功率、智能体回答拦截率 |
| 观察时长 | 发布后至少 30 分钟重点观察，24 小时内保持可回滚状态 |
| 审批结论 | 待评审 |

---

## 附录：校验信息

| 项目 | 值 |
| --- | --- |
| 变更起点 | `3cca733` |
| 当前 HEAD | `6060c0f` |
| 变更文件数 | 46 |
| 新增测试类 | 12 |
| 测试总量 | 838（失败 0、错误 0、跳过 2） |
| 依赖变更 | 无 |
| 生产部署 | 未执行 |
