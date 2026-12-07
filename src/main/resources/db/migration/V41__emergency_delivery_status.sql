-- P0 B-R3：SOS 通知/建单结果可追踪
-- 事务外通知与建单可能部分成功：notify_status/work_order_status 记录投递结果，
-- work_order_no 保存已建工单号，delivery_fail_reason 保存失败原因，便于人工补偿。
ALTER TABLE emergency_event
    ADD COLUMN notify_status VARCHAR(16) NULL DEFAULT NULL
        COMMENT '首轮家属通知状态：pending/sent/failed/skipped' AFTER notify_level,
    ADD COLUMN work_order_status VARCHAR(16) NULL DEFAULT NULL
        COMMENT '社区工单创建状态：pending/created/failed' AFTER notify_status,
    ADD COLUMN work_order_no VARCHAR(64) NULL DEFAULT NULL
        COMMENT '社区工单号（通知成功而工单失败时可追踪）' AFTER work_order_status,
    ADD COLUMN delivery_fail_reason VARCHAR(255) NULL DEFAULT NULL
        COMMENT '通知或建单失败原因' AFTER work_order_no;
