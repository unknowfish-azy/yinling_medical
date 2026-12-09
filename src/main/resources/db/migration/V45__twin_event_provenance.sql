-- 数字孪生数据核心：把「来源」从 dedupe_note 前缀提升为独立列，并补齐采集时间 / 可信度。
-- 全部为新增可空列，不改动既有列与既有数据，属于可回滚的增量迁移。
ALTER TABLE `iot_event`
    ADD COLUMN `source`       VARCHAR(16)  COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '数据来源：real真实设备 / demo演示 / simulated模拟' AFTER `dedupe_note`,
    ADD COLUMN `collected_at` DATETIME      DEFAULT NULL COMMENT '数据实际采集时间（区别于上报时间 create_time）' AFTER `source`,
    ADD COLUMN `confidence`   DECIMAL(4,3)  DEFAULT NULL COMMENT '来源可信度 0.000-1.000' AFTER `collected_at`,
    ADD KEY `idx_iot_event_source` (`source`);

-- 体征记录补充来源：设备 / 家属录入 / 本人录入 / 系统。measured_at 已充当采集时间。
ALTER TABLE `elder_vital`
    ADD COLUMN `source` VARCHAR(16) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '数据来源：device设备 / family家属录入 / elder本人录入 / system系统' AFTER `note`;
