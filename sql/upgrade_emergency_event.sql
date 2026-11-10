-- =============================================================
-- 银铃药守 —— 紧急呼救表升级脚本（在已有库上执行一次）
-- 新增：elder_id（数据权限）、ack_by（已读家属）、handle_by / handle_remark（干预闭环）
-- =============================================================

USE `ylysh_db`;

ALTER TABLE `emergency_event`
    ADD COLUMN `elder_id` BIGINT DEFAULT NULL COMMENT '老人ID（历史数据可为空）' AFTER `id`,
    ADD COLUMN `ack_by` VARCHAR(50) DEFAULT NULL COMMENT '点击我已知晓的家属称呼' AFTER `ack_time`,
    ADD COLUMN `handle_by` VARCHAR(50) DEFAULT NULL COMMENT '处理人家属称呼' AFTER `handle_time`,
    ADD COLUMN `handle_remark` VARCHAR(255) DEFAULT NULL COMMENT '处理备注' AFTER `handle_by`,
    ADD KEY `idx_elder_id` (`elder_id`);
