-- =============================================================
-- 功能升级脚本：用药库存
-- 说明：在已有 medication_plan 表上增加库存字段，重复执行安全。
-- =============================================================
USE `ylysh_db`;

-- 剩余库存（按片/粒等最小单位计）
SET @col_exists = (SELECT COUNT(*)
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'medication_plan'
                     AND COLUMN_NAME = 'stock_quantity');
SET @ddl = IF(@col_exists = 0,
              'ALTER TABLE `medication_plan` ADD COLUMN `stock_quantity` INT DEFAULT NULL COMMENT ''剩余库存（按最小单位计）'' AFTER `remark`',
              'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 每次用量（最小单位），用于计算库存可用天数
SET @col_exists = (SELECT COUNT(*)
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'medication_plan'
                     AND COLUMN_NAME = 'units_per_dose');
SET @ddl = IF(@col_exists = 0,
              'ALTER TABLE `medication_plan` ADD COLUMN `units_per_dose` INT NOT NULL DEFAULT 1 COMMENT ''每次用量（最小单位）'' AFTER `stock_quantity`',
              'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
