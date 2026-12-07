# 灵犀守护 V2.0 用药安全审计报告（Phase 0 · 只读）

- 项目：灵犀守护（银铃药守）V2.0，仓库 `e:\ICT\Medical`，分支 `main`，HEAD `04e8c3e`
- 审计范围：用药计划、用药任务、用药事件、用药确认、漏服与重复服药处理、药物信息来源、设备识别结果、异常事件处理、专业人员审核、用药记录追溯
- 性质：只读审计（未修改任何业务代码）
- 前置文档：`docs/v2/api-inventory.md`、`docs/v2/audit/infrastructure-audit.md`
- 口径：用户自述 / 设备采集 / 照护者确认 / 专业人员核实
- 红线：AI 不得自行诊断、开药、调整剂量或替代医生作专业医疗决策

---

## 0 结论摘要表

| # | 主题 | 状态口径 | 最高风险 | 结论 |
|---|------|----------|----------|------|
| 1 | 用药计划创建/变更 | 部分实现 | P0 | 家属端与 AI 均可新增/修改计划，创建链路无剂量校验、无药品目录校验、无医生/药师审核 |
| 2 | 用药任务生成 | 已实现 | P2 | 计划→应服台账（DoseTask）按日物化，状态机清晰 |
| 3 | 用药事件时间线 | 部分实现 | P1 | 事件只追加，但缺「医嘱来源/计划创建/设备开盒/照护者确认细分」写入点 |
| 4 | 用药确认 | 已实现 | P1 | 老人语音/文本自述确认 + 照片证据，幂等、越权校验完备 |
| 5 | 撤销确认 | 已实现 | P2 | 2 分钟窗口、已核验不可撤；超时后无法改判为已服 |
| 6 | 漏服判定 | 已实现 | P1 | 按关键性分级阈值、疑似→严重升级、台账结算、严重自动建单 |
| 7 | 重复服药防护 | 部分实现 | P1 | 重复确认/重复建计划可拦截；重复用药仅 WARN 且未强制；设备批量核销可致误确认 |
| 8 | 异常事件处理 | 部分实现 | P1 | 严重漏服自动转社区工单；事件写入失败静默；设备开盒批量核销缺范围控制 |
| 9 | 药物信息来源 | 仅模拟数据 | P1 | 内置演示词典（明确标注须药师替换）；主数据表可运营但无药师角色 |
| 10 | 设备识别结果 | 部分实现 | P1 | OCR 结构化+字段人工确认较完备；IoT 开盒结果仅改 voice_record、不入事件时间线 |
| 11 | 专业人员审核 | 尚未实现 | P0 | 无「医生/药师审核用药计划或剂量」硬环节，确认主体为家属/用户 |
| 12 | 用药记录追溯 | 部分实现 | P1 | 事件+计划版本+部分审计日志；AI 改剂量/设备核销/计划创建无对应事件 |
| 13 | AI 边界与合规红线 | 部分实现（有确认闸门） | P0 | AI 可新增/修改计划（含剂量）并生成服药提醒；虽需确认，确认人非专业人员 |

**主要问题数量：13 项（P0×3、P1×8、P2×2）**（详见第 6 节）

---

## 1 用药链路现状

### 1.1 计划层（Plan）

- 入口：`controller/MedicationPlanController.java:41-52` `@PostMapping create(@RequestBody MedicationPlan plan)` → `MedicationPlanServiceImpl.createIfAbsent(plan)`。
- 实现：`service/impl/MedicationPlanServiceImpl.java:40-72`。
  - `41` 仅做重复校验 `MedicationPlanDuplicates.validate(plan)`；
  - `55-61` 仅按「同一老人 + 启用中计划」查重复；
  - `67-70` 保存并记版本 `recordVersion(plan, "CREATE", null, "新建用药计划")`。
- 关键代码证据：
  ```java
  // MedicationPlanServiceImpl.java:40-41
  public CreateResult createIfAbsent(MedicationPlan plan) {
      MedicationPlanDuplicates.validate(plan);
  ```
- 问题：创建链路**不调用** `DoseCheckService`（剂量/频次/日剂量上限/肾肝功能/过敏），**不校验**药品是否存在于 `DrugCatalog`/`DrugMaster`，**不校验**适应证/禁忌，**无**医生或药师审核环节；默认 `status=ENABLED`（`46-48`）、`unitsPerDose=1`（`49-51`）。
- 建议：计划创建/变更（含 AI 与家属端）统一走「强制剂量校验 + 药品目录校验 + 来源登记 + 需专业人员复核标记」，并默认进入「待核实」状态而非直接启用。
- 优先级：**P0**

### 1.2 任务层（DoseTask / 应服台账）

- 物化：`service/DoseTaskService.java:65` 附近 `materializeForElder` 按计划生成 `DoseTask`；应服计算委托 `service/DoseLedger.java`（`dueBetween`）。
- 状态机（`entity/DoseTask.java`）：`PENDING / TAKEN / MISSED / SKIPPED / CANCELLED`；人工补记 `markManual`（`DoseTaskService.java:347-380`）仅允许 `PENDING/MISSED → TAKEN/SKIPPED`（条件更新，`357-362`），可防止「已取消被覆盖回已服」。
- 撤销重开：`reopenConfirmed`（`DoseTaskService.java:338-345`）条件更新 `TAKEN → PENDING`。
- 现状：**已实现**。

### 1.3 事件层（MedicationEvent）

- 表：`db/migration/V33__medication_event.sql`；实体 `entity/MedicationEvent.java`；写入服务 `service/MedicationEventService.java`（只追加，`record()`）。
- 实际写入点（全库检索 `MedicationEvent.TYPE_*`）：
  - `DoseTaskService.java:143/279` `DOSE_CANCELLED`（计划停用/删除）
  - `DoseTaskService.java:196-199` `REMINDER_SENT`
  - `DoseTaskService.java:368-371` `FAMILY_CONFIRMED` / `DOSE_SKIPPED`（人工补记）
  - `DoseTaskService.java:649-665` `PATIENT_REPORTED_TAKEN`（UNVERIFIED）/ `MISSED_DOSE_CONFIRMED` / `DOSE_SKIPPED`
  - `DoseUndoService.java:116-123` `DOSE_CONFIRMATION_REVOKED`
- 未落地常量（仅存在于白名单/枚举，无写入点）：
  - `TYPE_ORDER_CREATED`、`TYPE_PLAN_CREATED`、`TYPE_DEVICE_OPENED`
  - `SOURCE_DOCTOR_ORDER`、`SOURCE_DEVICE_EVENT`、`SOURCE_CARE_WORKER`
- 现状：**部分实现**。

### 1.4 确认层（老人自述确认）

- 入口：`controller/VoiceRecordController.java:124-186` `/voice-records/confirm`（录音+可选照片）、`:192+` `/confirm-text`（浏览器识别文本）。
- 越权校验：`138-142`、`204-208` 强制 `record.elderId == UserContext.getUserId()`，越权写审计 `voice.confirm.denied`。
- 幂等：`:145-148`、`:178-184` 缓存 + `claimConfirm`。
- 证据：录音文件 + 可选照片（`evidence_type=voice/photo/both`），`photoVerify` 走相似度核验。
- 结算：`DoseTaskService.settle(record)`（`214-237`）按 `VoiceRecord` 状态映射目标状态（`248-252`：CONFIRMED→TAKEN；SUSPECTED/SEVERE→MISSED；SKIPPED→SKIPPED）。
- 状态机：`entity/VoiceRecord.java:130-146` `canTransit`：`PENDING→{TRANSCRIBING,REVIEWING,CONFIRMED,FAILED,ALERT,SUSPECTED,SEVERE,SKIPPED}`；`SUSPECTED→SEVERE`；其余终态。
- 现状：**已实现**。

### 1.5 漏服判定与升级

- 定时任务：`task/MedicationRemindTask.java`
  - `47-50` 默认 L2 阈值（疑似 15 分钟 / 严重 30 分钟），实际按药物关键性从 `config/CareThresholds.java:56-77` 读取（L1/L2/L3）；
  - `149-150` 取最小阈值；`176-181` 判定 `SUSPECTED/SEVERE`；
  - `195-197` 台账结算 `doseTaskService.settle(record)`；
  - `224-277` 疑似漏服推送家属；严重漏服 30 分钟去重窗口内自动创建社区高优工单（`source="missed"`）。
- 现状：**已实现**，但存在「超时后不可再确认」的口径缺陷（见 3.1）。

---

## 2 四类数据来源区分

> 结论：**用户自述**与**家属确认**已区分；**设备采集**与**专业人员核实**在数据模型中有常量但链路未落地。

### 2.1 用户自述 —— 已实现（但仅老人本人）

- `MedicationEvent.SOURCE_PATIENT_SELF_REPORT` + `VERIFICATION_UNVERIFIED`：
  - `DoseTaskService.java:649-651`（`PATIENT_REPORTED_TAKEN`）
  - `DoseTaskService.java:663-665`（自述跳过）
  - `DoseUndoService.java:117`（撤销）
- 确认入口强制本人（`VoiceRecordController.java:138/204`），故「自述」来源可信度较高（本人操作）。
- 但语音识别文本→确认关键词的判定完全依赖 ASR，无第二人复核（除非上传照片+`photoVerify`）。

### 2.2 设备采集 —— 部分实现（未进入事件时间线）

- OCR/照片（设备/拍照）：`controller/OcrController.java`、`OcrRecognitionController.java`、`service/ocr/OcrRecognitionService.java`
  - `OcrRecognitionService.java:214-225`：低置信度/关键字段一律 `requiresReview=true`，`AUTO_ACCEPTED` 不自动生效；`:227+` 需人工 `applyDecision` 才能回写；
  - 迁移 `V36__ocr_field_confirmation.sql` 支持字段级人工确认。
  - 结论：OCR 识别结果的「人工确认」链路**较完备**（设备/照片来源不直接生效）。
- IoT 药盒开盒（设备采集）：`service/IotIngestService.java:312-333` `confirmPendingRecords`
  ```java
  // 智能药盒开盒后，把当天所有 PENDING 记录一键核销为 CONFIRMED，evidenceType=box
  ```
  - 仅更新 `voice_record` 状态，**不写** `medication_event`、**不结算** `DoseTask`；
  - `MedicationEventService.java:144-151` 明确「设备开盒不算 confirmedTaken」（只认 PATIENT_REPORTED_TAKEN/FAMILY_CONFIRMED）。
- 结论：设备采集结果**未进入统一用药事件时间线**，且存在「开盒≠服药」的语义混淆（见 3.3）。

### 2.3 照护者确认 —— 已实现，但未细分角色

- `MedicationEvent.TYPE_FAMILY_CONFIRMED` + `SOURCE_FAMILY_CONFIRM` + `VERIFICATION_VERIFIED`：`DoseTaskService.java:367-377`（人工补记）。
- 问题：`sourceType` 固定为 `SOURCE_FAMILY_CONFIRM`，不区分「家属 / 照护者 / 社区护士」；`SOURCE_CARE_WORKER` 常量无写入点。`operatorRole` 有记录（`374`），但来源口径不可区分。
- 另：老人端 `confirm-text` 强制本人（`VoiceRecordController.java:204`），而补记接口 `DoseTaskController` 允许可写成员（含 elder 与 family），角色边界需在来源上体现。

### 2.4 专业人员核实 —— 尚未实现

- 常量存在：`SOURCE_DOCTOR_ORDER`、`TYPE_ORDER_CREATED`（`MedicationEventService.java:43-44`、`MedicationEvent` 常量）。
- 无写入点：全库检索未见 `SOURCE_DOCTOR_ORDER` / `TYPE_ORDER_CREATED` 的实际 `record()` 调用 → **医嘱来源未落地**。
- 无「药师审核药品目录 / 医生审核用药计划或剂量」的工作流；`AdminDrugController`（`/api/admin/drugs`）仅管理员维护主数据（`create/update/delete` + 审计），无「药师」角色与审核状态字段。
- 社区医生仅作为「严重漏服工单」处置方（`MedicationRemindTask.java:270-277`），非「用药方案审核方」。
- 临床档案（`entity/ElderClinical.java`、`db/migration/V12__drug_clinical.sql`）含 `diagnoses/allergies/egfr/child_pugh`，由家属写入（`ClinicalController.saveClinical`），**无「来源/是否医生核实」字段**，却直接参与剂量校验（`DoseCheckService.check`）。
- 结论：**专业人员核实维度缺失**，是用药安全链路的结构性缺口。

---

## 3 漏服 / 重复服药 / 异常处理

### 3.1 漏服处理（已实现，口径有缺陷）

- 已实现：分级阈值、条件更新（`MedicationRemindTask.java:176-181`）、台账结算（`197`）、疑似→严重升级（`VoiceRecord.canTransit:143`）、严重漏服自动建单（`270-277`）。
- 问题：`VoiceRecord.canTransit` 中 `SUSPECTED → CONFIRMED`、`SEVERE → CONFIRMED` 均**未开放**（`VoiceRecord.java:137-145` 只允许 `SUSPECTED→SEVERE`）。即：一旦超时进入疑似/严重漏服，老人即使补服并自述，也**无法把该剂次改记为「已服」**，只能「跳过」或维持漏服。
  - 现状：漏服会被高估、补服行为无法入账，依从率与漏服统计失真。
- 建议：开放受限的「补服」路径（如 `SUSPECTED/SEVERE → CONFIRMED` 需 `evidence_type=photo/both` 或家属核验），并新增 `补服` 事件类型。
- 优先级：**P1**

### 3.2 重复服药处理（部分实现）

- 已防护：
  - 重复确认：状态机 + 条件更新拦截（`DoseTaskService.java:357-362`、`338-345`）；
  - 重复建计划：`MedicationPlanDuplicates`（`MedicationPlanServiceImpl.java:41/58-61`）；
  - 重复用药（同类成分）：`service/DoseRules.java` `checkDuplicate` 输出 **WARN**（仅在显式调用剂量检查时）。
- 问题：
  - 计划创建/变更链路**不调用** `DoseRules`/`DoseCheckService`（`MedicationPlanController.java:42-52`、`AgentToolRegistry.createPlan:840-940`），重复用药 WARN 不会触发；
  - 同一老人同一时段多个计划（如不同名但同成分、或重叠时间）无强制「重复给药」检测；
  - `IotIngestService.confirmPendingRecords`（`312-333`）对当天**所有** `PENDING` 记录批量置 `CONFIRMED`（不限药名/计划/是否真实服药），可能造成重复确认/误确认。
- 建议：把「重复成分/日剂量上限/同时间段重复」做成创建与确认链路的强制前置校验（BLOCK 级）；设备核销按「药盒-药品-计划」精确匹配并保留未核销项。
- 优先级：**P1**

### 3.3 异常事件处理（部分实现）

- 已实现：严重漏服自动转社区高优工单（`MedicationRemindTask.java:224-277`，30 分钟去重窗口）；确认越权审计（`VoiceRecordController.java:139-141/205-207`）；撤销审计（`DoseUndoService.java:97-98`）。
- 问题：
  - `DoseTaskService.safeRecord`（`714-716`）捕获异常仅 `log.warn`，事件写入失败**静默**，追溯时间线可能缺事件；
  - 设备开盒批量核销无幂等键、无范围/真实性校验，一次开盒可清空当天全部待确认；
  - `DoseUndoService.undo` 有 2 分钟撤销窗口（`:69-71`）且「已核验不可撤」（`:72-75`），纠错窗口偏短（业务可接受，但需与漏服口径联动）。
- 建议：事件写入失败应告警并可重放；设备核销加幂等与范围约束；提供受控的「漏服改判/补录」通道。
- 优先级：**P1**

---

## 4 专业审核与追溯

### 4.1 专业审核（尚未实现）

- 用药计划/剂量变更**无强制医生或药师复核**：
  - 家属端创建：`MedicationPlanController.java:41-52` → `createIfAbsent`（无审核）；
  - AI 工具：`AgentToolRegistry.java:220-227`（`plan.create`）、`AgentFamilyToolCatalog.java:298-337`（`plan.update`/`dose.mark`）、`:634-643`（`workflow.medicationSetup`）；
  - 风险分级：`agent/AgentRiskPolicy.java:20-27`（`workflow.medicationSetup` 为 HIGH 双重确认；`plan.create/update/dose.mark` 为 MEDIUM 单次确认）——**确认主体为用户/家属，非专业人员**。
- 药品目录：`catalog/DrugCatalog.java:19-20` 明确为演示数据；`db/migration/V12__drug_clinical.sql:41` 注明「正式上线须由药师按本院目录替换」；维护入口 `AdminDrugController` 仅管理员 + 审计，无「药师」角色与审核状态。
- 社区医生：仅在严重漏服工单中作为处置方（`MedicationRemindTask.java:270-277`），未参与用药方案/剂量审核。
- 建议：新增「医生/药师复核」角色与状态机（待核方→已核方），计划创建与剂量变更默认「待核方」，并作为提醒发送的前置条件。
- 优先级：**P0**

### 4.2 用药记录追溯（部分实现）

- 已有：
  - `medication_event` 只追加 + `supersedes_event_id`（`V33`、`DoseUndoService.java:124`）；
  - 计划版本快照 `MedicationPlanVersion`（`V32`、`MedicationPlanServiceImpl.recordVersion`）；
  - 部分审计日志（药品主数据、越权确认、撤销、OCR 字段确认）。
- 缺口：
  - 计划创建/变更**无事件**（`TYPE_PLAN_CREATED` 无写入点，仅版本快照）；
  - AI `plan.update` 直接改剂量（`AgentFamilyToolCatalog.java:1780-1835`），未调用剂量校验、未写「变更事件」；
  - 设备开盒核销**无事件**；
  - 提醒发送有事件（`DoseTaskService.java:196-199`），但「医嘱来源」缺失，无法回溯到处方/医嘱。
- 建议：补齐 `PLAN_CREATED/PLAN_UPDATED/ORDER_CREATED/DEVICE_OPENED` 写入点，并让所有剂量变更（含 AI）强制记事件。
- 优先级：**P1**

---

## 5 AI 边界与合规红线

### 5.1 工具能力与风险策略

- 工具注册：
  - `AgentToolRegistry.java:220-227` `plan.create` → `createPlan`（`:840-940`）
  - `AgentFamilyToolCatalog.java:298` `plan.update`、`:310` `dose.mark`、`:634` `workflow.medicationSetup`
- `createPlan`（`AgentToolRegistry.java:840-940`）关键证据：
  ```java
  dosage = defaultDosage(drug);            // :857 剂量缺省推断（默认「1片」）
  ...
  Map<String, Object> check = drugInteractionService.check(elderId, drug); // :912 仅提示，不阻断
  auditLogService.record("agent.plan.create", ...); // :901
  ```
  - 未调用 `DoseCheckService`，未校验日剂量/频次/肾肝功能/过敏，未要求专业人员确认。
- `workflow.medicationSetup`（`AgentWorkflowService.java`）：
  - `:157-160` 建计划并置 `STATUS_ENABLED`；
  - `:184-205` `sendReminder` 生成提醒内容 `"该吃药了：" + drug + " " + dosage + "，每天 ..."`，`:94` 直接发送；
  - 即 AI 可完成「新增计划 + 生成服药提醒」的闭环（HIGH 双重确认，但仍由用户确认）。
- 风险策略：`AgentRiskPolicy.java:20-27`。

### 5.2 红线判定

- 红线要求：AI 不得自行诊断、开药、调整剂量或替代医生作专业医疗决策。
- 现状：AI 可
  1. **新增用药计划**（含药名、剂量、频次）→ 接近「开药/建医嘱」；
  2. **修改计划剂量、停用/删除**（`plan.update`）→ 直接「调整剂量」；
  3. **生成并发送服药提醒**（`workflow.medicationSetup`）→ 直接「建议服药」。
- 缓解项：MEDIUM/HIGH 风险需用户确认；`AgentPrompt` 含越界自检（第 6/11 条）；`DoseCheckService` 有免责声明（`DoseCheckService.java:77`）。
- 但**确认主体不是医生/药师**，且计划创建链路无强制剂量/目录校验 → 与红线存在实质冲突。
- 结论：**不满足红线**，需将「诊断/开药/调量」类动作降级为「建议 + 专业人员复核」，AI 仅可生成草稿与提醒建议，不得直接启用计划/发送服药提醒。

---

## 6 风险清单（按优先级）

| ID | 优先级 | 风险 | 证据（文件:行 / 方法） | 现状 | 建议 |
|----|--------|------|------------------------|------|------|
| R-01 | **P0** | AI 可新增/修改用药计划（含剂量）并生成服药提醒，确认主体非专业人员 | `AgentToolRegistry.java:220-227/840-940`；`AgentFamilyToolCatalog.java:298/634/1780-1835`；`AgentWorkflowService.java:94/157-160/184-205`；`AgentRiskPolicy.java:20-27` | 部分实现（有确认闸门，但无专业复核） | AI 仅生成「草稿/建议」，计划启用与提醒发送前必须经医生/药师复核；剂量变更强制走专业审核 |
| R-02 | **P0** | 计划创建/变更链路无剂量校验、无药品目录校验，可直接启用并提醒 | `MedicationPlanController.java:41-52`；`MedicationPlanServiceImpl.java:40-72`；`DoseCheckService.java:61-78`（未被调用） | 部分实现 | 创建/变更统一前置调用 `DoseCheckService` + 药品目录校验，默认「待核方」 |
| R-03 | **P0** | 无医生/药师审核环节，临床档案由家属录入且影响剂量校验 | `ClinicalController.saveClinical`；`entity/ElderClinical.java`；`AdminDrugController.java` | 尚未实现 | 建立专业角色与复核状态机；临床关键项标注「自述/专业核实」 |
| R-04 | **P1** | 设备开盒批量核销当天全部 PENDING，且不入事件时间线 | `IotIngestService.java:312-333`；`MedicationEventService.java:144-151` | 部分实现 | 按药盒-药品-计划精确核销，加幂等/范围约束，核销写事件并结算台账 |
| R-05 | **P1** | 「设备采集/照护者/专业人员」来源在事件层未区分；医嘱与计划创建事件缺失 | `MedicationEventService.java:30-54`（常量）vs 实际写入点；`TYPE_DEVICE_OPENED/SOURCE_DEVICE_EVENT/SOURCE_CARE_WORKER/SOURCE_DOCTOR_ORDER` 无写入 | 部分实现 | 落地全部 source 常量与写入点，事件按来源分类 |
| R-06 | **P1** | 超时后不可确认，补服无法记为已服，漏服/依从率失真 | `entity/VoiceRecord.java:137-145`（`SUSPECTED→CONFIRMED` 未开放） | 部分实现 | 开放受限补服路径（需照片/家属核验），新增补服事件 |
| R-07 | **P1** | 临床档案（诊断/过敏/eGFR）由家属录入，无来源标记 | `ClinicalController.saveClinical`；`entity/ElderClinical.java` | 部分实现 | 增加来源与核实状态字段，区分自述/专业核实 |
| R-08 | **P1** | 药品主数据为演示数据，无「医院药师审核」流程 | `catalog/DrugCatalog.java:19-20`；`db/migration/V12__drug_clinical.sql:41`；`AdminDrugController.java` | 仅模拟数据 | 上线前由药师按本院目录替换并留痕；主数据变更触发相关计划复核 |
| R-09 | **P1** | 追溯缺口：计划创建/AI 改剂量/设备核销无事件；事件写入失败静默 | `DoseTaskService.java:714-716`；`TYPE_PLAN_CREATED` 无写入；`AgentFamilyToolCatalog.java:1780-1835` | 部分实现 | 补齐事件写入点，事件失败告警/可重放 |
| R-10 | **P2** | 重复用药/日剂量上限仅 WARN 且未强制；同老人多计划同时段无检测 | `service/DoseRules.java`（`checkDuplicate` WARN）；`MedicationPlanDuplicates` 仅查重复计划 | 部分实现 | 创建/确认链路强制 BLOCK 级校验 |
| R-11 | **P2** | 撤销窗口 2 分钟、已核验不可撤，纠错受限 | `DoseUndoService.java:69-75` | 已实现（偏严） | 提供受控改判流程，与漏服补录联动 |
| R-12 | **P2** | AI 工具 mutating/确认标记未区分「剂量变更需药师复核」 | `AgentRiskPolicy.java:20-27`；`AgentTool.java:40-54` | 部分实现 | 为剂量/计划类工具增加「专业复核」标记与提示 |
| R-13 | **P2** | OCR 字段确认已较完备，但字段置信度/人工确认状态在 API 契约中未强约束 | `OcrRecognitionService.java:214-268`；`V36__ocr_field_confirmation.sql` | 已实现（契约待强化） | 在 DTO/契约层强制 `requiresReview` 与确认人留痕 |

---

## 7 对 Phase 1 的输入

1. **建立「来源与核实」数据契约**：为 `medication_plan`、`dose_task`、`medication_event`、`elder_clinical` 统一增加 `source_type`（自述/设备/家属/照护者/医生/药师/系统）与 `verification_status`（未核实/已核实/已驳回/已撤销），并落地全部已有常量。
2. **把专业审核做成硬闸门**：新增 `PROFESSIONAL_REVIEW` 角色与状态（待核方→已核方→已驳回）；计划创建、剂量变更、提醒发送前必须满足复核状态；AI 相关工具只能产出草稿。
3. **统一强制剂量校验**：在 `createIfAbsent`/`updateById`（含 AI `plan.create/update`、家属端）前置调用 `DoseCheckService`（BLOCK 级）与药品目录/成分重复校验；校验结果写入事件与版本备注。
4. **漏服口径修正**：开放「补服」路径与事件类型，允许在证据（照片/家属核验）下把 `SUSPECTED/SEVERE` 改判为已服，并保留原始漏服事件（只追加）。
5. **设备核销精确化**：`box_open` 按药盒-药品-计划匹配核销，写 `DEVICE_OPENED` 事件并结算台账；核销与 `DoseTask` 状态保持单一口径。
6. **追溯补齐**：补齐 `ORDER_CREATED/PLAN_CREATED/PLAN_UPDATED/DEVICE_OPENED` 事件；所有剂量变更（含 AI）记事件；`safeRecord` 失败改为告警+可重放。
7. **AI 边界整改**：`plan.create/update/workflow.medicationSetup/dose.mark` 降级为「建议/草稿」，禁止 AI 直接启用计划或发送服药提醒；工具描述与 `AgentPrompt` 明确「不得诊断、不得开药、不得调量」，并记录专业复核引用。
8. **药品数据治理**：`DrugCatalog`/`drug` 表上线前由药师按本院目录替换并留痕；主数据变更触发相关计划/剂量复核提示。
9. **临床档案来源标记**：`diagnoses/allergies/egfr/child_pugh` 标注来源与核实人，未核实项在剂量校验中降权并提示。

---

### 附：本次审计引用文件清单

- 控制器：`controller/MedicationPlanController.java`、`DoseTaskController.java`、`MedicationEventController.java`、`RecordController.java`、`OcrController.java`、`OcrRecognitionController.java`、`MedicationStandardizationController.java`、`ClinicalController.java`、`VoiceRecordController.java`、`AdminDrugController.java`、`ElderFamilyController.java`
- 服务：`service/DoseTaskService.java`、`MedicationEventService.java`、`DoseCheckService.java`、`DoseRules.java`、`DoseLedger.java`、`DoseUndoService.java`、`DrugInteractionService.java`、`DrugKnowledgeService.java`、`DrugAdminService.java`、`MedicationPlanDuplicates.java`、`impl/MedicationPlanServiceImpl.java`、`ocr/OcrRecognitionService.java`、`ocr/DrugStandardizationService.java`、`IotIngestService.java`、`MedicationRemindTask`（task 包）
- 智能体：`agent/AgentToolRegistry.java`、`AgentFamilyToolCatalog.java`、`AgentWorkflowService.java`、`AgentRiskPolicy.java`、`AgentPrompt.java`、`AgentTool.java`、`AgentPendingActionService.java`、`McpServerService.java`
- 实体/配置/目录：`entity/MedicationPlan.java`、`MedicationEvent.java`、`DoseTask.java`、`VoiceRecord.java`、`ElderClinical.java`、`DrugMaster.java`、`CommunityWorkOrder.java`、`config/CareThresholds.java`、`catalog/DrugCatalog.java`
- 迁移：`db/migration/V11__dose_task.sql`、`V12__drug_clinical.sql`、`V13__agent_proactive_dialog.sql`、`V32__medication_plan_versioning.sql`、`V33__medication_event.sql`、`V36__ocr_field_confirmation.sql`

> 注：`entity/DoseTask.java`、`MedicationEvent.java`、`VoiceRecord.java` 的常量与状态定义以实际文件为准；行号基于 HEAD `04e8c3e`。前端资源为编译产物（`src/main/resources/static/assets/*.js`），未逐行核对，涉及前端展示口径处标注为「无法确认/仅有前端展示」。
