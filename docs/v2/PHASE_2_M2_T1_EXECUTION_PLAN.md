# Phase 2 · M2 后端 T1 执行计划与验收标准

| 项 | 内容 |
| --- | --- |
| 任务 | M2 后端开发 T1（subject_consent 迁移 + C-06 服务入口） |
| 编制日期 | 2026-12-07 |
| 上游 | `PHASE_2_ARCHITECTURE_PLAN.md`、`PHASE_2_M2_SCHEDULE.md`（T1/T2/T3） |
| 责任人 | 角色占位：后端开发负责人（主）、测试负责人（副）、DBA/运维（迁移与回滚）、项目负责人（确认） |
| 状态 | **执行计划稿，未实施**；时间节点沿用 M2 锁定排期 |

> 范围边界：本任务只覆盖 **C-06 统一知情同意** 与 **C-10 所需的最小主体数据回填**。`GUARDIAN` 代理关系与授权发放（C-04/C-05）不在 T1；C-10 能力评估（V44）由 T4/T5 承接。

---

## 1. 执行计划（六阶段）

### 阶段 0 · 开发准备

| 项 | 内容 |
| --- | --- |
| 工作内容 | 冻结 `subject_consent` 表结构与枚举（`matter` 事项本轮仅落地 **PRIVACY/LOCATION** 两项；`granted_by_type`：SELF/FAMILY/COMMUNITY/ADMIN）；确认 M2 角色范围；确认回滚脚本目录与预发环境 |
| 依赖 | M2 启动会；`care_subject`（V42）已就绪 |
| 时间节点 | 2026-12-14（周一）10:00 ~ 12:00 |
| 责任人 | 后端开发负责人（主导）、项目负责人（确认） |
| 出口判据 | 表结构/枚举评审通过；预发库与回滚目录就绪 |

### 阶段 1 · 迁移脚本开发（V43）

| 项 | 内容 |
| --- | --- |
| 工作内容 | 编写 `V43__subject_consent.sql`（建表 + 索引）；编写数据回填与校验 SQL；编写回滚脚本；本地/Testcontainers 验证 |
| 依赖 | 阶段 0 完成 |
| 时间节点 | 2026-12-14 ~ 2026-12-15 |
| 责任人 | 后端开发负责人、DBA/运维 |
| 出口判据 | V41→V43 连续迁移成功；`FlywayMigrationTest` 断言含 `subject_consent`；校验 SQL 差异 = 0；回滚脚本在预发库可执行且可复原 |

### 阶段 2 · C-06 服务改造

| 项 | 内容 |
| --- | --- |
| 工作内容 | `SubjectConsent` 实体/Mapper/Service（`grant/revoke/activeConsent/hasValidConsent`）；`SubjectConsentController`（查询/提交/撤回）；旧隐私同意与定位 `consent_by` 双写；一致性校验与异常处理 |
| 依赖 | 阶段 1 完成 |
| 时间节点 | 2026-12-14 ~ 12-16（与服务入口联调并行） |
| 责任人 | 后端开发负责人 |
| 出口判据 | 接口端到端可写可查可撤回；审计有写入；旧路径行为不变；单元/契约测试通过 |

### 阶段 3 · 联调测试

| 项 | 内容 |
| --- | --- |
| 工作内容 | 前后端联调同意管理/撤回/能力评估入口；异常与越权场景联调 |
| 依赖 | 阶段 2 完成、前端 T6 就绪 |
| 时间节点 | 2026-12-17 18:00 ~ 12-18 18:00 |
| 责任人 | 后端 + 前端开发负责人、测试负责人 |
| 出口判据 | 端到端链路打通；无阻塞缺陷 |

### 阶段 4 · 预发布验证

| 项 | 内容 |
| --- | --- |
| 工作内容 | 预发库执行 V43 + 回填；对账脚本比对；性能抽样；回滚演练；全量回归 |
| 依赖 | 阶段 3 完成 |
| 时间节点 | 2026-12-19 ~ 2026-12-22（测试执行周期内） |
| 责任人 | 测试负责人（执行）、DBA/运维（迁移/回滚）、后端（修复） |
| 出口判据 | 验收标准（§5）全部达标；回滚演练成功；无 S1/S2 遗留 |

### 阶段 5 · 正式上线生效

| 项 | 内容 |
| --- | --- |
| 工作内容 | 备份 → 执行 V43 → 校验 → 开启双写 → 观察期 → 收尾 |
| 依赖 | M2 验收（12-23）通过 + 用户单独批准上线 |
| 时间节点 | M2 验收签字（12-23 18:00）后 **T+0 ~ T+1 低峰**执行（2026-12-07 确认） |
| 责任人 | 项目负责人（审批）、DBA/运维（执行）、后端（值守） |
| 出口判据 | 生产校验差异 = 0；核心接口可用性 100%；观察期内无回滚触发 |

> 约束：遵循项目硬边界，本阶段**不提交、不推送、不部署**；正式上线须用户在 M2 验收后单独指令。

---

## 2. 角色范围与实名字段映射

### 2.1 M2 角色范围

| 类别 | 取值 | 说明 |
| --- | --- | --- |
| 被同意主体 `subject_id` | `ELDER` | M2 唯一被同意主体；映射 `care_subject(subject_type='ELDER', ref_id=elder.id)` |
| 操作人 `granted_by_type` | `SELF` / `FAMILY` / `COMMUNITY` / `ADMIN` | `GUARDIAN` 待 C-04，不在 T1 |

### 2.2 操作人实名映射表

| granted_by_type | 操作人 ID 来源 | 主体表 | 校验来源 |
| --- | --- | --- | --- |
| SELF | `elder.id` | `elder` | `UserContext` 老人令牌 |
| FAMILY | `family_user.id` | `family_user` | `UserContext` 家属令牌 |
| COMMUNITY | `community_user.id` | `community_user` | `UserContext` 社区令牌 |
| ADMIN | `admin_user.id` | `admin_user` | `UserContext` 管理端令牌 |

> `granted_by` 存操作人 ID；`subject_id` 存被同意主体 `care_subject.id`。两者分离，避免把「谁同意」与「对谁同意」混用。

### 2.3 各角色实名数据初始化（回填）

| 主体类型 | 回填来源 | 初始化内容 |
| --- | --- | --- |
| ELDER | `elder` | 每个 elder → `care_subject(TYPE_ELDER, ref_id=elder.id, display_name=elder.name)` |
| FAMILY | `family_user` | 每个 family_user → `care_subject(TYPE_FAMILY, ref_id, display_name)` |
| COMMUNITY | `community_user` | 每个 community_user → `care_subject(TYPE_COMMUNITY, ref_id, display_name)` |

> 回填在 V43 迁移内以 `INSERT ... SELECT` 完成（幂等：`INSERT IGNORE` 或先判存在）；`ADMIN` 仅在需要作为操作人时按需注册，不批量建主体。

---

## 3. 技术要求

### 3.1 subject_consent 迁移（V43）

**表结构要点**：`subject_id`(FK 逻辑关联 care_subject)、`subject_type`、`matter`、`consent_version`、`granted_by`、`granted_by_type`、`is_proxy`、`proxy_relation`、`status(GRANTED/REVOKED)`、`valid_from/valid_until`、`created_at/updated_at`；索引 `(subject_id, matter, status)`、`(granted_by_type, granted_by)`。

**数据校验**（迁移后立即执行，差异必须为 0）：
1. 主体覆盖：`elder` 总数 = `care_subject(TYPE_ELDER)` 行数；family/community 同理。
2. 历史同意回填：`family_user.privacy_consent_at` 非空记录数 ≤ `subject_consent(matter='PRIVACY', granted_by_type='FAMILY')` 记录数（一一对应允许 ≥）。
3. 定位同意回填：`elder_location_setting.consent_by` 非空且非「演示」值 → 对应 `subject_consent(matter='LOCATION')` 存在。
4. 孤儿校验：`subject_consent.subject_id` 全部存在于 `care_subject`。
5. 重复校验：同一 `(subject_id, matter, granted_by, granted_by_type, consent_version)` 无重复生效行。

**增量同步逻辑**：
- 迁移时一次性回填历史同意（`INSERT ... SELECT`）。
- 运行时**双写**：旧 `AuthController` 隐私同意、`LocationService` 定位 consent 写入时，同步写 `subject_consent`；旧字段保留、语义不变。
- 提供**对账脚本** `scripts/consent/consent_reconcile.sql`（或等价查询），每日/每次发布后比对旧字段与新表，差异输出告警。

**回滚方案**：
- 脚本：`docs/db/rollback/V43_rollback__subject_consent.sql`（`DROP TABLE subject_consent`；如需可 `DROP` 回填的 care_subject 行，但**保留**既有主体）。
- 前置：上线前备份 `care_subject`、`family_user`、`elder_location_setting`。
- 回滚触发：校验差异 > 0 且 30 分钟内未修复；或核心接口错误率 > 1%。

### 3.2 C-06 服务入口

**接口**（建议 `SubjectConsentController`，`/api/consent`）：
- `GET /active?subjectId=&matter=`：查询生效同意。
- `POST /grant`：提交同意（`@Valid` DTO）。
- `POST /revoke`：撤回（按同意 id 或 subject+matter）。
- `GET /list?subjectId=`：同意历史（审计用）。

**一致性校验**：
- 写入前校验 `subject_id` 存在且 `status=ACTIVE`；`granted_by` 与令牌身份一致（防伪造）。
- 撤回幂等：重复撤回返回成功或明确「已撤回」，不产生第二行。
- 双写一致性：旧字段写入成功而新表失败 → 记录补偿队列/告警，不静默丢弃。

**异常处理**：
- 参数缺失/非法 → 400（`MethodArgumentNotValidException` 已统一处理）。
- 主体不存在 → `Result.fail` 业务码，不抛 500。
- 越权（操作人无该主体写权限）→ 拒绝并审计。
- DB 异常 → 事务回滚，返回「服务暂时不可用」，不留脏数据。

---

## 4. 验收标准（量化）

### 4.1 功能正确性

| 指标 | 标准 |
| --- | --- |
| 同意/撤回/查询接口用例 | 通过率 **100%** |
| 负向用例 | ≥ 6 条（越权、过期、无能力代理、重复撤回、字段缺失、版本不一致）且全过 |
| 审计写入 | 每次 grant/revoke 产生 1 条 `data_access_log`/审计记录，覆盖率 **100%** |

### 4.2 数据准确性

| 指标 | 标准 |
| --- | --- |
| 主体回填覆盖率 | elder/family/community = **100%**（差异 0） |
| 历史同意回填 | 旧字段非空记录 **100%** 有对应新表记录 |
| 双写一致性 | 对账差异 = **0**（连续 3 个对账周期） |
| 孤儿/重复 | = **0** |

### 4.3 性能

| 指标 | 标准 |
| --- | --- |
| `GET /api/consent/active` | P95 ≤ **200 ms**（表内 ≤ 10 万行） |
| `POST /api/consent/grant` | P95 ≤ **300 ms** |
| V43 迁移执行 | ≤ **30 s**（10 万级数据量） |

### 4.4 兼容性

| 指标 | 标准 |
| --- | --- |
| 旧 `/api/auth/privacy-consent` | 行为不变，契约测试全过 |
| 定位 `consent_by` | 旧字段保留、语义不变 |
| 旧 `elder_id` 路径 | 无回归；后端测试 ≥ 995 通过、0 失败 |
| 前端 | `npx vitest run` 全绿 |

### 4.5 异常场景覆盖

至少覆盖：DB 不可用、重复写入（幂等）、并发撤回、跨角色越权、字段缺失、告知版本不一致、迁移中断重试。

---

## 5. 上线排期关键节点与生效触发条件

| 节点 | 时间 | 判定 |
| --- | --- | --- |
| T1 代码完成 | 2026-12-16 18:00 | 阶段 2 出口判据 |
| 联调完成 | 2026-12-18 18:00 | 阶段 3 出口判据 |
| 预发布验证通过 | 2026-12-22 18:00 | §4 全达标 |
| M2 验收 | 2026-12-23 18:00 | 干系人签字 |
| **正式生效** | M2 验收后 T+0~T+1 低峰 | 备份→迁移→校验→开双写→观察 24h |

**生效触发条件**（全部满足）：M2 验收签字；预发回滚演练成功；生产备份完成；变更窗口获批；值守人员到位。

---

## 6. 风险预案与回滚

| 风险 | 触发信号 | 预案 | 回滚 |
| --- | --- | --- | --- |
| 回填数据不一致 | 校验差异 > 0 | 暂停上线，修数后重校验 | 执行 V43 回滚脚本，恢复备份 |
| 双写失败 | 补偿队列堆积 | 告警 + 人工补偿 | 关闭双写开关，回退旧路径 |
| 迁移中断 | Flyway 校验失败 | 修复脚本，从 checkpoint 重试 | 回滚至 V42 |
| 性能不达标 | P95 超阈值 | 加索引/优化查询后复测 | 不影响旧路径，可只回退新接口 |
| 越权写入 | 负向用例失败 | 阻断上线，修复权限校验 | 新接口下线，旧路径保留 |

**回滚总则**：新表/新接口独立，旧链路始终保留；任何回滚以「旧路径可服务」为底线，回滚后重跑全量回归。

---

## 7. 交付物清单与验证通过判定

| # | 交付物 | 验证方式 | 通过判定 |
| --- | --- | --- | --- |
| D1 | `V43__subject_consent.sql` | Testcontainers 迁移 | V41→V43 连续成功；测试断言含新表 |
| D2 | 回填 + 校验 SQL | 预发库执行 | 差异 = 0 |
| D3 | 对账脚本 | 预发比对 | 连续 3 周期差异 = 0 |
| D4 | 回滚脚本 | 预发演练 | 可回滚且旧数据复原 |
| D5 | `SubjectConsent` 实体/Mapper/Service | 单元测试 | 全过 |
| D6 | `SubjectConsentController` | MockMvc 契约 + 负向 | 通过率 100% |
| D7 | 双写适配（隐私/定位） | 回归 + 对账 | 旧行为不变，差异 = 0 |
| D8 | T1 验收记录 | 评审 | §4 全达标 + 签字 |

**整体验证通过判定**：D1~D8 全部通过；§4 五类指标达标；无未登记遗留；旧路径零回归。

---

## 8. 待用户确认项

1. 是否按本计划**立即开始 T1 编码**（阶段 1 迁移脚本）。
2. `matter` 事项枚举：本轮仅落地 PRIVACY/LOCATION，PHOTO/MEDICATION/SERVICE 为后续阶段规划项，本轮不扩展（如需扩展请显式提出）。
3. ~~正式上线窗口与批准人~~ **已确认（2026-12-07）**：M2 验收后 T+0~T+1 低峰执行；批准人仍为项目负责人。
