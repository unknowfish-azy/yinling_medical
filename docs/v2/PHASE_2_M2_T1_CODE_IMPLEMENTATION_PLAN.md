# Phase 2 · M2 后端 T1 阶段 1 代码实现方案

| 项 | 内容 |
| --- | --- |
| 任务 | M2 后端 T1 阶段 1（`subject_consent` 迁移 + `matter` 枚举 + 配套校验/回滚） |
| 编制日期 | 2026-12-07 |
| 上游 | `PHASE_2_ARCHITECTURE_PLAN.md`（C-06）、`PHASE_2_M2_T1_EXECUTION_PLAN.md`（阶段 1） |
| 责任人 | 角色占位：后端开发负责人（主）、DBA/运维（迁移/回滚）、测试负责人（校验）、项目负责人（审查/上线窗口） |
| 状态 | **方案稿 + 阶段 1 迁移与枚举已落地并本地验证通过**；正式服务编码未启动（等待上线窗口确认） |

> 范围边界：本方案只覆盖 T1 **阶段 1**——`subject_consent` 表迁移（V43）、`matter` 枚举、回填/校验/回滚脚本。
> 阶段 2（`SubjectConsent` 实体/Mapper/Service/Controller、双写）不在本方案实施范围，仅给出接口契约占位，待阶段 1 评审与上线窗口确认后启动。

---

## 1. 阶段 1 范围界定

### 1.1 本阶段做（Done / To-do）

| # | 工作项 | 产物 | 状态 |
| --- | --- | --- | --- |
| S1 | `subject_consent` 建表 + 索引 | `src/main/resources/db/migration/V43__subject_consent.sql` | 已落地并验证 |
| S2 | 历史主体回填（ELDER/FAMILY/COMMUNITY） | 同上（`INSERT ... SELECT`） | 已落地并验证 |
| S3 | 历史同意回填（PRIVACY/LOCATION） | 同上 | 已落地并验证 |
| S4 | 回滚脚本 | `docs/db/rollback/U43__subject_consent_rollback.sql` | 已落地 |
| S5 | 配套校验 SQL（7 项 metric） | `docs/db/verify/V43__subject_consent_verify.sql` | 已落地 |
| S6 | `matter` 枚举 | `src/main/java/com/example/ylysh/common/ConsentMatter.java` | 已落地 |
| S7 | 迁移表清单断言扩展 | `FlywayMigrationTest` 表清单含 `subject_consent` | 已落地 |
| S8 | 本地全量迁移 + 校验执行 | 见 §8 执行记录 | 已通过 |

### 1.2 本阶段不做（明确排除）

- 不实现 `SubjectConsent` 实体/Mapper/Service/Controller（阶段 2）。
- 不改造旧 `AuthController` 隐私同意与 `LocationService` 的 `consent_by` 写入（阶段 2 双写）。
- 不新增 `GUARDIAN` 代理关系与能力校验（C-04/C-10，T4/T5）。
- 不新增 `PHOTO/MEDICATION/SERVICE` 事项（本轮仅 PRIVACY/LOCATION）。
- 不提交、不推送、不部署（项目硬边界）。

---

## 2. 模块划分

```
阶段 1
├── 数据库迁移      src/main/resources/db/migration/V43__subject_consent.sql
├── 回滚            docs/db/rollback/U43__subject_consent_rollback.sql
├── 校验            docs/db/verify/V43__subject_consent_verify.sql
├── 枚举            src/main/java/com/example/ylysh/common/ConsentMatter.java
└── 迁移测试        src/test/java/com/example/ylysh/migration/FlywayMigrationTest.java（扩展）
```

| 模块 | 职责 | 依赖 | 变更类型 |
| --- | --- | --- | --- |
| V43 迁移 | 建表、建索引、回填主体与历史同意 | V42 `care_subject` 已存在 | 新增 |
| 回滚脚本 | 删除 V43 新增对象，保留 C-01 主体行 | 无 | 新增 |
| 校验 SQL | 迁移后数据一致性核对，输出 metric/expected/actual | 迁移已执行 | 新增 |
| `ConsentMatter` | 事项枚举，落库值与枚举名一致 | 无 | 新增 |
| `FlywayMigrationTest` | 断言 V43 后 `subject_consent` 表存在 | 无 | 修改（表清单 +1） |

---

## 3. 核心逻辑设计

### 3.1 表结构（V43）

关键字段与约束：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint unsigned AI | 主键 |
| `subject_id` | bigint unsigned | 被同意主体 `care_subject.id`（逻辑外键，不建物理 FK，便于回滚与历史保留） |
| `subject_type` | varchar(16) | 冗余主体类型：ELDER/FAMILY/COMMUNITY |
| `matter` | varchar(32) | 事项：PRIVACY/LOCATION |
| `consent_version` | varchar(20) NULL | 告知版本；定位无版本时为空 |
| `granted_by` | bigint unsigned | 同意操作人 ID；0 表示历史数据无法确定具体操作人 |
| `granted_by_type` | varchar(16) | 操作人类型：SELF/FAMILY/COMMUNITY/ADMIN |
| `is_proxy` | tinyint(1) default 0 | 是否代理同意 |
| `proxy_relation` | varchar(32) NULL | 代理关系（C-10 使用） |
| `status` | varchar(16) default 'GRANTED' | GRANTED/REVOKED |
| `valid_from` / `valid_until` | datetime | 生效/失效时间 |
| `created_at` / `updated_at` | datetime | 审计时间 |

索引：`idx_subject_consent_lookup(subject_id, matter, status)`、`idx_subject_consent_granted_by(granted_by_type, granted_by)`。

**设计取舍**：`subject_id` 采用逻辑外键而非物理 `FOREIGN KEY`，原因：① 回填为跨表 `INSERT ... SELECT`，物理 FK 会放大迁移失败面；② 回滚只需 `DROP TABLE`，不级联影响 `care_subject`；③ 一致性由校验 SQL 与运行时服务保证。

### 3.2 回填逻辑（五段，全部幂等）

| 段 | 来源 | 目标 | 主体/事项 | 幂等条件 |
| --- | --- | --- | --- | --- |
| ① | `elder`（`deleted=0`） | `care_subject` | ELDER | `NOT EXISTS(care_subject WHERE type=ELDER AND ref_id=elder.id)` |
| ② | `family_user`（`deleted=0`） | `care_subject` | FAMILY | 同上（FAMILY） |
| ③ | `community_user`（`deleted=0`） | `care_subject` | COMMUNITY | 同上（COMMUNITY） |
| ④ | `family_user.privacy_consent_at IS NOT NULL` | `subject_consent` | FAMILY / PRIVACY | `NOT EXISTS(subject_consent WHERE subject_id=cs.id AND matter='PRIVACY' AND granted_by=fu.id)` |
| ⑤ | `elder_location_setting.consent_by` 非空且非「演示」 | `subject_consent` | ELDER / LOCATION | `NOT EXISTS(subject_consent WHERE subject_id=cs.id AND matter='LOCATION')` |

**⑤ 的同意人判定**（历史数据仅有文本 `consent_by`，无结构化操作人）：

```sql
CASE WHEN els.`consent_by` LIKE '%老人%' THEN e.`id` ELSE 0 END        -- granted_by
CASE WHEN els.`consent_by` LIKE '%老人%' THEN 'SELF' ELSE 'FAMILY' END -- granted_by_type
```

即：文本含「老人」→ 视为老人本人同意（`SELF`，`granted_by=elder.id`）；否则视为家属代同意（`FAMILY`，`granted_by=0`，因为历史文本无法定位到具体家属 ID）。演示默认值（含「演示」）不回填，避免把演示数据当成真实同意。

### 3.3 校验逻辑（迁移后立即执行，差异必须为 0）

| # | metric | expected | actual |
| --- | --- | --- | --- |
| 1 | `elder_subject_coverage` | `elder(deleted=0)` 数 | `care_subject(ELDER)` 数 |
| 2 | `family_subject_coverage` | `family_user(deleted=0)` 数 | `care_subject(FAMILY)` 数 |
| 3 | `community_subject_coverage` | `community_user(deleted=0)` 数 | `care_subject(COMMUNITY)` 数 |
| 4 | `privacy_consent_backfill` | `family_user.privacy_consent_at` 非空数 | `subject_consent(PRIVACY)` 数 |
| 5 | `location_consent_backfill` | `elder_location_setting` 有效 `consent_by` 数 | `subject_consent(LOCATION)` 数 |
| 6 | `orphan_subject_consent` | 0 | `subject_id` 不在 `care_subject` 的行数 |
| 7 | `duplicate_active_consent` | 0 | 同 `(subject_id, matter, granted_by, granted_by_type)` 多于 1 行的组数 |

> 判据：1~5 要求 `expected = actual`（等值，比「≥」更严，可提前暴露漏回填）；6、7 要求 `actual = 0`。

### 3.4 回滚逻辑

- 主脚本：`DROP TABLE IF EXISTS subject_consent`。
- V43 回填的 `care_subject` 行**保留**（属 C-01 主体数据，非 V43 独有），避免影响其他依赖 `care_subject` 的链路。
- 如需彻底清理回填主体行，提供注释形式的可选语句（默认不执行）。
- 前置：回滚前备份 `care_subject`、`family_user`、`elder_location_setting`。

---

## 4. 接口定义

### 4.1 数据库对象接口

见 §3.1 表结构；对外契约以 `docs/db/verify/V43__subject_consent_verify.sql` 的 7 个 metric 名为准。

### 4.2 Java 枚举接口：`ConsentMatter`

```java
public enum ConsentMatter {
    /** 隐私政策同意 */
    PRIVACY,
    /** 定位数据同意 */
    LOCATION;

    /**
     * 将落库字符串解析为枚举；空值或非法值返回 null（不抛异常）。
     * 与 EdaTaskStatus.parse 行为一致。
     */
    public static ConsentMatter parse(String value);
}
```

契约约定：
- 枚举名与 `subject_consent.matter` 落库值**逐字一致**（大写），禁止引入第二套口径。
- `parse(null)` / `parse("")` / `parse("   ")` → `null`。
- `parse` 大小写不敏感（内部 `trim().toUpperCase()`）。
- 非法值（如 `PHOTO`）→ `null`，由调用方决定拒绝或忽略。
- 扩展规则：后续新增事项保持全大写命名，且必须同步 `V43` 注释与本枚举 Javadoc。

### 4.3 校验 SQL 输出契约

每行输出三列：`metric`（字符串）、`expected`（长整型）、`actual`（长整型）。人工核对或脚本断言均按此契约。

### 4.4 阶段 2 预留接口契约（仅占位，本阶段不实现）

| 层 | 接口 | 说明 |
| --- | --- | --- |
| Service | `SubjectConsentService.grant(...)` / `revoke(...)` / `activeConsent(subjectId, matter)` / `hasValidConsent(subjectId, matter)` | 阶段 2 实现 |
| Controller | `GET /api/consent/active`、`POST /api/consent/grant`、`POST /api/consent/revoke`、`GET /api/consent/list` | 阶段 2 实现 |
| 双写 | 旧 `AuthController` 隐私同意、`LocationService` 定位 `consent_by` 同步写 `subject_consent` | 阶段 2 实现 |

---

## 5. 边界情况处理

| # | 场景 | 处理策略 |
| --- | --- | --- |
| B1 | 空库（无 elder/family/community） | 五段 `INSERT ... SELECT` 均影响 0 行，校验 1~5 的 expected/actual 同为 0，通过 |
| B2 | 重复执行迁移 | Flyway 版本表控制只执行一次；脚本内 `NOT EXISTS` 幂等，手工重跑也不产生第二行 |
| B3 | `consent_by` 为演示默认值 | `NOT LIKE '%演示%'` 排除，不进 `subject_consent` |
| B4 | `consent_by` 含「老人」但无法确认是老人本人 | 统一按 `SELF` + `granted_by=elder.id` 回填；如需更严格可后续人工修正 |
| B5 | `consent_by` 为其他文本（如「家属」） | 按 `FAMILY` + `granted_by=0` 回填；`granted_by=0` 表示历史无法确定具体操作人 |
| B6 | `family_user.privacy_version` 为空 | `consent_version` 允许 NULL，回填 NULL |
| B7 | `elder_location_setting.consent_time` 为空 | 该列可空，`valid_from` 落 NULL；校验不依赖该列 |
| B8 | 主体重复注册 | `care_subject` 唯一键 `uk_care_subject_type_ref` 兜底；回填 `NOT EXISTS` 先行 |
| B9 | 迁移中途中断 | Flyway 事务/版本表记录，重试从断点继续；已回填段幂等，未执行段补齐 |
| B10 | 字符集/排序规则 | 建表 `DEFAULT CHARSET=utf8mb4`；连接 `SET NAMES utf8mb4`（见 `application.yml`） |
| B11 | 大表回填性能 | 回填走 `INSERT ... SELECT`，单语句批量；`care_subject` 有唯一键，同意表有 lookup 索引 |
| B12 | 并发迁移（多实例同时启动） | Flyway `flyway_schema_history` 锁保证单实例执行；`baseline-on-migrate` 兼容既有库 |

---

## 6. 风险点说明

| # | 风险 | 影响 | 缓解 | 回滚 |
| --- | --- | --- | --- | --- |
| R1 | 回填漏项（主体/同意覆盖不足） | 同意链路口径缺失 | 校验 1~5 等值判据 + 孤儿校验 | 修数后重校验；必要时回滚 V43 |
| R2 | 演示数据被误当真实同意 | 合规风险 | `NOT LIKE '%演示%'` 排除 | 删除误回填行 |
| R3 | 历史 `consent_by` 语义模糊 | 操作人归属不准 | 用 `granted_by=0` 显式标记「未知」 | 人工修正 |
| R4 | 逻辑外键无 DB 强约束 | 可能产生孤儿 | 校验 6 + 服务层写入前校验 | 清理孤儿行 |
| R5 | 迁移中断 | 版本不一致 | Flyway 版本表 + 幂等脚本 | 从 checkpoint 重试，或回滚至 V42 |
| R6 | 双写不一致（阶段 2） | 新旧口径分叉 | 对账脚本连续 3 周期差异=0 | 关闭双写开关，回退旧路径 |
| R7 | 回滚误删 C-01 主体 | 影响其他链路 | 回滚脚本默认保留主体行 | 从备份恢复 |

---

## 7. 测试覆盖要求

### 7.1 迁移/结构测试

| 用例 | 判据 |
| --- | --- |
| V1→V43 连续迁移 | `FlywayMigrationTest` 执行成功，`migrationsExecuted > 0` |
| `subject_consent` 表存在 | `FlywayMigrationTest` 表清单断言 = 1 |
| 索引存在 | 迁移后查 `information_schema.statistics` 含两个索引 |
| 回滚可执行 | 预发库执行 `U43` 后 `subject_consent` 不存在，`care_subject` 行保留 |

### 7.2 数据校验测试

| 用例 | 判据 |
| --- | --- |
| 主体回填覆盖 | 校验 1~3 的 expected = actual |
| 同意回填覆盖 | 校验 4~5 的 expected = actual |
| 孤儿 = 0 | 校验 6 actual = 0 |
| 重复 = 0 | 校验 7 actual = 0 |
| 幂等重跑 | 手工重跑 V43 回填段，行数不增 |

### 7.3 枚举单元测试

| 用例 | 判据 |
| --- | --- |
| `parse("PRIVACY")` / `parse("LOCATION")` | 返回对应枚举 |
| `parse("privacy")` / `parse(" location ")` | 大小写/空白不敏感，返回对应枚举 |
| `parse(null)` / `parse("")` / `parse("PHOTO")` | 返回 `null` |
| 枚举名与落库值一致 | 遍历 `values()` 断言 `name()` 属于 `{PRIVACY, LOCATION}` |

### 7.4 回归要求

- 后端 `mvn -B clean test`：通过数 ≥ 995，失败 = 0，跳过 ≤ 2（Testcontainers/Docker 相关）。
- 前端 `npx vitest run` 全绿（本阶段不涉及前端，仅确认无回归）。
- 旧 `/api/auth/privacy-consent` 与定位 `consent_by` 路径行为不变（阶段 2 双写后复测）。

---

## 8. 执行记录（阶段 1 已完成部分）

| 项 | 结果 |
| --- | --- |
| 迁移执行 | 本地 `127.0.0.1:3307/ylysh_t1_verify` 全量执行 V1→V43，**43 个迁移全部成功**，耗时约 10.9s |
| 表存在断言 | `subject_consent` 存在 |
| 校验 1~5 | expected = actual（5/5 通过） |
| 校验 6 孤儿 | 0 |
| 校验 7 重复 | 0 |
| 测试结论 | `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0 · BUILD SUCCESS` |
| 临时验证资产 | 已清理（`t1-verify.log`、临时本地验证测试）；持久校验由 `FlywayMigrationTest` + `V43__subject_consent_verify.sql` 承担 |

> 说明：本机 Docker 不可用，`FlywayMigrationTest`（Testcontainers）按设计跳过；迁移正确性由上述本地 MySQL 8 实例全量执行覆盖。

---

## 9. 待确认项（阻塞阶段 2 正式编码）

1. ~~**上线窗口**~~ **已确认（2026-12-07）**：M2 验收签字（12-23 18:00）后 T+0~T+1 低峰执行；阶段 1 之后的正式服务编码据此可启动，仍待本方案评审通过。
2. 本方案（尤其是 §3.2 ⑤ 的历史操作人归属、§3.1 逻辑外键取舍）需评审确认。
3. 阶段 2 接口契约（§4.4）需评审确认后再实现。
