-- H6 离线 SOS：客户端幂等ID
-- 老人端断网时把呼救记录在本地，联网后补发；同一 clientEventId 只落一条事件。
ALTER TABLE emergency_event
    ADD COLUMN client_event_id VARCHAR(64) NULL COMMENT '客户端幂等ID（离线补发）' AFTER create_time;

ALTER TABLE emergency_event
    ADD UNIQUE KEY uk_emergency_client_event (client_event_id);