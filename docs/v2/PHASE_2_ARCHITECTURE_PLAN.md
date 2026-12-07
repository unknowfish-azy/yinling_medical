# Phase 2 · 架构性 P0 硬闭环方案

| 项 | 内容 |
| --- | --- |
| 阶段 | Phase 2（架构性 P0 100% 硬闭环） |
| 编制日期 | 2026-12-07 |
| 上游输入 | `docs/v2/P0_SECURITY_REMEDIATION_REPORT.md`、`docs/v2/PHASE_2_BACKLOG_REGISTER.md`、`docs/v2/audit/multi-population-domain.md`、`docs/v2/audit/digital-twin.md`、`docs/v2/care-subject-domain.md`、`docs/v2/authorization-matrix.md` |
| 接收口径 | 「过渡控制」= 本阶段不恶化 + 可观测 + 旧路径保留；Phase 2 目标为 **8 项 100% 硬闭环（根治）** |
| 范围 | A 类架构性 P0 共 8 项：C-01、C-02、C-03、C-04、C-05、C-06、C-10、H-R2 |
| 状态 | **方案稿，尚未实施**；本文件不含任何「已执行」结论 |

> 说明：本文件与并行产生的 `PHASE_2_IMPLEMENTATION_PLAN.md`、`PHASE_2_MUSE_SYNC_PLAN.md` 不冲突，分别聚焦「验收口径与里程碑」「后端批次框架」「Muse 对齐」。三份文件共用同一迁移基线（下一版本 **V42**）与同一硬边界（不改 V1–V41、不 drop 旧字段、不提交不推送）。

---

## 1. 遗留项接收与登记（对应要求 1）

### 1.1 接收结论

- Phase 1 共 **23 项 P0**：15 项可落地项已闭环回归通过，**无遗留**；**8 项架构性 P0** 按「过渡控制」接收，全部转入 Phase 2 硬闭环范围，**无遗漏、无偏差**。
- 接收与分类归档详见 `docs/v2/PHASE_2_BACKLOG_REGISTER.md`（含 A/B/C 三类归档与登记质量核对表）。
- 本方案只覆盖 A 类 8 项；B 类（F-R3 端点，留 Phase 4）与 C 类（非 P0 延后）不在本阶段硬闭环指标内。

### 1.2 过渡控制期已确认的缓冲（不恶化证据）

| 项 | 过渡期已做的缓冲 | 复核结论 |
| --- | --- | --- |
| C-01 | 未引入第二套主体模型，保持 `elder` 单主体 | ✅ 单主体未恶化 |
| C-02 | `GuardianSpace.vue` 展示层诚实化（不推断未采集数据） | ✅ 未伪造行为分支 |
| C-03 | 无服务端策略表 | ⚠️ 仍为 localStorage，待本阶段收口 |
| C-04 | 授权判定与审计服务已存在（只读） | ✅ 未越权扩大 |
| C-05 | 服务层 `grant/revoke/activeGrants` 已实现且有审计 | ✅ 仅缺 HTTP 写路径 |
| C-06 | 定位默认关闭、拒绝「家属默认授权（演示）」伪造主体 | ✅ 未新增伪造同意 |
| C-10 | 无能力/代理模型 | ⚠️ 仍为空白，待本阶段建立 |
| H-R2 | 不冒充真实数据、不称「孪生」 | ✅ 展示层诚实 |

---

## 2. 硬闭环验收标准（对应要求 2）

### 2.1 统一判据（四项缺一不可）

任何一项架构性 P0 声明「硬闭环」，必须同时满足：

1. **结构性**：新增迁移存在，可从 **V41 连续执行** 至最新版本；`FlywayMigrationTest` 表清单断言包含新表（Docker 环境实际执行）。
2. **行为性**：具备**可被外部调用的 HTTP API** 与**服务层实现**；写路径有**审计留痕**；具备**负向测试**（越权、代理同意无效、过期授权等拒绝路径）。
3. **回归性**：旧 `elder_id` 直判路径行为**不变**；后端 `mvn -B clean test` 全绿；前端 `npx vitest run` 全绿。
4. **文档性**：迁移说明、API 契约、回滚脚本、架构一致性校验记录同步更新，且与代码一致。

### 2.2 8 项验收标准与节点

> 责任人为**角色**（用户未指派具体人员，均为「待指派」）；时间节点为**建议值**，以今天是 2026-12-07 起算，待确认。

| 编号 | 闭环目标（可测） | 时间节点（建议） | 责任人（角色） |
| --- | --- | --- | --- |
| **C-01** | `care_subject` 主体表 + 实体/Mapper/`CareSubjectService` 落地；`elder` 1:1 映射为 `subject_type='elder'`；无 elder 时行为与现状一致 | W1（12-07~12-13） | 后端负责人（待指派） |
| **C-04** | `care_relationship`（含 `guardianship`）+ guardian 主体扩展落地；`grantee_type` 支持 `GUARDIAN`；法律代理关系可查询、可审计 | W3（12-21~12-27） | 后端负责人（待指派） |
| **C-05** | 授权发放/撤销/查询 **HTTP API** 上线；`grant/revoke/activeGrants` 有生产调用方；越权与过期授权负向测试通过 | W3（12-21~12-27） | 后端负责人 + 测试负责人（待指派） |
| **C-06** | 统一 `subject_consent` 表 + 全链路写入/审计；各端均有同意入口；撤回有记录 | W2（12-14~12-20） | 后端负责人 + 前端负责人（待指派） |
| **C-10** | 同意能力评估表 + 代理同意校验；无能力记录时不得默认代理；代理同意负向测试通过 | W2（12-14~12-20） | 后端负责人（待指派） |
| **H-R2** | 三层聚合只读接口（`/api/twin/overview`）+ 数据来源/更新时间/新鲜度元数据；前端「守护概览」接入真实数据并保留未接入降级 | W4（12-28~01-03） | 后端负责人 + 前端负责人（待指派） |
| **C-02** | 服务端人群策略（`care_subject_mode` + `care_subject_profile`）驱动行为分支；前端模式切换改为服务端优先、localStorage 兜底 | W4（12-28~01-03） | 后端负责人 + 前端负责人（待指派） |
| **C-03** | 守护模式配置服务端化（`care_subject_mode`）；多设备同步、清缓存不丢；保留 localStorage 兜底 | W4（12-28~01-03） | 后端负责人 + 前端负责人（待指派） |

### 2.3 阶段门禁（全部满足方可声明 Phase 2 收口）

1. 8 项逐项达成 §2.1 四项判据，有证据链接。
2. 迁移可从空库连续执行至最新版本；V1–V41 内容未被修改。
3. 后端 `mvn -B clean test` ≥ 基线（当前 990 通过 / 0 失败 / 2 跳过）且无新增失败。
4. 前端 `npx vitest run` 全绿（当前 40 文件全绿）。
5. 旧 `elder_id` 路径契约测试通过，无越权。
6. 无未登记遗留项；风险登记有结论。

---

## 3. 依赖关系清单（对应要求 3）

### 3.1 依赖图

```text
C-01（主体层 care_subject）
 ├─→ C-04（guardian 主体 + 法律代理关系）
 │     └─→ C-05（授权发放收口，guardian 可授权）
 ├─→ C-06（统一同意，subject_id 为外键）
 │     └─→ C-10（能力评估 + 代理同意，依赖同意记录）
 ├─→ C-02（人群策略，依赖 subject 的 subject_type）
 ├─→ C-03（模式服务端化，依赖 subject_id）
 └─→ H-R2（孪生聚合，subject_id 统一口径；相对独立，可并行）
```

### 3.2 依赖明细

| 前置 | 后继 | 依赖内容 | 破坏后果 |
| --- | --- | --- | --- |
| C-01 | C-04/C-05/C-06/C-10/C-02/C-03/H-R2 | `subject_id` 主键口径 | 新表无统一外键，授权/同意无法挂载 |
| C-06 | C-10 | 同意记录（谁、对哪类数据、依哪版告知） | 代理同意无法校验有效性 |
| C-04 | C-05 | guardian 主体 + 代理关系 | 无法向独立照护人发放授权 |
| C-01 | H-R2 | 统一状态聚合口径 | 聚合接口仍散判 elder_id |
| 无 | H-R2 | 相对独立，可与 C-01 并行 | — |

### 3.3 实施顺序（分批）

- **批 1（W1）**：C-01 主体层（自包含，先落地）。
- **批 2（W2）**：C-06 统一同意 → C-10 能力/代理同意（同一周，C-10 紧随 C-06）。
- **批 3（W3）**：C-04 关系与 guardian → C-05 授权收口。
- **批 4（W4）**：H-R2 孪生聚合 + C-02/C-03 人群与模式服务端化（共用 `care_subject_mode`/`care_subject_profile`）。
- **批 5（W5）**：架构一致性校验、文档收口、回归与门禁。

---

## 4. 里程碑计划（对应要求 2、3）

| 里程碑 | 周次（建议） | 交付 | 出口判据 |
| --- | --- | --- | --- |
| **M0 迁移卫生** | W1 前半（12-07~12-09） | 冻结 V41；确认下一版本 V42；`FlywayMigrationTest` 基线可用 | 迁移序列无重复；测试可执行 |
| **M1 主体层（C-01）** | W1（12-07~12-13） | V42 迁移 + `care_subject` 实体/Mapper/`CareSubjectService` + 只读查询 + 映射测试 | 迁移连续；elder 1:1 映射；旧行为不变 |
| **M2 同意与能力（C-06 + C-10）** | W2（12-14~12-20） | V43/V44 迁移 + `subject_consent` + `subject_consent_capacity` + 服务 + HTTP 入口 + 审计 | 同意/代理同意可写可查；负向测试通过 |
| **M3 关系与授权（C-04 + C-05）** | W3（12-21~12-27） | V45/V46 迁移 + `care_relationship` + guardian 扩展 + 授权 HTTP API + 权限矩阵测试 | 授权发放/撤销/查询可用；越权被拒 |
| **M4 孪生与人群（H-R2 + C-02 + C-03）** | W4（12-28~01-03） | V47/V48 迁移 + 孪生聚合接口 + 人群策略接口 + 前端接入 | 前端展示真实数据 + 来源/新鲜度；未接入降级 |
| **M5 收口** | W5（01-04~01-10） | 架构一致性校验、文档更新、全量回归、门禁评审 | §2.3 门禁全满足 |

---

## 5. 首批 6 项详细实施方案（对应要求 3）

### 5.1 C-01 统一主体层

**现状**：后端唯一照护主体是 `elder`（`entity/Elder.java:19`），家属/社区权限经 `family_elder` + `caregiver_authorization` 表达，无统一主体抽象（`audit/multi-population-domain.md` C-01）。

**目标**：建立 `care_subject` 主体层，`elder` 为 `subject_type='elder'` 之一；新表以 `subject_id` 关联，旧 `elder_id` 路径保持不变。

**迁移（建议 V42，可合并）**：

```sql
CREATE TABLE IF NOT EXISTS care_subject (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_type VARCHAR(16) NOT NULL COMMENT 'ELDER/FAMILY/COMMUNITY/GUARDIAN/DEVICE',
    ref_id BIGINT NULL COMMENT '关联既有表主键，如 elder.id/family_user.id',
    display_name VARCHAR(64) NULL,
    avatar VARCHAR(255) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/INACTIVE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_care_subject_type_ref (subject_type, ref_id),
    KEY idx_care_subject_ref (ref_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '统一照护主体';
```

**代码改动**：
- 新增 `entity/CareSubject.java`（`@TableName("care_subject")`，常量 `TYPE_ELDER` 等）。
- 新增 `mapper/CareSubjectMapper.java`（继承 `BaseMapper<CareSubject>`）。
- 新增 `service/CareSubjectService.java`：
  - `resolveOrNull(Long refId, String subjectType)`：按 `ref_id + subject_type` 查；
  - `resolveElderSubject(Long elderId)`：elder 专用解析，缺失时按需懒创建（写失败不阻断旧链路）；
  - `subjectIdOfElder(Long elderId)`：供新授权/同意表外键使用。
- 扩展 `FlywayMigrationTest` 表清单加入 `care_subject`。

**验收**：
- V41 → V42 迁移在 Docker 下成功，`care_subject` 存在。
- `elder.id` 与 `care_subject(subject_type='ELDER', ref_id=elder.id)` 1:1；无 elder 时查询返回空、不抛错。
- 旧 `/api/elder/**`、`/api/record/pending` 行为不变（回归）。

**回滚**：新表独立，可直接 `DROP TABLE care_subject`；旧链路不依赖该表。

---

### 5.2 C-06 统一知情同意

**现状**：无通用 `ConsentRecord`；仅 `family_user.privacy_consent_at/privacy_version`（V37）与定位域 `consent_by/consent_time`（`audit/multi-population-domain.md` C-06）。

**目标**：统一 `subject_consent` 表，覆盖「谁、对哪类事项、依哪版告知、以本人还是代理身份、同意/撤回」；各端均有入口，撤回留痕。

**迁移（建议 V43）**：

```sql
CREATE TABLE IF NOT EXISTS subject_consent (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_id BIGINT NOT NULL COMMENT 'care_subject.id',
    subject_type VARCHAR(16) NOT NULL COMMENT '事项主体类型，默认 ELDER',
    matter VARCHAR(32) NOT NULL COMMENT 'PRIVACY/LOCATION/PHOTO/MEDICATION/SERVICE 等',
    consent_version VARCHAR(20) NOT NULL COMMENT '告知版本',
    granted_by BIGINT NOT NULL COMMENT '同意操作人ID',
    granted_by_type VARCHAR(16) NOT NULL COMMENT 'SELF/FAMILY/GUARDIAN/COMMUNITY/ADMIN',
    is_proxy TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否代理同意',
    proxy_relation VARCHAR(32) NULL COMMENT '代理关系，如 guardianship',
    status VARCHAR(16) NOT NULL DEFAULT 'GRANTED' COMMENT 'GRANTED/REVOKED',
    valid_from DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_subject_consent_lookup (subject_id, matter, status),
    KEY idx_subject_consent_granted_by (granted_by_type, granted_by)
) ENGINE = INnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '统一知情同意记录';
```

**代码改动**：
- `entity/SubjectConsent.java` + `mapper/SubjectConsentMapper.java` + `service/SubjectConsentService.java`（`grant/revoke/activeConsent/hasValidConsent`）。
- 新增 HTTP 入口（建议 `SubjectConsentController`，路径 `/api/consent`）：查询本人同意、提交同意、撤回；写路径调 `audit`。
- 现有 `AuthController` 的 `POST /api/auth/privacy-consent` 与 `LocationService` 的 `consent_by` 写入改为**同步写 `subject_consent`**（双写过渡），旧字段保留。

**验收**：同意/撤回可写可查；`subject_consent` 有审计；旧隐私同意行为不变；撤回后 `hasValidConsent=false`。

**依赖**：C-01（`subject_id`）。

---

### 5.3 C-10 同意能力评估与代理同意

**现状**：无同意能力字段、无代理同意模型（`audit/multi-population-domain.md` C-10）。

**目标**：建立能力评估表 + 代理同意校验；无能力记录时不得默认代理；代理同意必须挂有效代理关系。

**迁移（建议 V44）**：

```sql
CREATE TABLE IF NOT EXISTS subject_consent_capacity (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_id BIGINT NOT NULL COMMENT 'care_subject.id',
    assessed_by BIGINT NULL COMMENT '评估人ID',
    assessed_by_type VARCHAR(16) NULL,
    capacity_level VARCHAR(16) NOT NULL COMMENT 'FULL/LIMITED/NONE/UNKNOWN',
    assessment_basis VARCHAR(200) NULL COMMENT '评估依据',
    valid_from DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_capacity_subject (subject_id, capacity_level)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '知情同意能力评估';
```

**代码改动**：
- `entity/SubjectConsentCapacity.java` + Mapper + `service/ConsentCapacityService.java`。
- 在 `SubjectConsentService` 写入代理同意前校验：`is_proxy=true` 时必须存在有效代理关系（`care_relationship.relation_type='guardianship'`）且被代理主体能力为 `LIMITED/NONE/UNKNOWN`；否则拒绝。
- 新增 HTTP 入口（评估提交/查询）+ 负向测试（无能力记录 → 拒绝默认代理）。

**验收**：代理同意负向测试通过（无代理关系/无能力记录被拒）；能力评估可查；审计完整。

**依赖**：C-01、C-06（强）；C-04（代理关系，弱依赖，可在 C-04 前用占位校验、C-04 后接真实关系）。

---

### 5.4 C-04 照护人主体与法律代理关系

**现状**：无 `guardian` 主体；`CaregiverAuthorization.granteeType` 仅 `FAMILY/COMMUNITY`（`CaregiverAuthorization.java:22-23`）；`family_elder` 仅表达家属↔老人。

**目标**：扩展 guardian 主体 + 法律代理关系；`grantee_type` 支持 `GUARDIAN`。

**迁移（建议 V45）**：

```sql
CREATE TABLE IF NOT EXISTS care_relationship (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    from_subject_id BIGINT NOT NULL COMMENT '关系发起方 care_subject.id',
    to_subject_id BIGINT NOT NULL COMMENT '关系对象 care_subject.id',
    relation_type VARCHAR(24) NOT NULL COMMENT 'BIND/GUARDIANSHIP/CARE_TEAM/DEVICE_OWNER',
    role VARCHAR(16) NULL COMMENT 'VIEWER/CAREGIVER/OWNER',
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    source VARCHAR(24) NULL COMMENT '来源端',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_care_relationship_pair (from_subject_id, to_subject_id, relation_type),
    KEY idx_care_relationship_to (to_subject_id, relation_type, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '主体间关系';
```

> `guardian` 账号可复用 `family_user` + `care_subject(subject_type='GUARDIAN')`，避免新建账号体系；是否独立账号待 C-04 详细设计确认。

**代码改动**：
- `entity/CareRelationship.java` + Mapper + `service/CareRelationshipService.java`。
- `CaregiverAuthorization` 增 `TYPE_GUARDIAN` 常量；`AuthorizationService.normalizeGranteeType` 放行 `GUARDIAN`。
- `FamilyElderService` 绑定/解绑时**双写** `care_relationship`（`BIND`），失败可补偿、以 subject 解析为准。

**验收**：绑定/解绑行为不变；`care_relationship` 写入可追溯；重复绑定幂等；guardian 授权可判定。

**依赖**：C-01。**被依赖**：C-05、C-10（代理关系）。

---

### 5.5 C-05 授权发放收口（只判不放 → 可放可撤）

**现状**：`AuthorizationService.grant/revoke/activeGrants`（`:292/:336/:349`）已实现，但**无任何 Controller/HTTP 调用方**（C-05）。

**目标**：授权发放/撤销/查询 HTTP API 上线，有生产调用方与审计。

**代码改动**：
- 新增 `CaregiverAuthorizationController`（建议 `/api/authorization`）：
  - `POST /grant`：发放（`@Valid` DTO，含 `granteeType/granteeId/elderId/domain/action/validUntil`）；
  - `POST /revoke`：撤销（按授权 id）；
  - `GET /active`：查询生效授权。
- 写路径调用 `AuthorizationService.grant/revoke` 并 `audit`；操作人取 `UserContext`。
- 新增权限矩阵测试（MockMvc）：family/elder/community/admin 四角色 × 关键端点，断言越权 403/拒绝。

**验收**：授权发放/撤销/查询可从 HTTP 触发；`data_access_log` 有写入；越权负向测试通过；旧 `elder_id` 路径兼容。

**依赖**：C-04（guardian 授权）。**回滚**：新 Controller 可整体下线，旧判定路径保留。

---

### 5.6 H-R2 数字孪生三层聚合

**现状**：无统一孪生状态层与聚合接口；前端「数字孪生三层视图」为硬编码文案，环境与设备层零映射（`audit/digital-twin.md` H-R2、H-C1/H-C3）。

**目标**：提供**只读**三层聚合接口（个体状态 / 环境与设备 / 照护关系），带数据来源、服务端更新时间、新鲜度（fresh/stale/offline/unknown）与可信度；前端接入真实数据，未接入维度显式降级（不称「孪生」、不推断未采集数据）。

**接口设计（建议）**：`GET /api/twin/overview?subjectId=`（或 `elderId=`，内部解析为 subject）
返回结构（示意）：

```json
{
  "subjectId": 1,
  "layers": {
    "individual": { "source": "medication_plan", "updatedAt": "...", "freshness": "fresh", "data": { } },
    "environmentDevice": { "source": "iot", "updatedAt": "...", "freshness": "offline", "data": { } },
    "careRelation": { "source": "care_relationship", "updatedAt": "...", "freshness": "fresh", "data": { } }
  }
}
```

**代码改动**：
- 新增 `controller/TwinOverviewController.java` + `service/TwinOverviewService.java`（只读聚合，不改权限语义；复用既有 `AuthorizationService` 做对象级校验）。
- 数据源：个体状态取 `today-plans`/生命体征；设备取 `iot_device` + `iot_event`（含 `source_type`，排除 simulator/demo）；环境无采集类型时返回 `unknown/offline`。
- 前端：`GuardianSpace.vue` 由硬编码改为消费聚合接口，标注来源/更新时间/新鲜度；`careModes.js` 保留 localStorage 兜底。
- 迁移（建议 V47/V48）：如需物化，可建 `twin_subject_state`；**首选无物化**，纯只读聚合，降低风险。

**验收**：聚合接口返回真实来源与新鲜度；未接入维度显式降级；前端不再出现「未接入」硬编码作为唯一来源；旧接口不回归。

**依赖**：C-01（统一口径，弱依赖，可先以 elderId 实现）。

---

## 6. 非首批 C-02 / C-03 处置（同属 8 项硬闭环）

| 编号 | 处置 | 共用载体 |
| --- | --- | --- |
| C-02 | 服务端人群策略驱动行为分支；前端模式切换服务端优先、localStorage 兜底 | `care_subject_mode` + `care_subject_profile`（V47） |
| C-03 | 守护模式配置服务端化，多设备同步、清缓存不丢 | `care_subject_mode`（V47） |

> C-02/C-03 与 H-R2 同在 W4 收口，避免与首批 6 项抢主体层与授权链路的关键路径。

---

## 7. 架构一致性校验（对应要求 4）

| 校验项 | 判据 | 频率 |
| --- | --- | --- |
| 迁移一致性 | 版本序列无重复、可从 V41 连续执行；`FlywayMigrationTest` 通过 | 每次迁移新增后 |
| 旧字段保护 | V1–V41 未被修改；旧 `elder_id` 字段未 drop/重命名 | 每次提交前 |
| 授权一致性 | 新增写路径均过 `AuthorizationService`；无「只判不放」新增 | 每次授权/同意改动后 |
| 命名一致性 | 新表/新实体遵循 `care_subject*` / `subject_consent*` 前缀；常量风格与 `CaregiverAuthorization` 一致 | 评审时 |
| 契约一致性 | API 文档与代码一致；DTO 校验注解与业务契约一致（不误把业务拒绝变 400） | 每次 API 改动后 |
| 测试一致性 | 无「报告标闭环而实物缺失」；测试基线只增不减 | 每里程碑 |

---

## 8. 文档更新清单（对应要求 4）

- 本方案：`docs/v2/PHASE_2_ARCHITECTURE_PLAN.md`（新建）。
- 迁移说明与回滚脚本：新增于 `docs/db/rollback/`（若目录不存在则随迁移新增）。
- API 契约：新增/更新 `docs/v2/api-inventory.md` 对应条目。
- 周度进度：`docs/v2/PHASE_2_WEEKLY_PROGRESS.md`（新建，见 §10）。
- 受保护边界（**不得修改**）：`.deploy/`、`docs/v2/audit/`、`docs/v2/PHASE_1_IMPLEMENTATION_PLAN.md`、`docs/agent-evaluation/v1/quality-300.*`。

---

## 9. 回归验证基线（对应要求 4）

| 资产 | 当前基线 | Phase 2 出口要求 |
| --- | --- | --- |
| 后端 `mvn -B clean test` | 990 通过 / 0 失败 / 2 跳过（Phase 1 后） | ≥ 基线，无新增失败 |
| 前端 `npx vitest run` | 40 文件全绿 | 全绿 |
| `FlywayMigrationTest` | Docker 缺失时跳过 | Docker 下实际执行且断言新表 |
| 旧 `elder_id` 路径 | 全量接口 | 契约测试通过，行为不变 |
| 越权/代理同意 | 无 | 负向测试通过 |

---

## 10. 周度同步机制（对应要求 5）

### 10.1 节奏

- **每周五**产出《Phase 2 周度进度》（W1~W5），写入 `docs/v2/PHASE_2_WEEKLY_PROGRESS.md`。
- 同步内容：本周计划 vs 实际、完成项证据链接、风险点、下周计划、需用户决策项。

### 10.2 周报模板

```markdown
## W<n>（日期区间）

### 完成项
- [编号] 交付物 | 证据（文件/测试/提交） | 结论

### 风险与阻塞
- 风险 | 影响 | 缓解 | 责任人

### 下周计划
- [编号] 计划交付 | 出口判据

### 待决策
- 问题 | 选项 | 建议
```

### 10.3 风险登记（初始）

| 风险 | 影响 | 缓解 | 责任人 |
| --- | --- | --- | --- |
| 双写（elder↔subject、旧同意字段↔subject_consent）不一致 | 授权判定错误 | 以 subject 解析为准；双写失败可补偿；审计可追溯；提供对账脚本 | 后端负责人 |
| 迁移在生产窗口不足 | 发布失败 | 迁移只新增；提供回滚脚本与预发演练 | 后端负责人 |
| 授权收口误伤旧路径 | 家属/社区功能不可用 | 旧 `elder_id` 路径保留；契约测试锁旧接口 | 后端负责人 + 测试 |
| 前端模式/孪生改造影响既有展示 | 前端回归 | 保留 localStorage 兜底与未接入降级；前端测试全绿 | 前端负责人 |
| 责任人未指派 | 节点顺延 | 本方案以角色标注，待用户指派后更新 | 用户 |

---

## 11. 变更记录

| 日期 | 变更 | 说明 |
| --- | --- | --- |
| 2026-12-07 | 建立方案 | 接收 8 项架构性 P0，定义验收标准、依赖、里程碑与首批 6 项实施方案；**未实施** |
