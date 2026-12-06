# 银铃药守 2.0 逐文件、逐模块改造任务清单

- 基线：仓库 `HEAD = 7a33cf5`；生产 Flyway `31`；P0 基线未关闭
- 依据：《银铃药守 2.0 总体技术方案》《P0 差距矩阵》《Release Manifest》
- 原则：**不推翻重写、不新增无职责 Agent、不把设计方案当成已完成功能**
- 前置：P0 未关闭前，不启动 P1/P2 的新功能开发；V32 未上生产前，不新增 V33+

## 一、现状映射

| 2.0 层 | 现有代码/模块 | 已有能力 | 主要缺口 | 对应任务 |
| --- | --- | --- | --- | --- |
| 多端交互 | `ylysh-web/src` | 老人/家属/社区/管理端页面 | OCR 确认、用药时间线、事件看板、知识审核页 | F-01 |
| 多模态感知 | `HuaweiOcrService`、`service/ocr/*` | 五类 OCR 分类器、字段、置信度 | 字段确认队列、药品标准化、真实药盒集 | M-02 |
| 患者事实 | `MedicationPlan`、`DoseTask`、`DoseLedger`、`VoiceRecord` | 计划、剂次、状态机、语音记录 | 统一 `MedicationEvent`、来源/核验分级 | M-01 |
| 医学知识 | `CareKnowledgeService`、`KnowledgeEvidenceGrade`、`KnowledgeIndex`、`KnowledgeLexicon` | 检索、A/B/C 证据等级、词表 | 知识审核状态、来源版本、药品图谱 | K-01/K-02 |
| 双源 RAG | `AgentEvidenceChain`、`LlmClientService` | 证据链、知识引用 | 患者事实检索、冲突检测、Reranker | R-01/R-02 |
| 风险评估 | `RiskScoringService`、`RiskModelService`、`DepthService`、`UncertaintyQuantifierTest` | 风险分、特征、部分不确定性 | 统一风险结果、缺失/冲突、校准与外部验证 | E-01/E-02 |
| Agent 编排 | `CareAgentService`、`AgentWorkflowService`、`AgentToolRegistry`、`AgentToolCallGuard`、`AgentRiskPolicy` | 工具注册、权限闸门、降级、轨迹 | 工具权限矩阵、超时/重试/幂等、人工接管 | A-01/A-02 |
| 协同处置 | `AgentCareTask`、`CommunityWorkOrder`、`CommunityWorkOrderEvent`、`AgentEscalation` | 工单、事件、升级 | 统一风险事件状态机、SLA、结局回填 | C-01/C-02 |
| 科研评测 | `AgentGoldenSet`、`BaselineEvaluationTest`、`ModelEvaluationService`、`ModelVersion`、`EdaEvalRun` | 黄金集、基线评测、模型版本 | 数据集版本、消融、外部验证、评测记录表 | V-01 |
| 部署安全 | `docker-compose.yml`、`nginx.conf`、`security/kms/*` | Compose、KMS Provider、权限脚本 | HTTPS、生产 KMS、最小权限落地、告警 | O-01 |
| 适老化交互 | `ylysh-web/src` 老人端页面 | 基础页面与语音入口 | 三模式、防误触、撤销、无障碍、断网恢复 | U-01 |
| 数据授权 | `FamilyElder`、`FamilyElderService`、`AuthInterceptor` | 绑定关系、主联系人、只读成员 | 按老人/数据/操作授权、期限、撤回、访问审计 | D-01 |
| 隐私治理 | `AuditLog`、`AuditController`、`security/kms/*` | 操作审计、密钥抽象 | 敏感字段加密、保留期限、删除证明、测试脱敏 | G-01 |
| 可观测性 | `@Observed`、Actuator/Micrometer | 部分指标埋点 | Prometheus/Grafana/OTel/Loki、关键业务指标 | OBS-01 |
| 时序风险 | `RiskScoringService`、`MedicationEvent` | 单次风险评分、事件模型 | 连续漏服、重复录入、旧计划提醒等序列规则 | E-03 |
| 知识质量 | `KnowledgeGap`、`KnowledgeMastery`、`KnowledgeIndex` | 缺口记录与检索 | 导入、去重、冲突、过期、回滚、检索评估 | K-03 |
| 图谱可视化 | `DrugKnowledgeService`、`MedicationGraphComposer` | 药品关系查询 | 前端图谱与证据标注 | K-04 |
| 用户研究 | `docs/evaluation/*` | 模型评测与基线报告 | 真实用户任务测试与可用性指标 | V-02 |

**结论：2.0 的大部分“新模块”已有半成品或可复用组件，优先扩展，不重复造。**

## 二、任务总表

| 任务ID | 优先级 | 任务 | 阶段 | 依赖 | 交付判定 |
| --- | --- | --- | --- | --- | --- |
| O-01 | P0 | 关闭 P0 安全与合规阻断 | 0 | 无 | P0 检查表无 FAIL |
| M-01 | P0 | 用药事实事件模型 | 1 | O-01、V32 上线 | 五类来源可区分、可审计 |
| M-02 | P0 | OCR 字段确认与药品标准化 | 1 | O-01 | 低置信度 100% 入队；准确率 ≥95% |
| K-01 | P1 | 知识来源与审核状态 | 2 | M-01 | 每条知识可追溯来源/审核 |
| K-02 | P1 | 药品知识图谱扩展 | 2 | K-01 | 药品-成分-禁忌-相互作用可查询 |
| R-01 | P1 | 双源证据检索 | 2 | M-01、K-01 | 患者事实 + 医学知识双证据集 |
| R-02 | P1 | 证据冲突与 Reranker | 2 | R-01 | 冲突可识别、引用可回溯 |
| E-01 | P1 | 风险结果与不确定性 | 3 | M-01、R-01 | 缺失/冲突/人工复核字段完整 |
| E-02 | P2 | 风险校准与外部验证 | 5 | E-01 | 校准、亚组、外部验证报告 |
| A-01 | P1 | Agent 工作流与权限矩阵 | 3 | E-01 | 高风险操作 0 越权 |
| A-02 | P1 | 工具超时/重试/幂等/接管 | 3 | A-01 | 故障注入通过 |
| C-01 | P1 | 风险事件状态机 | 4 | E-01、A-01 | 状态流转与超时升级可测 |
| C-02 | P1 | 协同处置 SLA 与结局回填 | 4 | C-01 | 确认率/处置率可统计 |
| U-01 | P0 | 适老化交互与防误触 | 1 | O-01、F-01 | 三模式可用；误触可恢复；axe 严重问题 0 |
| D-01 | P0 | 家庭照护授权与访问审计 | 1/2 | O-01 | 按老人/数据/操作授权；访问全审计 |
| G-01 | P0 | 隐私保护与数据治理 | 0/1 | O-01 | 加密、保留期限、删除证明、脱敏 |
| OBS-01 | P1 | 系统可观测性 | 2 | O-01 | 关键指标可采、告警可触发 |
| E-03 | P1 | 用药事件序列风险分析 | 3 | M-01、E-01 | 序列规则可解释、只提示复核 |
| K-03 | P1 | 医学知识质量管理 | 2 | K-01 | 来源/审核/冲突/过期可管理 |
| K-04 | P2 | 药品知识图谱可视化 | 4 | K-02 | 关系带来源与证据等级 |
| V-02 | P2 | 真实用户任务测试 | 5 | U-01、F-01 | 报告含样本、成功率、误触率、时长 |
| D-02 | P2 | FHIR 映射预研 | 2 | D-01 | 字段映射报告，不替换现有模型 |
| V-01 | P2 | 科研评测与消融平台 | 5 | M-02、R-02、E-02 | 数据集/指标/消融可复现 |
| F-01 | P0/P1 | 前端确认、时间线、事件看板 | 1/4 | M-02、M-01、C-01 | 核心页面可用 |

> `U-01`、`D-01`、`G-01` 为新增 P0 项，须先评审纳入 `P0-CHECKLIST.md` 后再执行；P0 未关闭前只做设计与验收用例，不写实现。其余新增任务沿用“P0 关闭后再启动”的既有门禁。

## 三、逐任务落地方案

### O-01 生产安全整改（P0，阶段 0）

**复用**：`docs/p0-baseline/*`、`docs/security/kms-*`、`scripts/db-least-privilege.sql`、`scripts/apply-db-least-privilege.ps1`

**待办**：

1. HTTPS：`nginx.conf` 增加 443、证书、80 跳转、HSTS；依赖域名/备案。
2. KMS：按 `docs/security/kms-resource-request-template-2026-12-05.md` 开通，切换 `KmsSecretProvider` 到 `JwtUtil`/数据源。
3. DB：配置 `SPRING_FLYWAY_USER/PASSWORD`，预发执行权限脚本，生产变更窗口落地。
4. 告警、备份恢复、worker 部署。
5. 更新 `RELEASE_MANIFEST.md`、`P0-GAP-MATRIX.md`、`FEATURE-STATUS.md`。

**验收**：`P0-CHECKLIST.md` 无 FAIL；`docker inspect` 无明文密钥；HTTPS A 级以上；恢复演练通过。

### M-01 用药事实事件模型（P0，阶段 1）

> **当前状态（2026-12-06）**：代码、32 条定向测试、894 条全量回归、V33/U33、规范与改造报告已完成；V33 未在 MySQL/生产执行，生产仍为 Flyway 31，须等 V32 生产验证。

**现有文件**：

- `entity/DoseTask.java`、`service/DoseLedger.java`、`service/DoseTaskService.java`
- `entity/MedicationPlan.java`、`entity/MedicationPlanVersion.java`
- `entity/VoiceRecord.java`、`entity/IotEvent.java`
- `src/main/resources/db/migration/V32__medication_plan_versioning.sql`

**新增文件**：

- `entity/MedicationEvent.java`
- `mapper/MedicationEventMapper.java`
- `service/MedicationEventService.java`
- `controller/MedicationEventController.java`
- `src/main/resources/db/migration/V33__medication_event.sql`
- `src/test/java/com/example/ylysh/service/MedicationEventStateMachineTest.java`
- `src/test/java/com/example/ylysh/service/MedicationEventSourceTest.java`

**模型要求**：

- `eventType`：`ORDER_CREATED/PLAN_CREATED/REMINDER_SENT/PATIENT_REPORTED_TAKEN/FAMILY_CONFIRMED/DEVICE_OPENED/MISSED_DOSE_CONFIRMED/DOSE_SKIPPED/DOSE_CANCELLED`
- `sourceType`：`DOCTOR_ORDER/SYSTEM_PLAN/PATIENT_SELF_REPORT/FAMILY_CONFIRM/DEVICE_EVENT/CARE_WORKER`
- `verificationStatus`：`UNVERIFIED/VERIFIED/REJECTED`
- 保留 `sourceId`、`operatorId`、`confidence`、`createdAt`
- 只追加，不覆盖历史；纠正用新事件 + `supersedesEventId`

**验收**：

- 医嘱、计划、自述、确认、设备事件五类分别可查；
- 同一剂次可回放完整事件序列；
- 自述未被家属确认时不得显示为“已服药”；
- 设备开盒不得等同于吞服；
- V33 仅在 V32 生产验证后执行。

### M-02 OCR 字段确认与药品标准化（P0，阶段 1）

> **当前状态（2026-12-06）**：后端服务、V36/U36、识别/确认/标准化接口、前端 `OcrConfirmView` 与 4 组单元测试已完成；全量后端测试与前端构建通过。V36 未在 MySQL/生产执行，生产仍为 Flyway 31，须等 V32/V33 生产验证后按迁移窗口推进；真实药盒评测集与逐字段准确率仍待补测。

**现有文件**：

- `service/ocr/OcrStructureService.java`、`OcrFieldExtractor.java`、`OcrStructuredDocument.java`
- `service/ocr/classifier/*`：五类分类器
- `controller/OcrController.java`
- `entity/DrugMaster.java`、`service/DrugAdminService.java`

**新增文件**：

- `entity/OcrFieldConfirmation.java`、`mapper/OcrFieldConfirmationMapper.java`
- `service/OcrFieldConfirmationService.java`
- `controller/OcrConfirmationController.java`
- `src/main/resources/db/migration/V36__ocr_field_confirmation.sql`
- 前端：`ylysh-web/src/views/ocr/OcrConfirmView.vue`
- 测试：`OcrFieldConfirmationServiceTest`、`OcrConfirmationControllerTest`、`OcrDrugStandardizationTest`

**规则**：

- 阈值配置：`care.ocr.confidence.auto-accept=0.90`、`review=0.75`；
- 低于 review 的字段 100% 入队；
- 人工修正保留原值、修正值、操作人、时间、原图区域；
- OCR 确认后仍需用户显式“创建/启用计划”；
- 药品标准化优先匹配 `DrugMaster`，匹配失败标记 `UNSTANDARDIZED`，不猜通用名。

**验收**：

- 真实药盒集 ≥50 张/类，字段准确率 ≥95%；
- 低置信度漏入队 = 0；
- 未确认字段不得进入有效计划；
- 既有五类 OCR 回归 0 差异。

### K-01 知识来源与审核状态（P1，阶段 2）

**现有文件**：

- `service/CareKnowledgeService.java`、`service/knowledge/KnowledgeEvidenceGrade.java`
- `service/knowledge/KnowledgeIndex.java`、`KnowledgeLexicon.java`
- `entity/KnowledgeGap.java`、`entity/KnowledgeMastery.java`、`entity/KnowledgeAnswerLog.java`

**新增/改造**：

- `entity/MedicalKnowledge.java`、`entity/KnowledgeReview.java`
- `mapper/MedicalKnowledgeMapper.java`、`KnowledgeReviewMapper.java`
- `service/KnowledgeReviewService.java`
- `src/main/resources/db/migration/V35__knowledge_review.sql`
- 测试：`KnowledgeReviewStateTest`、`KnowledgeSourceTraceTest`

**规则**：

- 状态：`DRAFT → PENDING_REVIEW → APPROVED → DEPRECATED`
- 每条知识记录来源、版本、发布日期、审核人、审核日期、适用范围；
- 未 `APPROVED` 的知识不得作为高风险建议唯一依据；
- 与现有 A/B/C 证据等级映射，不另起一套等级。

### K-02 药品知识图谱扩展（P1，阶段 2）

**现有文件**：

- `entity/DrugMaster.java`、`service/DrugKnowledgeService.java`、`service/DrugInteractionService.java`
- `agent/MedicationGraphComposer.java`、`src/test/java/com/example/ylysh/kg/DrugLibraryQueryTest.java`

**建议**：

- 先用 MySQL 邻接表实现药品-成分-适应证-禁忌-相互作用，不引入 Neo4j；
- 新增 `drug_ingredient`、`drug_relation` 表（V35 或 V36，按迁移节奏）；
- 查询结果必须带来源与证据等级；
- 图谱只做知识关联，不做诊断或剂量计算。

**验收**：

- 给定药品可返回成分、禁忌、相互作用及来源；
- 冲突关系标记 `CONFLICT`，不自动裁决；
- 查询 P95 ≤100ms（本地数据量基线）。

### R-01 双源证据检索（P1，阶段 2）

**现有文件**：

- `agent/AgentEvidenceChain.java`、`service/CareKnowledgeService.java`
- `service/knowledge/KnowledgeIndex.java`、`service/LlmClientService.java`

**新增**：

- `service/evidence/PatientFactRetriever.java`
- `service/evidence/DualSourceEvidenceService.java`
- `service/evidence/EvidenceSet.java`
- 测试：`DualSourceEvidenceServiceTest`、`PatientFactRetrieverTest`

**流程**：

1. 患者事实检索：当前计划、历史事件、过敏、病史、检查、照片；
2. 医学知识检索：说明书、指南、图谱、审核知识；
3. 证据标准化：来源、版本、时间、适用范围；
4. 冲突检测与缺失判断；
5. 交给 Agent 生成带引用回答或转人工。

**验收**：

- 回答中的每条结论可映射到患者事实或医学知识；
- 缺患者事实时明确澄清，不用通用知识代替个体事实；
- 证据不足时拒答/转人工，不编造。

### R-02 证据冲突与 Reranker（P1，阶段 2）

**新增**：

- `service/evidence/EvidenceConflictDetector.java`
- `service/evidence/EvidenceReranker.java`（可先规则+模型打分）
- 测试：`EvidenceConflictDetectorTest`、`EvidenceRerankerTest`

**规则**：

- 冲突类型：来源冲突、时间冲突、患者适用性冲突、剂量/规格冲突；
- 冲突不自动选一个“正确答案”，标记 `conflictingEvidence` 并升级人工；
- Reranker 只影响排序，不改变证据等级。

### E-01 风险结果与不确定性（P1，阶段 3）

**现有文件**：

- `service/RiskScoringService.java`、`service/RiskModelService.java`
- `service/DepthService.java`、`src/test/java/com/example/ylysh/depth/UncertaintyQuantifierTest.java`
- `entity/ModelVersion.java`

**改造**：

- 统一风险结果 DTO：`riskLevel/riskScore/confidence/evidenceSufficiency/triggeredRules/missingInformation/conflictingEvidence/requiresHumanReview/decisionStatus`；
- 缺失特征标记 `UNKNOWN`，不得填 0；
- 新增 `risk_assessment` 表（V36），保存输入快照、模型版本、证据、人工复核；
- 规则引擎与模型结果分开记录，冲突时升级。

**验收**：

- 缺失数据不会降低风险分；
- 高风险但证据不足时必须 `requiresHumanReview=true`；
- 模型不输出诊断、处方、剂量调整。

### E-02 风险校准与外部验证（P2，阶段 5）

**现有**：`ModelEvaluationService`、`ModelDriftService`、`EffectAnalysisService`

**新增**：

- 评估脚本/测试：按患者维度切分、Brier/ECE、敏感度/特异度、亚组、外部验证；
- `evaluation_record` 表（V38）；
- 报告归档到 `docs/evaluation/`。

**验收**：

- 报告包含数据集版本、切分方式、置信区间；
- 明确观察性研究与临床有效性的边界；
- 不对外承诺未验证的临床效果。

### A-01 Agent 工作流与权限矩阵（P1，阶段 3）

**现有**：

- `agent/AgentWorkflowService.java`、`AgentToolRegistry.java`、`AgentToolCallGuard.java`
- `AgentRiskPolicy.java`、`AgentEscalation.java`、`AgentTrajectory.java`
- `AgentPendingActionService.java`

**改造**：

- 新增 `docs/agent/TOOL_PERMISSION_MATRIX.md`；
- 工具分级：只读 / 低风险写 / 高风险写 / 禁止；
- 高风险写（剂量、停药、换药）永久禁止自动执行；
- 状态机：`IDLE → PLANNING → TOOL_CALL → VERIFY → ANSWER / PENDING_CONFIRM / ESCALATE`；
- 全程写 `agent_execution_log`。

**验收**：

- 越权工具调用 0；
- 高风险请求 100% 进入人工确认或拒答；
- 轨迹可回放。

### A-02 工具超时/重试/幂等/接管（P1，阶段 3）

**改造**：

- 为 `AgentTool` 增加 timeout、retryable、idempotencyKey；
- `AgentToolCallGuard` 增加超时、重试上限、熔断；
- 失败后进入 `AgentEscalation`，不重复执行写操作；
- 补故障注入测试：超时、500、重复回调、并发确认。

**验收**：

- 单工具超时不拖垮整轮；
- 写操作重复回调只执行一次；
- 人工接管可恢复上下文。

### C-01 风险事件状态机（P1，阶段 4）

**现有**：

- `entity/AgentAlert.java`、`EmergencyEvent.java`、`CommunityWorkOrder.java`
- `CommunityWorkOrderEvent.java`、`AgentCareTask.java`、`AgentEscalation.java`

**建议**：

- 新增 `entity/RiskEvent.java` 或扩展 `AgentAlert`，统一状态：
  `CREATED → NOTIFIED → ACKNOWLEDGED → ASSIGNED → PROCESSING → RESOLVED → ARCHIVED`
- 异常状态：`REJECTED/EXPIRED/ESCALATED/CANCELLED`
- 每次流转记录操作人、时间、前后状态、说明、证据、SLA；
- 迁移 V37。

**验收**：

- 非法流转拒绝；
- 超时自动升级；
- 事件时间线可回放；
- 与现有工单/通知兼容，不重复建两张工单。

### C-02 协同处置 SLA 与结局回填（P1，阶段 4）

**改造**：

- `AgentCareTaskService`、`CommunityWorkOrderService` 增加 SLA 字段与超时任务；
- 结局字段：`outcomeType/outcomeNote/closedBy/closedAt`；
- 指标：通知成功率、确认率、处置完成率、平均响应时间；
- 测试：`CareEventSlaTest`、`CareOutcomeTest`。

**验收**：

- 从风险发现到归档全链路可跑通；
- 指标可按时间/社区/风险等级统计；
- 结局缺失不允许归档。

### V-01 科研评测与消融平台（P2，阶段 5）

**现有**：

- `agent/AgentGoldenSet.java`、`evaluation/BaselineEvaluationTest.java`、`P1FixtureTest.java`
- `agent/HallucinationSet.java`、`FactConsistencySet.java`
- `service/AgentEvaluationService.java`、`ModelEvaluationService.java`
- `entity/ModelVersion.java`、`EdaEvalRun.java`

**新增**：

- `docs/evaluation/DATASET_SPEC.md`、`EVALUATION_PROTOCOL.md`、`ABLATION_STUDY.md`
- `entity/EvaluationRecord.java` + mapper + `V38__evaluation_record.sql`
- 数据集版本清单与脱敏规则；
- 消融实验：去知识图谱、去患者事实、去 Reranker、去不确定性、单 Agent vs 工作流、规则 vs 规则+模型。

**验收**：

- 固定数据集版本、固定切分、固定模型版本；
- 报告含完整指标、错误案例、置信区间；
- 结果可由脚本复现。

### F-01 前端页面（P0/P1）

**新增/改造**：

- OCR 字段确认页：原图定位、逐字段置信度、修正、提交；
- 用药事实时间线：医嘱/计划/自述/确认/设备事件分色展示；
- 风险事件看板：状态、SLA、责任人、处置记录；
- 知识审核页：待审/已审/废弃、来源、证据等级；
- 权限：老人/家属/社区/管理员菜单与接口双重校验。

**验收**：

- 核心页面可用，空态/错误态明确；
- 不展示未确认字段为“已确认”；
- 前端测试与构建通过。

## 四、数据库迁移规划

| 版本 | 内容 | 前置 | 回滚 |
| --- | --- | --- | --- |
| V32 | 用药计划版本化（已有） | 生产备份 | U32 |
| V33 | `medication_event` 事件表 | V32 生产验证 | U33 |
| V36 | `ocr_field_confirmation` | V33 或独立 | U36 |
| V35 | `medical_knowledge` / `knowledge_review` | K-01 评审 | U35 |
| V36 | `risk_assessment` | E-01 设计评审 | U36 |
| V37 | `risk_event` / 状态流转 | C-01 设计评审 | U37 |
| V38 | `evaluation_record` | V-01 | U38 |
| V39 | `caregiver_authorization` / `data_access_log` | D-01 设计评审、V38 之后 | U39 |

规则：一次迁移只做一件事；必须有回滚脚本；生产执行前全量备份；迁移账号使用 `ylysh_flyway`。V39 起为新增方向预留，不得在 V33～V38 未验证前抢跑。

## 五、阶段计划

| 阶段 | 时间 | 目标 | 关键交付 | 出口 |
| --- | --- | --- | --- | --- |
| 0 | 2026-12-07～12-29 | P0 关闭 | HTTPS、KMS、权限、隐私、OCR 确认设计 | P0 检查表无 FAIL |
| 1 | 2027-01-04～01-22 | 用药事实 + OCR 确认 | M-01、M-02、V33/V36、前端确认页 | 五类事实可追溯；准确率 ≥95% |
| 2 | 2027-01-18～02-12 | 知识与双源 RAG | K-01/K-02、R-01/R-02、V35 | 双证据回答可追溯；冲突可识别 |
| 3 | 2027-02-01～02-26 | 风险与 Agent 安全 | E-01、A-01/A-02、V36 | 越权 0；不确定性字段完整 |
| 4 | 2027-02-15～03-12 | 协同闭环 | C-01/C-02、V37、事件看板 | 风险→处置→归档跑通 |
| 5 | 2027-03-01～03-31 | 科研验证 | E-02、V-01、V38、报告 | 数据集/消融/外部验证可复现 |

阶段可并行，但 **阶段 1 的 V33 必须等 V32 生产验证**；**阶段 5 不得用演示数据替代测试集**。

## 六、验收指标（目标值，非现有成绩）

| 方向 | 指标 | 目标 | 证据 |
| --- | --- | --- | --- |
| 用药事实 | 五类来源覆盖 | 100% 场景 | 状态机/来源测试 |
| OCR | 字段准确率 | ≥95% | 真实药盒集报告 |
| OCR | 低置信度入队率 | 100% | 队列审计 |
| 药品标准化 | Top-1/Top-5 | 先建基线，再提升 | 标注集 |
| 双源 RAG | Recall@K/MRR/nDCG | 先建基线，再提升 | 检索评测 |
| 证据 | 引用可追溯率 | 100% | 证据链抽查 |
| Agent | 高风险越权 | 0 | 安全测试 |
| 风险 | 敏感度/特异度/ECE | 报告真实值 | 校准报告 |
| 协同 | 确认率/处置率/响应时间 | 先建基线，再提升 | 事件统计 |
| 安全 | P0 阻断项 | 0 | P0 检查表 |

## 七、明确不做

1. 不拆微服务；保持模块化单体。
2. 不新增无明确职责的 Agent。
3. 不让 Agent 开药、改剂量、停药、换药、推算补服剂量。
4. 不用通用医学知识替代患者个体事实。
5. 不用演示数据、单次成功案例证明临床有效。
6. 不在 V32 未验证前堆叠 V33+。
7. 不为答辩先定指标再挑数据。

## 八、2.0 章节与任务追溯

| 2.0 章节 | 任务 |
| --- | --- |
| 3.1 多模态药品识别 | M-02、F-01 |
| 3.2 患者用药事实 | M-01、F-01 |
| 3.3 知识图谱与知识库 | K-01、K-02 |
| 3.4 双源 RAG | R-01、R-02 |
| 3.5 风险与不确定性 | E-01、E-02 |
| 3.6 多智能体协同 | A-01、A-02 |
| 3.7 家属—社区闭环 | C-01、C-02 |
| 3.8 科研评测 | V-01 |
| 新增方向 1 适老化交互 | U-01 |
| 新增方向 2 患者档案与时间轴 | M-01、F-01 |
| 新增方向 3 家庭授权管理 | D-01 |
| 新增方向 4 用药事件关联分析 | E-03 |
| 新增方向 5 医学知识质量 | K-03 |
| 新增方向 6 异常恢复与人工接管 | A-02 |
| 新增方向 7 可观测性 | OBS-01 |
| 新增方向 8 隐私与数据治理 | G-01 |
| 新增方向 9 知识图谱可视化 | K-04 |
| 新增方向 10 真实场景评价 | V-02 |
| 医疗数据标准化预研 | D-02 |
| 4. 数据库与工程 | V33～V38、O-01 |
| 5. 创新点 | R-01、E-01、C-01 |
| 6. 开发路线 | 第五阶段计划 |
| 7. 验收指标 | 第六节 |
| 10. 工程治理 | `docs/architecture`、`docs/release` |

## 九、下一步

1. 先关闭 P0；未关闭前只做设计评审，不写 P1 代码。
2. P0 关闭后，按 M-01 → M-02 → K-01/R-01 → E-01/A-01 → C-01 → V-01 顺序推进。
3. 每个任务必须先写验收用例，再写实现；每个迁移必须有回滚脚本。
4. 每周更新 `FEATURE-STATUS.md` 与 `S0-S1-EXECUTION-REPORT.md`，状态以代码/测试/生产证据为准。

## 十、2026-12-06 增补：优化方向与开源借鉴

> 依据《银铃药守 2.0 优化方向与开源项目调研》。原则不变：先可信数据，再功能扩张；不引入无职责模块；不把预研写成已实现。

### 10.1 新增任务落地方案

**U-01 适老化交互与防误触（P0，阶段 1）**

- 复用：`ylysh-web/src` 老人端、语音入口、现有鉴权。
- 改造：老人/家属/社区三模式；大字体与大触控区；防重复提交；误触识别与撤销；语音操作二次确认；屏幕阅读器与布局重排；断网操作状态恢复；家属远程协助入口。
- 测试：Playwright + axe-core 自动化；老人端核心任务人工可用性测试。
- 验收：核心任务完成率 ≥90%、误触率 ≤5%（小样本基线）；axe 严重问题 0；三种模式前后端双重校验。

**D-01 家庭照护授权与访问审计（P0，阶段 1/2）**

- 复用：`FamilyElder`、`FamilyElderService`、`AuthInterceptor`、`AuditLog`。
- 新增：`entity/CaregiverAuthorization.java`、`entity/DataAccessLog.java`、对应 mapper、`service/CaregiverAuthorizationService.java`、`V39__caregiver_authorization.sql`、`U39`。
- 规则：授权到“老人 + 数据域 + 操作 + 期限”；支持撤回；只读/可确认/可管理分级；社区与医生按授权范围访问；所有读取与写入均审计。
- 验收：越权访问 0；撤回后新请求立即失效；审计可按人/老人/数据域查询。

**G-01 隐私保护与数据治理（P0，阶段 0/1）**

- 复用：KMS Provider、`AuditLog`、备份脚本、`docs/p0-baseline/*`。
- 改造：敏感字段与文件加密；照片/语音/用药/健康记录分域授权；数据保留期限；删除证明；测试数据脱敏；生产与测试隔离；备份恢复演练。
- 验收：生产无明文敏感字段；删除有回执；脱敏脚本可重复执行；恢复演练通过。

**OBS-01 系统可观测性（P1，阶段 2）**

- 复用：`@Observed`、Actuator/Micrometer。
- 改造：Prometheus 指标、Grafana 面板、OpenTelemetry 链路、Loki 日志；覆盖 API、Agent、RAG、OCR、风险引擎、通知、数据库。
- 验收：关键指标可查；通知失败/重复、Agent 失败率、RAG 无结果率、OCR 复核率有面板与告警。

**E-03 用药事件序列风险分析（P1，阶段 3）**

- 复用：`MedicationEvent`、`RiskScoringService`、`risk_assessment`。
- 规则：连续漏服、同药重复录入、医嘱变更后旧计划仍提醒、短时重复异常、重复识别冲突。
- 边界：只输出“异常模式 + 建议复核”，不推断诊断、不调整方案。
- 验收：每条规则可解释、可关闭；误报有记录；不产生自动医疗决策。

**K-03 医学知识质量管理（P1，阶段 2）**

- 复用：K-01 的 `medical_knowledge`/`knowledge_review`、`KnowledgeEvidenceGrade`。
- 改造：导入、药品实体标准化、来源版本、重复发现、冲突检测、审核追踪、过期提醒、版本回滚、RAG 检索评估。
- 验收：来源/审核完整率 100%；冲突与过期有清单；回滚可验证；未审核知识不得单独支撑高风险建议。

**K-04 药品知识图谱可视化（P2，阶段 4）**

- 复用：K-02 的药品关系查询。
- 改造：管理后台展示药品-成分-适应证-禁忌-相互作用；每条边带来源与证据等级；冲突关系标 `CONFLICT`。
- 边界：图谱连线不作为临床结论。
- 验收：任意关系可回溯来源；无来源关系不展示。

**V-02 真实用户任务测试（P2，阶段 5）**

- 对象：老人、家属、社区工作人员。
- 指标：服药确认成功率、误触率、错误记录率、完成时间、风险提示理解正确率、家属确认时间、社区处置完成率、主观负担。
- 验收：报告含样本量、任务脚本、原始记录与统计；不使用演示数据代替真实测试。

**D-02 FHIR 映射预研（P2，阶段 2）**

- 目标：评估 `Patient/MedicationRequest/MedicationStatement/MedicationDispense` 与现有 `Elder/MedicationPlan/DoseTask/MedicationEvent` 的映射。
- 产出：字段映射表、差距清单、迁移成本；不引入 HAPI FHIR 运行时、不替换现有数据模型。
- 验收：映射报告可评审；不产生生产依赖。

### 10.2 开源项目借鉴边界

| 项目 | 许可证 | 借鉴方式 | 明确边界 |
| --- | --- | --- | --- |
| HAPI FHIR | Apache-2.0 | 医疗数据模型与接口设计参考，支撑 D-02 | 不整体替换现有模型，不引入运行时依赖 |
| Medplum | Apache-2.0 | 权限、认证、API 设计与工作流参考 | 不把 Spring Boot 改写成 TypeScript |
| PaddleOCR | Apache-2.0 | 独立 OCR 服务候选，与现有 OCR 做对比评测 | 未评测模型不上线，不直写正式计划 |
| OpenEMR | GPL-3.0 | 只读研究患者档案、流程、角色与审计 | 不复制代码、不衍分发，避免许可证传染 |
| axe-core | MPL-2.0 | 无障碍自动化检测，接入 U-01 | 保留许可证声明，不修改后闭源分发 |
| SIDEKICK | 待核验 | 药物-不良反应-禁忌语义关联研究 | 先核验数据许可与适用范围 |
| MSCDO | 待核验 | 用药安全本体与语义互操作参考 | 不直接导入临床结论 |
| OpenMRS / OpenOCR / Prescription Review / a11y-playwright-axe | 按仓库 | 专项流程与测试方法参考 | 逐项核验许可证与数据来源 |

所有开源项目引入前必须核对最新版本、依赖安全、数据许可与许可证义务；医学数据库、说明书、术语体系不因代码开源而可自由商用。

### 10.3 阶段归属

| 阶段 | 新增任务 |
| --- | --- |
| 0 | G-01 设计与验收用例；U-01/D-01 评审纳入 P0 检查表 |
| 1 | U-01、D-01、G-01 落地；M-01 生产验证 |
| 2 | K-03、OBS-01、D-02 预研 |
| 3 | E-03 |
| 4 | K-04 |
| 5 | V-02 |

### 10.4 验收补充（目标值，非现有成绩）

| 方向 | 指标 | 目标 | 证据 |
| --- | --- | --- | --- |
| 适老化 | 核心任务完成率 / 误触率 | ≥90% / ≤5% | 真实用户任务测试 |
| 无障碍 | axe 严重问题 | 0 | 自动化报告 |
| 授权 | 越权访问 / 撤回生效 | 0 / 立即 | 权限测试与审计 |
| 隐私 | 明文敏感字段 | 0 | 配置与数据抽查 |
| 可观测性 | 关键指标与告警覆盖 | 100% 清单 | 面板与告警演练 |
| 知识质量 | 来源/审核完整率 | 100% | 知识后台抽查 |
| 时序风险 | 规则可解释率 | 100% | 规则说明与误报记录 |

### 10.5 新增不做事项

1. 不整体替换 Spring Boot 为 Medplum/TypeScript，不用 OpenEMR 替换业务系统。
2. 不复制 GPL 代码或竞赛仓库材料进参赛作品。
3. 不未经医学审核直接导入第三方药品知识图谱。
4. 不把 OCR 识别结果直接写入正式用药方案。
5. 不做只换皮肤的“老人模式”，不省略权限与安全流程。
6. 不为展示效果增加无独立职责的 Agent。
7. 不把 FHIR 预研写成已迁移，不把图谱连线当作临床结论。