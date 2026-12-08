-- 任务12-14 验收通知：待验收项创建 / 状态变更 / 逾期提醒
CREATE TABLE IF NOT EXISTS acceptance_notify (
    id                     BIGINT PRIMARY KEY AUTO_INCREMENT,
    item_name              VARCHAR(191) NOT NULL COMMENT '待验收项名称',
    submitter              VARCHAR(64)  NOT NULL COMMENT '提交人',
    submit_time            DATETIME     NOT NULL COMMENT '提交时间',
    entry_url              VARCHAR(512)          COMMENT '验收入口链接',
    attachments            VARCHAR(900)          COMMENT '附件说明',
    status                 VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPROVED/REJECTED',
    event_type             VARCHAR(24)  NOT NULL COMMENT 'CREATED/STATUS_CHANGED/OVERDUE',
    due_at                 DATETIME              COMMENT '截止验收时间',
    delivery_status        TINYINT      NOT NULL DEFAULT 0 COMMENT '0待发 1已发 2失败 3跳过',
    last_error             VARCHAR(512)          COMMENT '最近发送失败原因',
    retry_count            INT          NOT NULL DEFAULT 0 COMMENT '已重试次数',
    last_overdue_notify_at DATETIME              COMMENT '最近一次逾期通知时间',
    created_at             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_status_due (status, due_at),
    KEY idx_event (event_type)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='验收通知记录';
