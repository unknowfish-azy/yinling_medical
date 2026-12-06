-- M-01 用药事实事件模型
-- 设计原则：只追加、不覆盖；纠正通过 supersedes_event_id 指向被纠正事件。
-- 与 dose_task 的关系：dose_task 是当前结算台账，medication_event 是事实来源与核验轨迹。

CREATE TABLE IF NOT EXISTS medication_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(64) NOT NULL COMMENT '业务事件号，全局唯一',
    elder_id BIGINT NOT NULL COMMENT '老人ID',
    plan_id BIGINT NULL COMMENT '来源用药计划',
    dose_task_id BIGINT NULL COMMENT '来源应服剂次',
    medicine_name VARCHAR(200) NULL COMMENT '药品名称快照',
    dosage VARCHAR(100) NULL COMMENT '剂量快照',
    event_type VARCHAR(40) NOT NULL COMMENT '事件类型',
    source_type VARCHAR(40) NOT NULL COMMENT '来源类型',
    source_id VARCHAR(100) NULL COMMENT '来源记录ID：语音/照片/设备/工单',
    operator_id BIGINT NULL COMMENT '操作人ID',
    operator_role VARCHAR(20) NULL COMMENT '操作人角色：elder/family/community/system',
    event_time DATETIME NOT NULL COMMENT '事实发生时间',
    confidence DECIMAL(4,3) NULL COMMENT '来源置信度 0.000-1.000',
    verification_status VARCHAR(20) NOT NULL DEFAULT 'UNVERIFIED' COMMENT 'UNVERIFIED/VERIFIED/REJECTED',
    verified_by BIGINT NULL COMMENT '核验人ID',
    verified_at DATETIME NULL COMMENT '核验时间',
    supersedes_event_id VARCHAR(64) NULL COMMENT '被纠正的事件号',
    detail VARCHAR(1000) NULL COMMENT '补充说明，不放密钥/完整病历',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_medication_event_event_id (event_id),
    KEY idx_medication_event_elder_time (elder_id, event_time, id),
    KEY idx_medication_event_dose_time (dose_task_id, event_time, id),
    KEY idx_medication_event_plan_time (plan_id, event_time, id),
    KEY idx_medication_event_source (source_type, source_id),
    KEY idx_medication_event_supersedes (supersedes_event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用药事实事件（只追加）';