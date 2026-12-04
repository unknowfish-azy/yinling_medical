-- 每家属每小时通知预算：设备抖动、重复巡检或短时间多次告警时，避免家属被同类消息刷屏。
-- 0 表示不限制；critical（呼救 / 跌倒）永远不受预算约束，保证安全事件不被静默。
ALTER TABLE notify_preference
    ADD COLUMN max_per_hour INT NOT NULL DEFAULT 8
        COMMENT '每小时最多触达条数（各通道合计），0-不限' AFTER min_severity;
