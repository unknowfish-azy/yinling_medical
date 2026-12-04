-- 智能体问答反馈：把「赞/踩」从只写审计日志升级为可统计、可回流的评测样本。
-- 工具轨迹随反馈一并保存，用于校验回答里的数字能否在证据中找到（答案有据率）。
CREATE TABLE IF NOT EXISTS agent_feedback (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL COMMENT '反馈的家属账号',
    elder_id BIGINT NULL COMMENT '当前关注老人',
    session_id VARCHAR(64) NULL COMMENT '会话ID',
    question VARCHAR(500) NOT NULL COMMENT '提问（截断）',
    answer VARCHAR(1000) NOT NULL COMMENT '回答（截断）',
    rating VARCHAR(8) NOT NULL COMMENT 'up / down',
    provider VARCHAR(128) NULL COMMENT '本次回答通道',
    tool_names VARCHAR(500) NULL COMMENT '调用工具名，逗号分隔',
    tool_trace TEXT NULL COMMENT '工具调用轨迹 JSON，供答案有据率校验',
    trace_id VARCHAR(64) NULL COMMENT '请求追踪ID',
    created_at DATETIME NOT NULL,
    KEY idx_feedback_rating_created (rating, created_at),
    KEY idx_feedback_elder_created (elder_id, created_at),
    KEY idx_feedback_user_created (user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '照护智能体问答反馈与评测样本';
