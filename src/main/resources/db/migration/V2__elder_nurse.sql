-- 数字护士升级：延后提醒、主动跳过、对话记忆、交互留痕、亲情留言
ALTER TABLE voice_report
    ADD COLUMN snoozed_until DATETIME NULL COMMENT '延后提醒截止时间，到点后重新计入超时' AFTER error_msg,
    ADD COLUMN skip_reason VARCHAR(128) NULL COMMENT '老人主动跳过本次用药的原因' AFTER snoozed_until;

CREATE TABLE IF NOT EXISTS elder_nurse_memory (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '老人ID',
    memory_key VARCHAR(64) NOT NULL COMMENT '记忆键：nickname/prefer_time/topic 等',
    memory_value VARCHAR(500) NOT NULL COMMENT '记忆内容',
    updated_at DATETIME NOT NULL COMMENT '更新时间',
    UNIQUE KEY uk_elder_key (elder_id, memory_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '数字护士长期记忆';

CREATE TABLE IF NOT EXISTS elder_nurse_interaction (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '老人ID',
    session_id VARCHAR(64) NULL COMMENT '会话ID',
    input_text VARCHAR(500) NULL COMMENT '老人原话',
    intent VARCHAR(40) NULL COMMENT '识别意图',
    reply_text VARCHAR(1000) NULL COMMENT '数字护士回复',
    escalate_level VARCHAR(20) NULL COMMENT '升级级别：none/warning/critical',
    latency_ms INT NULL COMMENT '处理耗时（毫秒）',
    satisfaction INT NULL COMMENT '满意度：1 不满意 / 2 一般 / 3 满意',
    created_at DATETIME NOT NULL COMMENT '发生时间',
    KEY idx_elder_time (elder_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '数字护士交互记录';

CREATE TABLE IF NOT EXISTS elder_family_message (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '老人ID',
    family_user_id BIGINT NOT NULL COMMENT '留言家属ID',
    content VARCHAR(300) NOT NULL COMMENT '留言内容',
    read_flag TINYINT NOT NULL DEFAULT 0 COMMENT '老人是否已收听：0 未读 / 1 已读',
    created_at DATETIME NOT NULL COMMENT '留言时间',
    read_at DATETIME NULL COMMENT '收听时间',
    KEY idx_elder_read (elder_id, read_flag)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '家属亲情留言';
