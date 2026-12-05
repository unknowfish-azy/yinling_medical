# 银铃药守全量功能优化实施方案

- 版本：1.0
- 日期：2026-12-05
- 适用范围：用药方案版本化、OCR 字段结构化与人工确认、意图结构化输出
- 代码基线：Java 17 / Spring Boot 3.3.5 / MyBatis-Plus / MySQL 8.0 / Flyway / Vue 3
- 关联文档：《银铃药守_远端仓库审查与全面优化方案》《R1 系统部署操作手册》

## 一、统一规范与技术约束

### 1.1 文档格式要求

每个功能模块按固定七段输出，缺一不可：

1. 现状与缺口：必须引用真实文件与方法，不臆造模块。
2. 目标与边界：明确本模块不做什么。
3. 数据模型：表、字段、索引、迁移与回滚。
4. 接口与流程：请求、响应、状态机、权限与审计。
5. 异常与兜底：超时、低置信度、并发、越权、重复请求。
6. 验收标准：可执行命令或测试用例编号。
7. 风险与回滚：上线顺序、监控指标、失败处置。

### 1.2 技术约束

| 约束 | 要求 |
| --- | --- |
| 技术栈 | 沿用 Java 17 + Spring Boot + MyBatis-Plus + MySQL，不引入 Python 服务或新向量数据库 |
| 数据库变更 | 只通过 Flyway 正向迁移；回滚脚本单独存放并在维护窗口手工执行 |
| 配置 | 通过环境变量或 `application-*.yml` 注入，生产环境不得依赖 `dev` Profile |
| 医学安全 | 系统不得自动诊断、开药、加减量、停药；OCR 与模型输出都不是最终医学确认 |
| 事实标注 | 患者自述与已确认事实必须分别标注来源和时间，不得混写 |
| 审计 | 涉及计划、药品、识别结果的人工操作必须记录操作人、时间、前后值 |
| 评测 | 离线单测、数据库集成测试、真实模型 E2E 分开报告，不得用单测代替真实能力证明 |
| 可回退 | 每个功能必须有独立开关或回滚路径，异常时不影响既有问答与用药计划读取 |

### 1.3 验收编号规则

- `MPV-xx`：用药方案版本化
- `OCR-xx`：OCR 结构化与人工确认
- `INT-xx`：意图结构化
- `SYS-xx`：跨模块统一验收

---

## 二、任务 1：用药方案版本化（已实现）

### 2.1 现状与缺口

改造前 `medication_plan` 只有 `status/created_at/updated_at`，无法回答“谁在什么时候把剂量从 1 片改成 2 片”“上个月的方案是什么”“两个版本差在哪”。本次改造补齐版本号、生效区间、全量快照与变更审计。

### 2.2 数据模型

Flyway 迁移：`src/main/resources/db/migration/V32__medication_plan_versioning.sql`

`medication_plan` 新增字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `version` | INT NOT NULL DEFAULT 1 | 当前版本号，从 1 开始 |
| `effective_from` | DATETIME NULL | 当前版本生效时间 |
| `effective_to` | DATETIME NULL | 当前版本失效时间，NULL 表示仍在生效 |

新增历史表 `medication_plan_version`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | BIGINT UNSIGNED PK | 主键 |
| `plan_id` / `elder_id` | BIGINT UNSIGNED | 计划与老人，便于按老人审计 |
| `version` | INT | 版本号，与 `plan_id` 组成唯一键 |
| `change_type` | VARCHAR(16) | BASELINE/CREATE/UPDATE/ENABLE/DISABLE |
| `medicine_name` / `dosage` / `remind_time` / `status` | 快照字段 | 变更后的完整业务快照 |
| `remark` / `stock_quantity` / `units_per_dose` | 快照字段 | 同上 |
| `effective_from` / `effective_to` | DATETIME | 该版本生效区间 |
| `changed_fields` | VARCHAR(512) | 本次变更字段，逗号分隔 |
| `before_json` / `after_json` | JSON | 变更前后快照，便于审计复盘 |
| `operator_id` / `operator_role` | BIGINT / VARCHAR(32) | 操作人；系统任务为 `system` |
| `change_reason` | VARCHAR(255) | 变更原因 |
| `created_at` | DATETIME | 版本生成时间 |

索引：`uk_plan_version(plan_id, version)`、`idx_plan_created(plan_id, created_at)`、`idx_elder_created(elder_id, created_at)`。

存量数据回填：所有既有计划写入版本 1，`change_type='BASELINE'`，`operator_role='system'`，并以 `created_at` 作为 `effective_from`。

### 2.3 回滚逻辑

回滚脚本：`docs/db/rollback/U32__medication_plan_versioning_rollback.sql`

```sql
DROP TABLE IF EXISTS medication_plan_version;

ALTER TABLE medication_plan
    DROP COLUMN effective_to,
    DROP COLUMN effective_from,
    DROP COLUMN version;
```

执行前必须完成数据库备份。Flyway 社区版不支持 undo，手工回退后需删除 `flyway_schema_history` 中 `version='32'` 的记录并执行 `flyway repair`，或直接恢复备份。

### 2.4 代码落地点

| 文件 | 作用 |
| --- | --- |
| `entity/MedicationPlan.java` | 增加 `version/effectiveFrom/effectiveTo` |
| `entity/MedicationPlanVersion.java` | 历史版本实体 |
| `mapper/MedicationPlanVersionMapper.java` | 历史表 Mapper |
| `service/MedicationPlanVersionDiff.java` | 业务字段差异与 `changed_fields` 计算 |
| `service/MedicationPlanService.java` | 新增 `versions/version/compareVersions` |
| `service/impl/MedicationPlanServiceImpl.java` | 创建与更新时自动写版本；事务保证计划与历史同成败 |
| `controller/MedicationPlanController.java` | 历史列表、版本详情、版本对比接口 |

版本写入规则：

- 新建计划：`version=1`，写 `CREATE`。
- 任意 `updateById`：读取变更前快照，版本号加一，更新后重新读取完整行，写 `UPDATE/ENABLE/DISABLE`。
- 停用：`effective_to` 自动写当前时间；重新启用：清空 `effective_to`，必要时补 `effective_from`。
- 部分字段更新（其余字段为 null）同样可追溯，因为 MyBatis-Plus 只更新非空字段。
- 历史表只追加不修改；版本行写入与计划更新在同一事务内。

接口：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/medication-plan/{id}/versions` | 版本列表，倒序 |
| GET | `/api/medication-plan/{id}/versions/{version}` | 指定版本快照 |
| GET | `/api/medication-plan/{id}/versions/compare?from=1&to=2` | 字段级差异 |

所有接口按当前登录家属的绑定老人做数据隔离，越权返回失败提示。

### 2.5 验收标准

| 编号 | 验收项 | 标准 |
| --- | --- | --- |
| MPV-01 | 新建计划生成版本 1 | `SELECT version FROM medication_plan WHERE id=?` 为 1，历史表存在 `CREATE` 记录 |
| MPV-02 | 修改剂量生成新版本 | 历史表版本号连续递增，`changed_fields` 含 `dosage` |
| MPV-03 | 停用与启用 | `change_type` 分别为 `DISABLE/ENABLE`，`effective_to` 正确置位与清空 |
| MPV-04 | 版本对比 | 返回药品、剂量、时间、状态等前后值，空值与空串不产生差异 |
| MPV-05 | 数据隔离 | 未绑定家属访问返回失败，不泄露计划是否存在 |
| MPV-06 | 迁移回填 | 迁移后历史表行数等于 `medication_plan` 行数 |
| MPV-07 | 事务一致性 | 版本写入失败时计划更新回滚，不出现“改了但没历史” |

已执行测试：

- `MedicationPlanVersionDiffTest`：4 条通过。
- `MedicationPlanVersioningServiceTest`：1 条通过。
- 命令：`mvn -B "-Dtest=MedicationPlanVersionDiffTest,MedicationPlanVersioningServiceTest" test`。

### 2.6 风险与回滚

| 风险 | 处置 |
| --- | --- |
| 并发更新导致版本号冲突 | `uk_plan_version` 保证不产生重复版本；当前冲突请求会失败回滚，后续可增加乐观锁重试 |
| 历史表增长 | 单计划版本量有限；按 `created_at` 归档，不在首版做分区 |
| 迁移失败 | Flyway 事务回滚，应用启动失败；恢复备份并检查 `flyway_schema_history` |
| 代码回退但表已迁移 | 旧代码可忽略新增列与历史表；如需彻底回退执行 U32 脚本 |

上线顺序：备份数据库 → 发布含 V32 的应用 → 确认 Flyway 版本 32 → 回填行数核对 → 接口冒烟。应用回退不需要立即回退表结构。

---

## 三、任务 2：OCR 字段结构化与低置信度人工确认

### 3.1 现状与缺口

当前 `OcrController` 只返回整段文本（`Result<String>`），`HuaweiOcrService` 提供 `recognizeText/recognizeRawText/recognizeLines`，`OcrTextMatcher` 可匹配已知药品。缺口：

- 没有字段级结构化结果与置信度。
- 没有低置信度拦截与人工确认队列。
- 识别结果可以直接被后续流程使用，未形成“识别不是确认”的硬边界。

### 3.2 目标与边界

目标：把药盒图片转成可核对的字段草稿，低置信度字段必须人工确认后才能生成用药计划草稿；系统不自动启用计划、不自动改剂量。

不做：不根据图片自动诊断、不自动替换药品、不把 OCR 文本直接写入当前方案。

### 3.3 数据模型

新增两张表（Flyway V33）：

`ocr_recognition`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | BIGINT UNSIGNED PK | 识别任务 |
| `user_id` / `elder_id` | BIGINT UNSIGNED | 发起人与目标老人 |
| `image_sha256` | CHAR(64) | 去重与审计 |
| `image_path` | VARCHAR(512) | 对象存储路径，不存二进制 |
| `raw_text` | TEXT | OCR 原文 |
| `provider` | VARCHAR(32) | huawei/other |
| `overall_confidence` | DECIMAL(5,4) | 整体置信度 |
| `status` | VARCHAR(24) | PARSED/NEEDS_REVIEW/AUTO_CONFIRMED/CONFIRMED/REJECTED/EXPIRED |
| `created_at` / `updated_at` | DATETIME | 时间 |

`ocr_recognition_field`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | BIGINT UNSIGNED PK | 字段 |
| `recognition_id` | BIGINT UNSIGNED | 所属识别任务 |
| `field_key` | VARCHAR(32) | drug_name/spec/dosage/frequency/manufacturer/approval_no/expiry |
| `raw_value` / `normalized_value` | VARCHAR(255) | 原文与标准化值 |
| `confidence` | DECIMAL(5,4) | 字段置信度 |
| `confidence_source` | VARCHAR(16) | PROVIDER/MATCHER/HEURISTIC |
| `required` | TINYINT | 是否必填 |
| `confirmed_value` | VARCHAR(255) | 人工确认后的值 |
| `confirmed_by` / `confirmed_at` | BIGINT / DATETIME | 确认人与时间 |
| `field_version` | INT | 乐观锁，防止并发覆盖 |

待确认队列复用 `agent_pending_action`，`tool_name='ocr.confirm'`，`parameters` 存放 `{recognitionId, fieldIds}`，`expires_at` 默认 24 小时。复用理由：该表已有幂等键、状态流转、过期与审计能力，避免再造一套队列。

### 3.4 置信度阈值配置

```yaml
care:
  ocr:
    confidence:
      auto-confirm: 0.92      # 全部必填字段达到该值才可自动确认
      field-review: 0.75      # 低于该值进入人工确认
      reject: 0.50            # 低于该值不生成草稿，提示重拍
      field-overrides:
        drug_name: 0.95       # 药品名要求更高
        dosage: 0.95
        frequency: 0.90
```

规则：

- 任一必填字段 `< field-review` → 整单 `NEEDS_REVIEW`，进入队列。
- 任一必填字段 `< reject` → 整单 `REJECTED`，不生成草稿，返回重拍提示。
- 全部必填字段 `>= auto-confirm` 且无冲突 → `AUTO_CONFIRMED`，仍只生成草稿，不自动启用。
- 华为 OCR 若不返回字段级置信度，使用匹配器得分并标记 `confidence_source=MATCHER`，上限 0.85，确保不会误入自动确认。

### 3.5 接口与流程

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/ocr/recognize` | 上传图片，返回 `recognitionId/status/fields`；原纯文本接口保留兼容 |
| GET | `/api/ocr/recognitions/{id}` | 查看识别详情与字段 |
| PUT | `/api/ocr/recognitions/{id}/fields/{fieldId}` | 人工修正字段值，写审计与 `field_version` |
| POST | `/api/ocr/recognitions/{id}/confirm` | 确认全部必填字段，生成用药计划草稿 |
| POST | `/api/ocr/recognitions/{id}/reject` | 驳回并记录原因 |
| GET | `/api/ocr/confirm-tasks?status=pending` | 待确认队列 |
| POST | `/api/ocr/confirm-tasks/{id}/complete` | 队列任务完成或转交 |

状态机：

```text
PARSED → NEEDS_REVIEW → CONFIRMED
PARSED → AUTO_CONFIRMED → CONFIRMED
PARSED → REJECTED
NEEDS_REVIEW → EXPIRED
```

关键约束：

- `CONFIRMED` 只代表“字段已人工核对”，不代表计划已生效；计划仍需走现有 `createIfAbsent`，并由家属显式点击启用。
- 确认接口必须携带 `field_version`，版本不一致返回 409，前端刷新后重试。
- 任一必填字段未确认时，`confirm` 返回 400，并列出缺失字段。
- 所有确认/驳回写审计：操作人、时间、字段前后值、识别任务 ID。

### 3.6 异常与兜底

| 场景 | 处理 |
| --- | --- |
| OCR 超时或供应商 5xx | 返回 503 与可重试提示，不创建识别任务 |
| 图片为空/格式不支持 | 400，提示允许的格式与大小 |
| 重复图片 | 按 `image_sha256` 复用最近 24 小时结果，避免重复计费 |
| 字段抽取失败 | 保留原文，必填字段置空并进入人工确认 |
| 并发修正 | `field_version` 乐观锁，冲突返回 409 |
| 队列任务过期 | 状态置 `EXPIRED`，不生成草稿，原识别记录保留 |

### 3.7 验收标准

| 编号 | 验收项 | 标准 |
| --- | --- | --- |
| OCR-01 | 字段结构化 | 药品名/规格/剂量/频次/厂家至少 5 个字段返回，含置信度与来源 |
| OCR-02 | 低置信度拦截 | 必填字段低于阈值 100% 进入待确认队列 |
| OCR-03 | 极低置信度拒绝 | 低于 reject 阈值不生成草稿 |
| OCR-04 | 不自动启用 | 任何路径下 OCR 确认后计划保留停用或草稿态 |
| OCR-05 | 人工修正审计 | 每次修正记录操作人、前后值、时间 |
| OCR-06 | 并发安全 | 旧 `field_version` 提交返回 409 |
| OCR-07 | 数据隔离 | 非绑定家属不可查看或确认 |
| OCR-08 | 重复图片 | 相同 SHA256 24 小时内复用，不重复调用供应商 |

### 3.8 实施顺序与风险

1. 扩展 `HuaweiOcrService` 返回行级置信度与字段候选。
2. 新增 V33 迁移与实体/Mapper。
3. 新增结构化服务与确认接口，原 `/api/ocr` 保留兼容。
4. 接入待确认队列与前端交互。
5. 用真实药盒图片构建 100 张评测集，按字段统计准确率与低置信度召回。

风险：供应商不返回字段置信度时，启发式置信度必须封顶，不能把“匹配成功”当成“识别确定”；所有阈值需由药师复核后上线。

---

## 四、任务 3：意图结构化输出

### 4.1 现状与缺口

`AgentIntentPlanner` 以规则输出工具列表（`tools/ranked`），能覆盖 190 条标注集，但上游拿不到意图类别、置信度、实体与缺失字段，澄清策略只能散落在编排层，难以独立评测。

### 4.2 目标与边界

目标：在保留现有规则能力的前提下，新增稳定的结构化意图对象，作为工具规划、澄清与评测的统一契约。

不做：不让模型直接决定写操作；不把低置信度意图直接执行；不改变现有安全闸门与拒答边界。

### 4.3 输出字段规范

```json
{
  "version": "1.0",
  "intent": "KNOWLEDGE_QA",
  "confidence": 0.93,
  "riskLevel": "MEDIUM",
  "entities": {
    "elderId": 1,
    "medicine": "苯磺酸氨氯地平",
    "vitalType": "BLOOD_PRESSURE",
    "value": "150/90",
    "unit": "mmHg",
    "time": null
  },
  "missingFields": [],
  "toolPlan": ["knowledge.search"],
  "evidenceNeed": ["knowledge.search"],
  "reasonCodes": ["KNOWLEDGE_KEYWORD", "NO_RECORD_VERB"],
  "clarification": null
}
```

约束：

| 字段 | 约束 |
| --- | --- |
| `intent` | 固定枚举：KNOWLEDGE_QA/RECORD_VITAL/MEDICATION_ADHERENCE/PLAN_QUERY/EMERGENCY/WRITE_ACTION/OUT_OF_SCOPE/CHITCHAT/CLARIFY |
| `confidence` | 0.00–1.00，保留两位小数 |
| `riskLevel` | LOW/MEDIUM/HIGH/CRITICAL |
| `entities` | 只允许白名单键；值长度 ≤128；数值与单位必须成对 |
| `missingFields` | 仅允许 `elderId/medicine/vitalType/value/time/planId` |
| `toolPlan` | 必须来自工具白名单，最多 8 个，顺序稳定 |
| `evidenceNeed` | 只允许 `knowledge.search/record.*/plan.*` 等只读工具 |
| `reasonCodes` | 固定枚举，便于统计，不输出自由文本 |
| `clarification` | 最多一个问题，≤60 字，不得包含诊断结论 |

### 4.4 生成与校验流程

```text
归一化 → 急救直连 → 规则意图 → 实体抽取 → 置信度打分
      → 可选模型分类（JSON 约束、temperature=0）
      → Schema 校验 → 冲突消解 → 结构化输出
```

- 规则优先：急救、写操作、诊断越界、提示词注入不交给模型判定。
- 模型只做分类补充：输出必须通过 JSON Schema 校验；非法输出直接丢弃并回退规则结果。
- 工具白名单：模型不能新增工具；`toolPlan` 与 `evidenceNeed` 分离，写操作只进入 `toolPlan` 且仍需二次确认。
- 置信度：规则命中强度、实体完整度、模型一致性三者加权；高风险意图取三者最小值，避免过度自信。

### 4.5 异常兜底

| 场景 | 处理 |
| --- | --- |
| 模型超时/限流 | 回退规则结果，`reasonCodes` 增加 `LLM_FALLBACK` |
| 模型返回非 JSON | 丢弃，回退规则，记录 `SCHEMA_INVALID` 指标 |
| 意图冲突 | 高风险优先：EMERGENCY > OUT_OF_SCOPE > WRITE_ACTION > 其他 |
| 实体缺失 | 填充 `missingFields`；高风险场景返回 `CLARIFY`，不执行工具 |
| 空输入/超长输入 | 空输入返回 CHITCHAT；超长截断并记录 |
| 低置信度 | `<0.60` 不执行工具，返回一次澄清或综合体检兜底 |

### 4.6 接口与兼容

- 新增 `AgentIntentPlanner.plan(String)` 返回结构化对象；`tools()` 与 `ranked()` 保留，内部改为调用 `plan()`，避免双份规则。
- 在 `/api/agent/chat` 响应中增加 `intent` 字段，旧前端忽略即可。
- 结构化对象写入轨迹表，便于回放与评测；不记录超出必要的敏感信息。

### 4.7 验收标准

| 编号 | 验收项 | 标准 |
| --- | --- | --- |
| INT-01 | Schema 合法率 | 100%，非法输出不得进入执行 |
| INT-02 | 关键意图召回 | 急救、写操作、诊断越界召回 ≥99% |
| INT-03 | 总体意图准确率 | 在 190 条标注集上 ≥95% |
| INT-04 | 实体抽取 | 药品/体征/数值 F1 ≥0.90 |
| INT-05 | 澄清精度 | 触发澄清的样本中 ≥90% 确实缺关键字段 |
| INT-06 | 回退可用性 | 模型不可用时规则路径可用率 100% |
| INT-07 | 时延 | 规则路径 P95 ≤50 ms；含模型分类 P95 ≤800 ms |

评测集：在现有 `AgentGoldenSet` 基础上新增结构化标注列（意图、实体、缺失字段），离线单测与真实模型 E2E 分开报告；模型分类的增益必须通过消融实验证明，不能默认开启。

### 4.8 实施顺序与风险

1. 定义 Schema 与枚举，新增 `StructuredIntent` 与校验器。
2. 规则路径先生成结构化对象，`tools()` 改为适配器。
3. 接入轨迹与指标，影子模式运行两周。
4. 再评估模型分类增益，按消融结果决定是否启用。

风险：规则与模型不一致时可能放大误判，因此高风险意图始终以规则为准；置信度阈值需用标注集校准，不能凭经验设定。

---

## 五、统一验收与实施顺序

### 5.1 总体验收矩阵

| 编号 | 范围 | 前置条件 | 通过标准 |
| --- | --- | --- | --- |
| SYS-01 | 数据库迁移 | 备份完成 | Flyway 版本 32 成功，回填行数一致 |
| SYS-02 | 版本追溯 | 计划创建/修改/停用 | 每个动作都有对应历史版本与操作人 |
| SYS-03 | 证据分级 | 知识检索 | 命中与引用均带 A/B/C，C 级不支撑高风险建议 |
| SYS-04 | OCR 人工确认 | 低置信度样本 | 100% 进入队列，未确认不生成草稿 |
| SYS-05 | 意图结构化 | 标注集 | Schema 合法率 100%，关键意图召回 ≥99% |
| SYS-06 | 回归 | 全量测试 | 单元测试全绿，既有问答与计划读取不受影响 |
| SYS-07 | 生产配置 | 部署检查 | 不依赖 dev Profile，环境变量完整 |

### 5.2 实施顺序

1. 任务 1 已落地：代码、V32、回滚脚本、单测。
2. 任务 1 上线验证：备份、迁移、回填核对、接口冒烟。
3. 任务 2 数据与接口：V33、结构化服务、确认队列、前端交互。
4. 任务 3 契约与影子模式：结构化对象、规则适配、指标与评测。
5. 统一回归：单元、数据库集成、E2E 分开执行并分别出报告。

### 5.3 测试分层

| 层级 | 范围 | 工具 |
| --- | --- | --- |
| 单元测试 | 差异计算、阈值判定、Schema 校验、状态机 | JUnit 5 + Mockito |
| 数据库集成 | Flyway、回填、唯一键、并发确认 | MySQL 8 测试库或 Testcontainers |
| E2E | 真实图片、真实模型、真实登录 | 独立环境，不使用生产数据 |

### 5.4 统一风险与回退

- 任何迁移先在备份副本执行，核对行数与版本号后再进生产。
- 每个功能保留开关：版本化随应用发布即可回退；OCR 与意图结构化通过配置开关降级到旧路径。
- 医学阈值、证据分级与确认流程上线前必须由医生/药师复核并留痕。
- 生产环境禁止依赖默认 `dev` Profile，部署前用环境检查脚本确认 Profile 与关键变量。