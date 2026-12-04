-- =============================================================================
-- H2 用药方案分组模型迁移脚本（草案）
-- 日期：2026-12-04
-- 数据库：MySQL 8.0+
-- 说明：
--   1. 本脚本是草案，未接入 Flyway，请勿直接在生产执行。
--   2. 只做增量 DDL + 可重入回填；不删除旧字段、不物理删除计划/剂次。
--   3. 生产建议先用 Java 批处理调用 DrugCatalog.normalize 精确回填
--      normalized_name，再执行本脚本的分组与回填部分。
--   4. 执行前必须备份 medication_plan / dose_task，并在预生产完整演练。
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 0. 备份与基线（执行一次）
-- -----------------------------------------------------------------------------
CREATE TABLE medication_plan_bak_20261204 LIKE medication_plan;
INSERT INTO medication_plan_bak_20261204 SELECT * FROM medication_plan;

CREATE TABLE dose_task_bak_20261204 LIKE dose_task;
INSERT INTO dose_task_bak_20261204 SELECT * FROM dose_task;

-- 记录基线（人工保存结果）
SELECT COUNT(*) AS plan_total,
       SUM(status = 1 AND deleted = 0) AS plan_active,
       SUM(deleted = 1) AS plan_deleted
FROM medication_plan;

SELECT status, COUNT(*) AS cnt FROM dose_task GROUP BY status;

-- -----------------------------------------------------------------------------
-- 1. 新建用药方案表
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS medication_regimen (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    elder_id        BIGINT       NOT NULL,
    drug_id         BIGINT       NULL,
    medicine_name   VARCHAR(128) NOT NULL,
    normalized_name VARCHAR(128) NOT NULL,
    dosage          VARCHAR(64)  NOT NULL DEFAULT '',
    units_per_dose  INT          NOT NULL DEFAULT 1,
    frequency       TINYINT      NOT NULL DEFAULT 1,
    meal_relation   VARCHAR(16)  NULL,
    start_date      DATE         NULL,
    end_date        DATE         NULL,
    status          TINYINT      NOT NULL DEFAULT 1,
    source          VARCHAR(32)  NOT NULL DEFAULT 'migration',
    version         INT          NOT NULL DEFAULT 0,
    created_by      BIGINT       NULL,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
                                 ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_regimen_group (elder_id, normalized_name, dosage, units_per_dose),
    KEY idx_regimen_elder_status (elder_id, status),
    KEY idx_regimen_elder_name (elder_id, normalized_name),
    KEY idx_regimen_drug (drug_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4
  COMMENT = '用药方案：一药一剂量一频次，1..N 条时段计划';

-- -----------------------------------------------------------------------------
-- 2. medication_plan 增量字段与索引
-- -----------------------------------------------------------------------------
ALTER TABLE medication_plan
    ADD COLUMN regimen_id      BIGINT       NULL COMMENT '所属用药方案' AFTER id,
    ADD COLUMN normalized_name VARCHAR(128) NULL COMMENT '归一化药名' AFTER medicine_name,
    ADD COLUMN version         INT          NOT NULL DEFAULT 0 COMMENT '乐观锁' AFTER deleted,
    ADD COLUMN end_date        DATE         NULL COMMENT '疗程结束日期' AFTER start_date,
    ADD COLUMN stopped_reason  VARCHAR(255) NULL COMMENT '暂停/删除原因' AFTER status,
    ADD COLUMN deleted_at      DATETIME     NULL COMMENT '逻辑删除时间' AFTER stopped_reason;

ALTER TABLE medication_plan
    ADD KEY idx_plan_regimen (regimen_id),
    ADD KEY idx_plan_elder_name_time (elder_id, normalized_name, remind_time);

-- -----------------------------------------------------------------------------
-- 3. 近似回填 normalized_name（仅用于预检；生产以 Java 批处理结果为准）
--    MySQL 无法完全复刻 DrugCatalog.normalize，故此处只做临时归一化。
-- -----------------------------------------------------------------------------
UPDATE medication_plan
SET normalized_name = UPPER(
        REGEXP_REPLACE(
            REGEXP_REPLACE(
                REGEXP_REPLACE(medicine_name, '[[:space:][:punct:]，。；：、（）【】《》·]', ''),
                '(肠溶片|缓释片|控释片|分散片|咀嚼片|胶囊|片剂|注射液|口服液|颗粒|滴丸|软胶囊|乳膏|凝胶)$', ''
            ),
            '^[0-9]+(mg|g|ml|片|粒|袋)$', ''
        )
    )
WHERE normalized_name IS NULL
  AND medicine_name IS NOT NULL;

-- -----------------------------------------------------------------------------
-- 4. 生成用药方案（按老人 + 归一化药名 + 剂量 + 每次用量分组）
-- -----------------------------------------------------------------------------
INSERT INTO medication_regimen
    (elder_id, medicine_name, normalized_name, dosage, units_per_dose,
     frequency, meal_relation, start_date, end_date, status, source)
SELECT
    p.elder_id,
    MIN(p.medicine_name)                                   AS medicine_name,
    p.normalized_name,
    COALESCE(MIN(NULLIF(p.dosage, '')), '')                AS dosage,
    COALESCE(p.units_per_dose, 1)                          AS units_per_dose,
    LEAST(6, GREATEST(1,
        GREATEST(
            COUNT(DISTINCT CASE WHEN p.status = 1 AND p.deleted = 0 THEN p.remind_time END),
            COUNT(DISTINCT p.remind_time)
        )
    ))                                                     AS frequency,
    NULL                                                   AS meal_relation,
    MIN(DATE(p.created_at))                                AS start_date,
    NULL                                                   AS end_date,
    MAX(CASE WHEN p.status = 1 AND p.deleted = 0 THEN 1 ELSE 0 END) AS status
    ,
    'migration'                                            AS source
FROM medication_plan p
WHERE p.normalized_name IS NOT NULL
GROUP BY p.elder_id, p.normalized_name, COALESCE(p.dosage, ''), COALESCE(p.units_per_dose, 1)
ON DUPLICATE KEY UPDATE
    frequency  = VALUES(frequency),
    start_date = LEAST(COALESCE(start_date, VALUES(start_date)), VALUES(start_date)),
    status     = GREATEST(status, VALUES(status)),
    updated_at = CURRENT_TIMESTAMP;

-- -----------------------------------------------------------------------------
-- 5. 回填 regimen_id
-- -----------------------------------------------------------------------------
UPDATE medication_plan p
JOIN medication_regimen r
  ON p.elder_id = r.elder_id
 AND p.normalized_name = r.normalized_name
 AND COALESCE(p.dosage, '') = r.dosage
 AND COALESCE(p.units_per_dose, 1) = r.units_per_dose
SET p.regimen_id = r.id
WHERE p.regimen_id IS NULL;

-- -----------------------------------------------------------------------------
-- 6. 识别并隔离“同药同时间”的重复启用计划
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS medication_plan_migration_conflict (
    id            BIGINT       NOT NULL,
    duplicate_of  BIGINT       NOT NULL,
    migration_note VARCHAR(255) NULL,
    PRIMARY KEY (id),
    KEY idx_conflict_duplicate_of (duplicate_of)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4
  COMMENT = '迁移期重复计划隔离清单';

INSERT INTO medication_plan_migration_conflict (id, duplicate_of, migration_note)
SELECT d.id, d.keep_id, 'duplicate active slot'
FROM (
    SELECT id,
           FIRST_VALUE(id) OVER (
               PARTITION BY elder_id, normalized_name, remind_time
               ORDER BY id
           ) AS keep_id,
           ROW_NUMBER() OVER (
               PARTITION BY elder_id, normalized_name, remind_time
               ORDER BY id
           ) AS rn
    FROM medication_plan
    WHERE status = 1 AND deleted = 0 AND normalized_name IS NOT NULL
) d
WHERE d.rn > 1
ON DUPLICATE KEY UPDATE duplicate_of = VALUES(duplicate_of);

-- 停用重复计划（保留历史，不物理删除）
UPDATE medication_plan p
JOIN medication_plan_migration_conflict c ON c.id = p.id
SET p.status = 0,
    p.stopped_reason = '迁移去重：同药同时间重复计划',
    p.updated_at = CURRENT_TIMESTAMP
WHERE p.status = 1;

-- 取消重复计划未来的待服剂次；历史剂次不改写
UPDATE dose_task d
JOIN medication_plan_migration_conflict c ON c.id = d.plan_id
SET d.status = 4,
    d.updated_at = CURRENT_TIMESTAMP
WHERE d.status = 0
  AND d.due_date >= CURDATE();

-- -----------------------------------------------------------------------------
-- 7. 一致性校验（结果必须符合注释）
-- -----------------------------------------------------------------------------

-- 7.1 未分配方案的非删除计划，应为 0
SELECT COUNT(*) AS plan_without_regimen
FROM medication_plan
WHERE deleted = 0 AND regimen_id IS NULL;

-- 7.2 重复活跃槽位，应为空
SELECT elder_id, normalized_name, remind_time, COUNT(*) AS cnt
FROM medication_plan
WHERE status = 1 AND deleted = 0 AND normalized_name IS NOT NULL
GROUP BY elder_id, normalized_name, remind_time
HAVING cnt > 1;

-- 7.3 方案频次与计划时段数不一致，应为 0
SELECT COUNT(*) AS frequency_mismatch
FROM medication_regimen r
WHERE r.frequency <> (
    SELECT COUNT(DISTINCT p.remind_time)
    FROM medication_plan p
    WHERE p.regimen_id = r.id
      AND p.deleted = 0
      AND p.status = 1
);

-- 7.4 孤儿方案（没有任何计划），应为 0
SELECT COUNT(*) AS orphan_regimen
FROM medication_regimen r
WHERE NOT EXISTS (
    SELECT 1 FROM medication_plan p WHERE p.regimen_id = r.id
);

-- 7.5 迁移前后计划/剂次计数对比（人工比对基线）
SELECT COUNT(*) AS plan_total,
       SUM(status = 1 AND deleted = 0) AS plan_active,
       SUM(deleted = 1) AS plan_deleted
FROM medication_plan;

SELECT status, COUNT(*) AS cnt FROM dose_task GROUP BY status;

-- -----------------------------------------------------------------------------
-- 8. 可选：确认无重复后增加活跃槽位唯一约束
--    注意：必须在 7.2 为空、且应用已完成双写验证后执行。
-- -----------------------------------------------------------------------------
-- ALTER TABLE medication_plan
--     ADD COLUMN active_slot VARCHAR(255)
--         GENERATED ALWAYS AS (
--             CASE WHEN deleted = 0 AND status = 1
--                  THEN CONCAT(elder_id, '|', normalized_name, '|', remind_time)
--                  ELSE NULL END
--         ) STORED,
--     ADD UNIQUE KEY uk_plan_active_slot (active_slot);

-- =============================================================================
-- 回滚（仅在确认不回切新模型时执行；执行前再次备份）
-- =============================================================================
-- STEP 1: 应用关闭 regimen 分组开关，恢复旧读写路径。
-- STEP 2: 恢复计划表：
-- REPLACE INTO medication_plan SELECT * FROM medication_plan_bak_20261204;
-- STEP 3: 恢复剂次表（如迁移期间取消过未来剂次）：
-- REPLACE INTO dose_task SELECT * FROM dose_task_bak_20261204;
-- STEP 4: 删除新增对象：
-- DROP TABLE IF EXISTS medication_plan_migration_conflict;
-- DROP TABLE IF EXISTS medication_regimen;
-- ALTER TABLE medication_plan
--     DROP INDEX idx_plan_regimen,
--     DROP INDEX idx_plan_elder_name_time,
--     DROP COLUMN regimen_id,
--     DROP COLUMN normalized_name,
--     DROP COLUMN version,
--     DROP COLUMN end_date,
--     DROP COLUMN stopped_reason,
--     DROP COLUMN deleted_at;
-- =============================================================================