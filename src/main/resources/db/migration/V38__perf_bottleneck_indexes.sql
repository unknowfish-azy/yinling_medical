-- OPT-07 压测瓶颈索引补齐（YL-PERF-LT-20261206-04）。
-- 仅新增既有迁移未覆盖的查询组合，避免与 V1/V11/V35 重复建索引：
--   1) elder_location_point 已有 idx_elder_time(elder_id, record_time)，不再新建；
--   2) dose_task 已有 idx_dose_elder_date(elder_id, due_date, status)，不再新建。
-- MySQL 8 在线 DDL（INPLACE）不锁写，仍建议避开业务高峰逐条执行。

-- iot_event：融合信号按 elder_id + event_type + create_time 计数
CREATE INDEX idx_iot_event_elder_type_time
    ON iot_event (elder_id, event_type, create_time);

-- voice_report：预警/记录列表按 elder_id + status + created_at 过滤分页
CREATE INDEX idx_voice_report_elder_status_time
    ON voice_report (elder_id, status, created_at);

-- caregiver_authorization：OPT-04 批量按 grantee + data_domain + status 取授权
CREATE INDEX idx_auth_grantee_domain_status
    ON caregiver_authorization (grantee_type, grantee_id, data_domain, status);

-- data_access_log：按时间归档/清理
CREATE INDEX idx_access_log_created
    ON data_access_log (created_at);
