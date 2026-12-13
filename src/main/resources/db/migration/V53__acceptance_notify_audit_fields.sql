-- =============================================================================
-- V53 acceptance_notify 审计字段与严格约束升级（方案 A）
--
-- 版本标识 : V53__acceptance_notify_audit_fields.sql
-- 生成时间 : 2026-12-13 +08:00
-- 目标库   : MySQL 8.0+（InnoDB / utf8mb4 / utf8mb4_0900_ai_ci）
-- 方案     : A —— 保留 created_at/updated_at 承担自动时间维护，新增标准审计字段
--
-- 变更内容 :
--   1) 新增列：submitter_id、create_by、update_by、create_time、update_time
--   2) submitter_id 来源：submitter（按 admin_user.real_name/username 匹配回填；
--      未匹配保持 0，表示系统/未知）
--   3) 可空列改 NOT NULL 并给默认值：entry_url/attachments/due_at/last_error/
--      last_overdue_notify_at
--   4) 唯一约束 uk_item_submitter(item_name, submitter)
--   5) 关联索引 idx_submitter_id(submitter_id)
--
-- 事务与一致性 :
--   MySQL DDL 隐式提交，单条 ALTER 内部原子；多语句由外层存储过程包裹，
--   异常时回滚已执行的 DML（列变更是 schema 变更无法回滚，故前置查重必须通过）。
--   执行前必须完成全库备份。
--
-- 回滚     : 见 db/rollback/V53__acceptance_notify_audit_fields.rollback.sql
-- 前置条件 : 已通过唯一性查重（脚本内重复校验，重复则报错退出）
-- =============================================================================

SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS p_v53_upgrade_acceptance_notify;
DELIMITER $$
CREATE PROCEDURE p_v53_upgrade_acceptance_notify()
BEGIN
    DECLARE dup_cnt INT DEFAULT 0;

    -- 0) 前置查重：存在重复则中止，避免唯一约束创建失败导致半途状态
    SELECT COUNT(*) INTO dup_cnt FROM (
        SELECT item_name, submitter
          FROM acceptance_notify
         GROUP BY item_name, submitter
        HAVING COUNT(*) > 1
    ) t;
    IF dup_cnt > 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'V53 前置校验失败：acceptance_notify 存在重复 (item_name,submitter)，请先清理';
    END IF;

    -- 1) 新增列（先给默认值，避免非空无值）
    ALTER TABLE `acceptance_notify`
        ADD COLUMN `submitter_id` BIGINT      NOT NULL DEFAULT 0        COMMENT '提交人ID，来源submitter，0表示系统/未知' AFTER `submitter`,
        ADD COLUMN `create_by`    VARCHAR(64) NOT NULL DEFAULT 'system' COMMENT '创建人' AFTER `last_overdue_notify_at`,
        ADD COLUMN `update_by`    VARCHAR(64) NOT NULL DEFAULT 'system' COMMENT '更新人' AFTER `create_by`,
        ADD COLUMN `create_time`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间' AFTER `update_by`,
        ADD COLUMN `update_time`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP
                                                                     ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间' AFTER `create_time`;

    -- 2) 回填 submitter_id（依赖 submitter 字段；admin_user 不存在时跳过回填，保持 0）
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = 'admin_user' AND column_name = 'real_name') THEN
        UPDATE `acceptance_notify` n
           SET n.`submitter_id` = COALESCE(
                (SELECT u.id FROM `admin_user` u
                  WHERE u.real_name = n.submitter OR u.username = n.submitter
                  LIMIT 1), 0);
    END IF;

    -- 3) 可空列回填默认值
    UPDATE `acceptance_notify`
       SET `entry_url`              = COALESCE(`entry_url`, ''),
           `attachments`            = COALESCE(`attachments`, ''),
           `last_error`             = COALESCE(`last_error`, ''),
           `due_at`                 = COALESCE(`due_at`, NOW()),
           `last_overdue_notify_at` = COALESCE(`last_overdue_notify_at`, NOW())
     WHERE `entry_url` IS NULL OR `attachments` IS NULL OR `last_error` IS NULL
        OR `due_at` IS NULL OR `last_overdue_notify_at` IS NULL;

    -- 4) 可空列改 NOT NULL 并设默认值
    ALTER TABLE `acceptance_notify`
        MODIFY COLUMN `entry_url`              VARCHAR(512) NOT NULL DEFAULT ''                COMMENT '验收入口链接',
        MODIFY COLUMN `attachments`            VARCHAR(900) NOT NULL DEFAULT ''                COMMENT '附件说明',
        MODIFY COLUMN `due_at`                 DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '截止验收时间，用于逾期判定',
        MODIFY COLUMN `last_error`             VARCHAR(512) NOT NULL DEFAULT ''                COMMENT '最近一次发送失败原因',
        MODIFY COLUMN `last_overdue_notify_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近一次逾期提醒时间，用于24小时去重';

    -- 5) 唯一约束 + 关联索引
    ALTER TABLE `acceptance_notify`
        ADD UNIQUE KEY `uk_item_submitter` (`item_name`, `submitter`),
        ADD KEY `idx_submitter_id` (`submitter_id`);
END$$
DELIMITER ;

CALL p_v53_upgrade_acceptance_notify();
DROP PROCEDURE IF EXISTS p_v53_upgrade_acceptance_notify;

-- -----------------------------------------------------------------------------
-- 升级后自检（只读）
-- -----------------------------------------------------------------------------
-- SELECT COUNT(*) AS nullable_cols FROM information_schema.columns
--  WHERE table_schema = DATABASE() AND table_name = 'acceptance_notify' AND is_nullable = 'YES';   -- 期望 0
-- SELECT COUNT(*) AS non_null_no_default FROM information_schema.columns
--  WHERE table_schema = DATABASE() AND table_name = 'acceptance_notify'
--    AND is_nullable='NO' AND column_default IS NULL AND extra NOT LIKE '%auto_increment%';      -- 期望 0
-- SHOW INDEX FROM `acceptance_notify`;                                                             -- 含 uk_item_submitter 与 idx_submitter_id
-- CHECK TABLE `acceptance_notify`;

-- =============================================================================
-- 版本: V53__acceptance_notify_audit_fields.sql | 生成: 2026-12-13 +08:00
-- =============================================================================
