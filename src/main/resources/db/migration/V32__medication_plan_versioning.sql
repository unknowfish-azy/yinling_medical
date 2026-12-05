-- 用药方案版本化：当前版本号、生效区间、全量历史快照与变更审计。
-- 回滚脚本：docs/db/rollback/U32__medication_plan_versioning_rollback.sql
-- 说明：Flyway 社区版不支持 undo，回滚需在维护窗口手工执行上述脚本。

ALTER TABLE medication_plan
    ADD COLUMN version INT NOT NULL DEFAULT 1 COMMENT '当前版本号，从 1 开始' AFTER status,
    ADD COLUMN effective_from DATETIME NULL COMMENT '当前版本生效时间' AFTER version,
    ADD COLUMN effective_to DATETIME NULL COMMENT '当前版本失效时间，NULL 表示仍在生效' AFTER effective_from;

UPDATE medication_plan
SET effective_from = created_at
WHERE effective_from IS NULL;

CREATE TABLE medication_plan_version (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    plan_id BIGINT UNSIGNED NOT NULL COMMENT '用药计划ID',
    elder_id BIGINT UNSIGNED NOT NULL COMMENT '老人ID，便于按老人审计',
    version INT NOT NULL COMMENT '版本号，从 1 开始递增',
    change_type VARCHAR(16) NOT NULL COMMENT 'BASELINE/CREATE/UPDATE/ENABLE/DISABLE',
    medicine_name VARCHAR(128) NOT NULL COMMENT '药品名称快照',
    dosage VARCHAR(64) DEFAULT NULL COMMENT '单次剂量快照',
    remind_time TIME NOT NULL COMMENT '提醒时间快照',
    status TINYINT NOT NULL COMMENT '状态快照：0-停用，1-启用',
    remark VARCHAR(255) DEFAULT NULL COMMENT '备注快照',
    stock_quantity INT DEFAULT NULL COMMENT '剩余库存快照',
    units_per_dose INT NOT NULL DEFAULT 1 COMMENT '每次用量快照',
    effective_from DATETIME DEFAULT NULL COMMENT '该版本生效时间',
    effective_to DATETIME DEFAULT NULL COMMENT '该版本失效时间',
    changed_fields VARCHAR(512) DEFAULT NULL COMMENT '本次变更字段，逗号分隔',
    before_json JSON DEFAULT NULL COMMENT '变更前快照',
    after_json JSON DEFAULT NULL COMMENT '变更后快照',
    operator_id BIGINT DEFAULT NULL COMMENT '操作人ID，系统任务为空',
    operator_role VARCHAR(32) DEFAULT NULL COMMENT '操作人角色：family/elder/community/admin/system',
    change_reason VARCHAR(255) DEFAULT NULL COMMENT '变更原因',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '版本生成时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_plan_version (plan_id, version),
    KEY idx_plan_created (plan_id, created_at),
    KEY idx_elder_created (elder_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='用药方案历史版本表';

-- 存量计划回填为版本 1，保证升级后历史可追溯。
INSERT INTO medication_plan_version
    (plan_id, elder_id, version, change_type, medicine_name, dosage, remind_time, status,
     remark, stock_quantity, units_per_dose, effective_from, effective_to,
     changed_fields, before_json, after_json, operator_id, operator_role, change_reason, created_at)
SELECT id, elder_id, 1, 'BASELINE', medicine_name, dosage, remind_time, status,
       remark, stock_quantity, units_per_dose, created_at, NULL,
       NULL, NULL,
       JSON_OBJECT(
           'medicineName', medicine_name,
           'dosage', dosage,
           'remindTime', CAST(remind_time AS CHAR),
           'status', status,
           'remark', remark,
           'stockQuantity', stock_quantity,
           'unitsPerDose', units_per_dose,
           'effectiveFrom', DATE_FORMAT(created_at, '%Y-%m-%d %H:%i:%s')
       ),
       NULL, 'system', '升级回填存量计划', COALESCE(updated_at, created_at, NOW())
FROM medication_plan;