# H2 用药方案分组模型迁移脚本草案

> 日期：2026-12-04
> 范围：把“一药一时段”的 `medication_plan` 迁移为“用药方案（regimen）+ 时段计划（plan）”两级模型
> 关联：H1 用药计划生命周期、H4 重复校验、`dose_task` 应服剂次台账
> 状态：迁移草案，未接入 Flyway；需评审、备份、预演后再执行
> 配套脚本：[upgrade_medication_regimen_draft.sql](file:///e:/ICT/Medical/sql/upgrade_medication_regimen_draft.sql)

---

## 一、背景与目标

当前模型：

```text
medication_plan = 老人 + 药名 + 单次剂量 + 一个提醒时间
```

“一日三次”会写成 3 条计划，导致：

- 修改剂量要改 3 条，漏改就出现同一药不同剂量；
- 页面看到的是碎片化时段，不是“一个用药方案”；
- 复诊对比、相互作用、库存统计都要先按药名自行聚合；
- 无法表达疗程起止、餐前餐后、频次等医嘱信息。

目标模型：

```text
medication_regimen（用药方案）
  ├── elder_id / drug_id / medicine_name / dosage / frequency / meal_relation
  ├── start_date / end_date / status / version
  └── medication_plan（时段计划，1..N 条）
        ├── regimen_id
        ├── remind_time
        └── stock_quantity / units_per_dose / status
```

迁移原则：

1. **增量迁移**：只加表、加字段、加索引，不删除旧字段；旧代码可继续运行。
2. **历史不动**：`dose_task`、`voice_record` 不改写；只给 `medication_plan` 增加 `regimen_id`。
3. **先双写后切换**：应用先双写/双读，再切主读，最后清理。
4. **可回滚**：旧字段仍是完整数据源，回滚不依赖新表。

---

## 二、目标表结构

### 2.1 `medication_regimen`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | BIGINT PK | 方案 id |
| `elder_id` | BIGINT | 老人 id |
| `drug_id` | BIGINT NULL | 药品主数据 id，可为空 |
| `medicine_name` | VARCHAR(128) | 展示药名 |
| `normalized_name` | VARCHAR(128) | 归一化药名，用于分组/查重 |
| `dosage` | VARCHAR(64) | 单次剂量文本 |
| `units_per_dose` | INT | 每次用量（最小单位） |
| `frequency` | TINYINT | 每日次数，1~6 |
| `meal_relation` | VARCHAR(16) | 饭前/饭后/随餐/空腹，未知为空 |
| `start_date` | DATE | 疗程开始 |
| `end_date` | DATE | 疗程结束，长期为空 |
| `status` | TINYINT | 1 启用 / 0 停用 / 2 完成 |
| `source` | VARCHAR(32) | migration/manual/agent/voice |
| `version` | INT | 乐观锁 |
| `created_by` | BIGINT | 操作人 |
| `created_at` / `updated_at` | DATETIME | 时间戳 |

索引：

- `idx_regimen_elder_status (elder_id, status)`
- `idx_regimen_elder_name (elder_id, normalized_name)`
- `idx_regimen_drug (drug_id)`

### 2.2 `medication_plan` 增量字段

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `regimen_id` | BIGINT NULL | 所属方案 |
| `normalized_name` | VARCHAR(128) NULL | 归一化药名 |
| `version` | INT NOT NULL DEFAULT 0 | 乐观锁 |
| `end_date` | DATE NULL | 与 H1 共用 |
| `stopped_reason` | VARCHAR(255) NULL | 暂停/删除原因 |
| `deleted_at` | DATETIME NULL | 逻辑删除时间 |

索引：

- `idx_plan_regimen (regimen_id)`
- `idx_plan_elder_name_time (elder_id, normalized_name, remind_time)`

可选唯一约束（建议在去重完成后加）：

```sql
ALTER TABLE medication_plan
  ADD COLUMN active_slot VARCHAR(255)
    GENERATED ALWAYS AS (
      CASE WHEN deleted = 0 AND status = 1
           THEN CONCAT(elder_id, '|', normalized_name, '|', remind_time)
           ELSE NULL END
    ) STORED,
  ADD UNIQUE KEY uk_plan_active_slot (active_slot);
```

> MySQL 唯一索引允许多个 NULL，因此停用/删除的计划不会互相冲突。

---

## 三、数据映射规则

### 3.1 分组键

```text
elder_id + normalized_name + COALESCE(dosage,'') + units_per_dose
```

说明：

- `normalized_name` 使用与 `DrugCatalog.normalize` 一致的规则：去空格/标点、去常见剂型后缀、转大写。
- `dosage` 与 `units_per_dose` 参与分组，避免“同药不同剂量”被合并。
- 不建议把 `remark` 纳入分组键；备注差异不代表不同方案。

### 3.2 字段映射

| 目标字段 | 来源 |
| --- | --- |
| `medicine_name` | 组内最早一条的 `medicine_name` |
| `normalized_name` | 组内归一化药名 |
| `dosage` | 组内最早一条的非空 `dosage` |
| `units_per_dose` | 组内 `units_per_dose`（默认 1） |
| `frequency` | 组内启用计划的不同 `remind_time` 数；全停用时取历史不同时间数 |
| `meal_relation` | 从 `remark` 解析“饭前/饭后/随餐/空腹”，解析不到为空 |
| `start_date` | 组内 `MIN(DATE(created_at))` |
| `end_date` | 为空（长期），后续由 H1 维护 |
| `status` | 组内存在启用计划则为 1，否则 0 |
| `source` | `migration` |
| `drug_id` | 用药品主数据按归一化名匹配，匹配不到为空 |

### 3.3 计划映射

- 组内每条 `medication_plan` 都写入同一个 `regimen_id`。
- `normalized_name` 回填到每条计划。
- 旧字段 `medicine_name/dosage/remind_time` 保留，作为兼容与回滚依据。
- `status/deleted` 不变；迁移不改变计划是否启用。
- 已逻辑删除的计划也分配 `regimen_id`，保证历史可追溯；方案 `status` 由是否有启用计划决定。

### 3.4 重复与冲突处理

迁移前先识别：

```text
同一 elder_id + normalized_name + remind_time + status=1 + deleted=0
```

处理策略：

1. 保留 `id` 最小的一条为“保留计划”。
2. 其余复制到 `medication_plan_migration_conflict`，记录 `duplicate_of`。
3. 将重复计划置为 `status=0`，`stopped_reason='迁移去重：同药同时间重复计划'`。
4. 取消重复计划未来仍为 `PENDING` 的 `dose_task`，历史剂次不改写。
5. 迁移报告输出重复组数、影响计划数、取消剂次数，供人工复核。

> 不在迁移中物理删除任何计划或剂次。

### 3.5 药名归一化

SQL 只能做近似归一化；生产迁移建议用 Java 批处理调用 `DrugCatalog.normalize`，保证与线上查重、相互作用、知识图谱完全一致。

Java 迁移器建议：

```text
@Profile("migration")
CommandLineRunner:
  分页读取 medication_plan（每批 500）
  normalized = DrugCatalog.normalize(medicine_name)
  UPDATE medication_plan SET normalized_name = ? WHERE id = ?
  按分组键聚合，插入 medication_regimen
  回填 regimen_id
  输出每批进度与失败明细
```

---

## 四、迁移执行步骤

### 阶段 0：准备

1. 备份：

```sql
CREATE TABLE medication_plan_bak_20261204 LIKE medication_plan;
INSERT INTO medication_plan_bak_20261204 SELECT * FROM medication_plan;
```

2. 记录基线：

- `medication_plan` 总数、启用数、删除数；
- `dose_task` 总数、按状态计数；
- 固定日期区间的依从率快照（用于迁移后对比）；
- 药品库存总量。

3. 在预生产库完整演练一遍，记录耗时、锁等待、失败项。

### 阶段 1：DDL

执行脚本中的建表、加字段、加索引。建议：

- 使用 `ALGORITHM=INPLACE, LOCK=NONE`（MySQL 8 支持时）；
- 避开提醒高峰（如 07:00–09:00、19:00–21:00）；
- 大表加索引前确认磁盘与 `innodb_online_alter_log_max_size`。

### 阶段 2：回填

1. 回填 `normalized_name`（Java 批处理优先）。
2. 生成 `medication_regimen`。
3. 回填 `medication_plan.regimen_id`。
4. 处理重复计划并隔离。
5. 分批提交，每批 500 条；记录断点，可重入。

### 阶段 3：双写/双读

1. 应用发布支持 `regimen_id` 的版本，但功能开关关闭。
2. 新写入计划时同时写 `regimen_id`（若方案存在）和旧字段。
3. 读路径优先旧字段，后台比对新旧结果，输出差异日志。
4. 差异为 0 后，打开“按方案展示”开关。

### 阶段 4：切换与清理

1. 前端按方案聚合展示；旧字段继续保留。
2. 观察一个完整用药周期（至少 7 天）。
3. 确认无差异后，再评估是否删除旧字段；本草案不删除。

---

## 五、回滚方案

### 5.1 应用回滚

- 关闭 `regimen.grouping.enabled` 开关，恢复旧列表/旧写入路径。
- 旧字段仍然完整，应用无需回滚数据库即可工作。

### 5.2 数据回滚

迁移只做增量写入，除“重复计划置停用”外不改旧字段。若需完全回滚：

1. 停止写入。
2. 用备份表恢复 `medication_plan`：

```sql
REPLACE INTO medication_plan SELECT * FROM medication_plan_bak_20261204;
```

3. 删除新增表/字段/索引（在确认不再需要后）：

```sql
DROP TABLE IF EXISTS medication_regimen;
ALTER TABLE medication_plan
  DROP INDEX idx_plan_regimen,
  DROP INDEX idx_plan_elder_name_time,
  DROP COLUMN regimen_id,
  DROP COLUMN normalized_name,
  DROP COLUMN version,
  DROP COLUMN end_date,
  DROP COLUMN stopped_reason,
  DROP COLUMN deleted_at;
```

> 建议保留备份表至少 30 天；删除字段前再次全量备份。

### 5.3 重复计划回滚

- `medication_plan_migration_conflict` 保留原始行。
- 如需恢复，按 `duplicate_of` 将对应计划 `status` 恢复为 1，并重新物化未来剂次。

---

## 六、数据一致性校验

### 6.1 迁移前后计数

```sql
SELECT COUNT(*) AS total,
       SUM(status = 1 AND deleted = 0) AS active,
       SUM(deleted = 1) AS deleted
FROM medication_plan;

SELECT status, COUNT(*) FROM dose_task GROUP BY status;
```

迁移前后必须一致（重复计划置停用会导致 active 数变化，需在报告中单独说明）。

### 6.2 方案完整性

```sql
-- 未分配方案的计划，应为 0（或仅允许已删除历史）
SELECT COUNT(*) FROM medication_plan
WHERE deleted = 0 AND regimen_id IS NULL;

-- 方案频次与计划时段数一致
SELECT COUNT(*) FROM medication_regimen r
WHERE r.frequency <> (
  SELECT COUNT(DISTINCT p.remind_time)
  FROM medication_plan p
  WHERE p.regimen_id = r.id AND p.deleted = 0
);
```

### 6.3 重复槽位

```sql
SELECT elder_id, normalized_name, remind_time, COUNT(*) AS cnt
FROM medication_plan
WHERE status = 1 AND deleted = 0
GROUP BY elder_id, normalized_name, remind_time
HAVING cnt > 1;
```

结果必须为空。

### 6.4 业务口径

- 固定日期区间的依从率：迁移前后差值应为 0。
- `dose_task` 按日期/状态计数：除重复计划取消的未来 PENDING 外，应一致。
- 库存总量：迁移不改库存，应一致。
- 抽样 10 位老人，逐条比对“方案 → 时段 → 剂次”链路。

### 6.5 差异处理

- 任何非零差异必须阻断切换。
- 差异写入 `migration_diff_report`，包含表名、主键、字段、旧值、新值、原因。
- 人工复核后再决定“修正数据”还是“回滚”。

---

## 七、风险与限制

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| SQL 归一化与 Java 不一致 | 分组错误/重复漏检 | 生产用 Java 批处理；SQL 只做预检 |
| 同药不同剂量被合并 | 剂量展示错误 | 分组键包含 `dosage + units_per_dose` |
| 重复计划被误停用 | 少提醒 | 先隔离到冲突表，人工复核后再停用 |
| 大表 DDL 锁表 | 提醒延迟 | 在线 DDL、低峰执行、预演 |
| 迁移中断 | 部分数据未回填 | 批处理断点、幂等重入 |
| 双写不一致 | 新旧视图不同 | 差异日志、切换前必须为 0 |
| 历史疗程缺失 | 方案起止日期不准 | `start_date` 取最早计划创建日；`end_date` 留空由 H1 补 |

---

## 八、验收标准

1. `medication_plan` 中所有未删除计划都有 `regimen_id`。
2. 每个方案的 `frequency` 与启用时段数一致。
3. 无重复活跃槽位。
4. `dose_task` 历史数量与状态分布不变（重复计划取消的未来剂次除外，且有清单）。
5. 固定日期区间依从率迁移前后一致。
6. 前端可按方案聚合展示，且能展开到每个时段。
7. 回滚演练成功：关闭开关 + 恢复备份后，旧页面与旧接口正常。
8. 迁移报告、差异报告、冲突清单归档。

---

## 九、待确认问题

1. 同药不同商品名（如“拜阿司匹灵/阿司匹林”）是否合并为一个方案？建议按成分合并，但需产品确认。
2. 同药不同剂量（如早 1 片、晚半片）是否允许一个方案内多剂量？当前草案按剂量拆成多个方案。
3. 停药后重新开始，是恢复原方案还是新建方案？建议新建方案，保留历史。
4. 方案是否需要“医嘱来源/处方号”字段？如需要，在 H1/H2 一并设计。
5. 是否需要把 `dose_task` 也关联 `regimen_id`？建议先通过 `plan_id` 间接关联，避免大表改造。