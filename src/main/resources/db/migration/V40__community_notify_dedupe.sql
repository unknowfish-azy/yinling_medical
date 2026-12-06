-- P0-3 社区消息中心去重与索引补齐。
-- 背景：SLA 巡检每 60 秒执行、每 30 分钟对同一张未完成工单重派一次并给全社区发消息，
-- 生产累计出 9744 条重复的「工单 SLA 超时已重派」，消息抽屉打开即卡死。
-- 代码侧已改为「同一工单同一类型的未读消息只投递一次 + 升级到 emergency 后停止自动重派」，
-- 这里清理历史重复数据，并补一个按工单反查的索引。

-- 1. 未读消息去重：同一接收人 + 同一工单 + 同一类型只保留最新一条
CREATE TEMPORARY TABLE tmp_notify_keep AS
SELECT user_id, order_id, type, MAX(id) AS keep_id
FROM community_notification
WHERE read_flag = 0
  AND order_id IS NOT NULL
GROUP BY user_id, order_id, type
HAVING COUNT(*) > 1;

DELETE n
FROM community_notification n
         JOIN tmp_notify_keep t
              ON n.user_id = t.user_id
                  AND n.order_id = t.order_id
                  AND n.type = t.type
WHERE n.read_flag = 0
  AND n.id < t.keep_id;

DROP TEMPORARY TABLE tmp_notify_keep;

-- 2. 去重查询（user_id + order_id + type + read_flag）与工单维度的消息反查
CREATE INDEX idx_notify_order_type_read
    ON community_notification (order_id, type, read_flag);