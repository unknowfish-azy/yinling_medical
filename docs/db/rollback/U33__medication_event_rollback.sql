-- U33 回滚：删除用药事实事件表
-- 高风险操作：会丢失事件轨迹。执行前必须确认已备份 medication_event。
-- 若仅回退应用，不要执行本脚本；应用回退不要求删除新表。

DROP TABLE IF EXISTS medication_event;