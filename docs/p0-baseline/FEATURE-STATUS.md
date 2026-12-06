# 功能状态矩阵

> 自动生成，请勿手工修改。源文件：`docs/p0-baseline/features.json`；生成脚本：`scripts/p0-feature-status.ps1`。

- 生成时间：2026-12-05
- 状态统计：BLOCKED: 1，DOCUMENTED: 12，IMPLEMENTED: 8，IN_PROGRESS: 3，PLANNED: 1

状态说明：`PLANNED` 未开发；`IN_PROGRESS` 开发中；`IMPLEMENTED` 代码存在；`UNIT_TESTED` 单测证据存在；`DOCUMENTED` 文档证据存在；`PRODUCTION_VERIFIED` 生产证据存在；`BLOCKED` 有阻断项。

| 功能ID | 功能 | 状态 | 依赖 | 阻塞项 | 代码证据 | 测试证据 | 文档证据 | 验收条件 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| F-001 | 身份认证与 JWT | **DOCUMENTED** | - | - | `src/main/java/com/example/ylysh/config/JwtUtil.java` | `src/test/java/com/example/ylysh/config/AuthInterceptorTest.java` | `docs/production-env-inventory-2026-12-04.md` | 无 token 401；过期 token 拒绝；角色越权拒绝 |
| F-002 | 老人档案与家属绑定 | **IMPLEMENTED** | F-001 | - | `src/main/java/com/example/ylysh/service/ElderService.java`<br>`src/main/java/com/example/ylysh/service/FamilyElderService.java` | - | `docs/production-env-inventory-2026-12-04.md` | 家属只能访问已绑定老人；未绑定返回拒绝 |
| F-003 | 用药计划与版本化 | **DOCUMENTED** | F-001 | V32 尚未部署到生产（生产 schema=31） | `src/main/java/com/example/ylysh/service/impl/MedicationPlanServiceImpl.java`<br>`src/main/java/com/example/ylysh/entity/MedicationPlanVersion.java` | `src/test/java/com/example/ylysh/service/MedicationPlanVersioningServiceTest.java` | `docs/optimization/full-optimization-implementation-plan-2026-12-05.md` | 创建/更新/停用均写版本；历史与对比接口按老人隔离 |
| F-004 | 剂次台账与漏服状态机 | **DOCUMENTED** | F-003 | - | `src/main/java/com/example/ylysh/service/DoseLedger.java`<br>`src/main/java/com/example/ylysh/entity/DoseTask.java` | `src/test/java/com/example/ylysh/service/DoseLedgerTest.java`<br>`src/test/java/com/example/ylysh/service/DoseRulesTest.java` | `docs/production-sync-acceptance-report-2026-12-05.md` | 终态不可回退；漏服与跳过可区分；权限校验通过 |
| F-005 | 依从率与用药指标 | **DOCUMENTED** | F-004 | - | `src/main/java/com/example/ylysh/service/MedicationMetrics.java` | `src/test/java/com/example/ylysh/service/MedicationMetricsTest.java` | `docs/production-sync-acceptance-report-2026-12-05.md` | 指标口径与剂次台账一致；空数据不报错 |
| F-006 | 药物相互作用检查 | **DOCUMENTED** | F-003 | - | `src/main/java/com/example/ylysh/service/DrugInteractionService.java` | `src/test/java/com/example/ylysh/service/DrugInteractionServiceTest.java` | `docs/production-sync-acceptance-report-2026-12-05.md` | 命中规则可解释；无规则时不误报；安全视图不输出处方 |
| F-007 | 风险评分引擎 | **DOCUMENTED** | F-004；F-005 | 模型仅覆盖 11/15 维，见 F-025 | `src/main/java/com/example/ylysh/service/RiskScoringService.java`<br>`src/main/java/com/example/ylysh/ml/RiskFeatureExtractor.java` | `src/test/java/com/example/ylysh/service/RiskScoringServiceTest.java`<br>`src/test/java/com/example/ylysh/ml/RiskFeatureExtractorTest.java` | `docs/model-evaluation.md` | 风险分可解释；不输出诊断；缺失特征有降级标记 |
| F-008 | 智能体编排与工具调用 | **DOCUMENTED** | F-002；F-003；F-004；F-007；F-009 | - | `src/main/java/com/example/ylysh/agent/CareAgentService.java` | `src/test/java/com/example/ylysh/agent/AgentIntentRoutingTest.java` | `docs/agent-evaluation-2026-12-03.md` | 越界问题拒答；写操作二次确认；LLM 异常可降级 |
| F-009 | 知识库与证据分级 | **DOCUMENTED** | - | 知识条目数口径未统一（历史出现 172/202） | `src/main/java/com/example/ylysh/service/CareKnowledgeService.java`<br>`src/main/java/com/example/ylysh/service/knowledge/KnowledgeEvidenceGrade.java` | `src/test/java/com/example/ylysh/service/knowledge/KnowledgeEvidenceGradeTest.java` | `docs/optimization/full-optimization-implementation-plan-2026-12-05.md` | C 级证据不得支撑补服/加减量；引用可追溯；未命中主动澄清 |
| F-010 | OCR 结构化与分类器 | **DOCUMENTED** | - | 真实药盒评测集未建立 | `src/main/java/com/example/ylysh/service/ocr/OcrStructureService.java` | `src/test/java/com/example/ylysh/service/ocr/classifier/OcrClassifierRegistryTest.java` | `docs/api/ocr-structured-api-2026-12-05.md` | 既有类型字段不回退；未知类型保留原文；分类器异常降级 |
| F-011 | OCR 低置信度人工确认 | **DOCUMENTED** | F-010 | 真实药盒评测集未建立，逐字段准确率与低置信度召回待补测 | `src/main/java/com/example/ylysh/service/ocr/OcrRecognitionService.java`<br>`src/main/java/com/example/ylysh/service/ocr/DrugStandardizationService.java`<br>`src/main/java/com/example/ylysh/controller/OcrRecognitionController.java` | `src/test/java/com/example/ylysh/service/ocr/OcrRecognitionServiceTest.java`<br>`src/test/java/com/example/ylysh/service/ocr/DrugStandardizationServiceTest.java`<br>`src/test/java/com/example/ylysh/controller/OcrRecognitionControllerTest.java` | `docs/api/ocr-field-confirmation-api-2026-12-06.md` | 低置信度字段 100% 入队；确认后可回写；不自动启用计划 |
| F-012 | 语音与通话记录 | **DOCUMENTED** | F-001 | 生产 cloudAsr=false，文档需明确浏览器降级 | `src/main/java/com/example/ylysh/agent/VoiceCommandService.java` | `src/test/java/com/example/ylysh/agent/VoiceCommandServiceTest.java` | `docs/agent-evaluation-2026-12-03.md` | 云 ASR 未配置时浏览器识别可用；记录可追溯 |
| F-013 | SOS 与紧急事件 | **IMPLEMENTED** | F-008 | - | `src/main/java/com/example/ylysh/service/AgentEmergencyService.java` | - | - | 明确急症描述触发 SOS；科普语境不误触发 |
| F-014 | 社区工单与协同 | **IMPLEMENTED** | F-008；F-015 | - | `src/main/java/com/example/ylysh/service/AgentCareTaskService.java` | - | - | 写操作需二次确认；工单状态可追踪 |
| F-015 | 待确认写操作 | **IMPLEMENTED** | F-008 | - | `src/main/java/com/example/ylysh/service/AgentPendingActionService.java` | - | - | pending 只能被领取一次；30 分钟过期；确认后执行 |
| F-016 | 审计日志 | **IMPLEMENTED** | F-001 | 删除动作审计随隐私删除功能补齐 | `src/main/java/com/example/ylysh/service/AuditLogService.java` | - | `docs/compliance-mapping.md` | 关键操作可追溯操作人、对象、时间 |
| F-017 | 隐私同意与删除 | **PLANNED** | F-016 | 同意中心、撤回、删除均未开发 | - | - | - | 缺授权拒绝；撤回生效；删除可审计 |
| F-018 | KMS 密钥接入 | **IN_PROGRESS** | - | 生产 KMS 资源、网关地址与 RAM 角色未就绪 | `src/main/java/com/example/ylysh/security/kms/KmsSecretProvider.java` | `src/test/java/com/example/ylysh/security/kms/KmsSecretProviderTest.java` | `docs/security/kms-integration-design-2026-12-05.md` | Provider 单测通过；生产无明文密钥；轮换可失效缓存 |
| F-019 | 数据库最小权限 | **IN_PROGRESS** | F-003 | 生产执行需变更窗口；当前仅有脚本与审计方案 | `scripts/db-least-privilege.sql` | - | `docs/security/db-least-privilege.md` | 运行账号无 DDL/DROP；root 禁止远程；审计查询通过 |
| F-020 | 发布清单与状态自动化 | **IN_PROGRESS** | - | 生产部署证据仍需接入脚本 | `scripts/p0-feature-status.ps1` | - | `docs/p0-baseline/RELEASE_MANIFEST.md` | -Check 无差异；清单含 ID/负责人/节点/验收 |
| F-021 | DID/PSM 效果评估 | **DOCUMENTED** | F-004；F-005 | 不能作为因果或临床有效证据 | `src/main/java/com/example/ylysh/service/EffectAnalysisService.java` | `src/test/java/com/example/ylysh/service/EffectAnalysisServiceTest.java` | `docs/model-evaluation.md` | 明确观察性研究属性；披露匹配失败与敏感性 |
| F-022 | 生产部署与健康检查 | **IMPLEMENTED** | - | 当前仅 HTTP 80；HTTPS 依赖域名/备案 | `docker-compose.yml`<br>`nginx.conf` | - | `docs/production-sync-acceptance-report-2026-12-05.md` | 健康检查 200；发布目录可回滚；HTTPS 生效 |
| F-023 | 前端多端应用 | **IMPLEMENTED** | F-001；F-002 | 前端 214 条验收需与当前仓库测试文件对齐 | `ylysh-web/src` | `ylysh-web/src/composables/useIncrementalList.test.js` | `docs/production-sync-acceptance-report-2026-12-05.md` | 核心路由可用；权限菜单正确；构建成功 |
| F-024 | CI 与回归测试 | **IMPLEMENTED** | - | 无 MySQL 集成、API E2E、权限专项流水线 | `.github/workflows/ci.yml` | - | `.github/workflows/ci.yml` | PR 触发；测试报告可下载；失败阻断合并 |
| F-025 | 模型真实性声明 | **BLOCKED** | F-007 | 当前 11/15 维，缺 heartAlert7/fall7/nightBox7/photoMismatch14；无外部验证与校准报告 | `src/main/java/com/example/ylysh/ml/RiskFeatureExtractor.java` | `src/test/java/com/example/ylysh/ml/RiskFeatureExtractorTest.java` | `docs/model-evaluation.md` | 代码、模型卡、对外材料一致；无未证实结论 |
