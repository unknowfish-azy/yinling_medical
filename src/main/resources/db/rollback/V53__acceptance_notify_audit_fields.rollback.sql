-- =============================================================================
-- V53 回滚脚本：acceptance_notify 审计字段与严格约束升级（方案 A）
--
-- 版本标识 : V53__acceptance_notify_audit_fields.rollback.sql
-- 生成时间 : 2026-12-13 +08:00
-- 对应升级 : V53__acceptance_notify_audit_fields.sql
--
-- 回滚内容 :
--   1) 删除唯一约束 uk_item_submitter 与关联索引 idx_submitter_id
--   2) 删除新增列：submitter_id、create_by、update_by、create_time、update_time
--   3) 可空列恢复为 NULL 可空（数据不回填，仅恢复约束）
--
-- 前置条件 : 确认应用已回退到不依赖新列的代码版本后再执行本脚本，
--            否则 Service 读写 submitter_id/create_by/update_by 会报错。
-- 注意     : 本脚本不包含数据逆向回填；created_at/updated_at 全程保留，未受影响。
-- =============================================================================

SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS p_v53_rollback_acceptance_notify;
DELIMITER $$
CREATE PROCEDURE p_v53_rollback_acceptance_notify()
BEGIN
    -- 1) 删除索引（唯一约束与索引同名，DROP INDEX 即移除约束）
    IF EXISTS (SELECT 1 FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name = 'acceptance_notify'
                  AND index_name = 'uk_item_submitter') THEN
        ALTER TABLE `acceptance_notify` DROP INDEX `uk_item_submitter`;
    END IF;

    IF EXISTS (SELECT 1 FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name = 'acceptance_notify'
                  AND index_name = 'idx_submitter_id') THEN
        ALTER TABLE `acceptance_notify` DROP INDEX `idx_submitter_id`;
    END IF;

    -- 2) 删除新增列（存在才删，保证幂等）
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'acceptance_notify' AND column_name = 'submitter_id') THEN
        ALTER TABLE `acceptance_notify` DROP COLUMN `submitter_id`;
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'acceptance_notify' AND column_name = 'create_by') THEN
        ALTER TABLE `acceptance_notify` DROP COLUMN `create_by`;
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'acceptance_notify' AND column_name = 'update_by') THEN
        ALTER TABLE `acceptance_notify` DROP COLUMN `update_by`;
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'acceptance_notify' AND column_name = 'create_time') THEN
        ALTER TABLE `acceptance_notify` DROP COLUMN `create_time`;
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'acceptance_notify' AND column_name = 'update_time') THEN
        ALTER TABLE `acceptance_notify` DROP COLUMN `update_time`;
    END IF;

    -- 3) 可空列恢复可空（约束回退，数据保留现状）
    ALTER TABLE `acceptance_notify`
        MODIFY COLUMN `entry_url`              VARCHAR(512) NULL DEFAULT NULL COMMENT '验收入口链接',
        MODIFY COLUMN `attachments`            VARCHAR(900) NULL DEFAULT NULL COMMENT '附件说明',
        MODIFY COLUMN `due_at`                 DATETIME     NULL DEFAULT NULL COMMENT '截止验收时间，用于逾期判定',
        MODIFY COLUMN `last_error`             VARCHAR(512) NULL DEFAULT NULL COMMENT '最近一次发送失败原因',
        MODIFY COLUMN `last_overdue_notify_at` DATETIME     NULL DEFAULT NULL COMMENT '最近一次逾期提醒时间';
END$$
DELIMITER ;

CALL p_v53_rollback_acceptance_notify();
DROP PROCEDURE IF EXISTS p_v53_rollback_acceptance_notify;

-- -----------------------------------------------------------------------------
-- 回滚后自检（只读）
-- -----------------------------------------------------------------------------
-- SELECT COUNT(*) FROM information_schema.columns
--  WHERE table_schema = DATABASE() AND table_name = 'acceptance_notify';   -- 期望 15
-- SHOW INDEX FROM `acceptance_notify`;                                      -- 不含 uk_item_submitter/idx_submitter_id

-- =============================================================================
-- 版本: V53__acceptance_notify_audit_fields.rollback.sql | 生成: 2026-12-13 +08:00
-- =============================================================================
