-- 智能体主动对话：巡检发现有风险时，由系统先开口说第一句，家属再决定怎么接。
-- 与 notify_log 的区别：notify_log 负责"触达"（短信/站内信），这张表负责"对话开场"——
-- 有开场白、有据可查的事实清单、有可点的快捷回复，家属回复后进入正式问答。
CREATE TABLE IF NOT EXISTS agent_proactive_dialog (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '关注的是哪位老人',
    user_id BIGINT NOT NULL COMMENT '家属账号，需在 family_elder 中已绑定该老人',
    trigger_type VARCHAR(32) NOT NULL COMMENT '触发场景：morning_review/manual',
    severity VARCHAR(16) NOT NULL COMMENT 'info/warning/critical',
    title VARCHAR(128) NOT NULL COMMENT '对话标题，如"今天先看这一位"',
    content VARCHAR(1000) NOT NULL COMMENT '开场白，数字全部来自工具计算结果',
    facts VARCHAR(500) NULL COMMENT '依据清单，便于追溯这句话凭什么这么说',
    suggestions VARCHAR(500) NULL COMMENT '快捷回复，JSON 数组字符串',
    ref_id BIGINT NULL COMMENT '关联的 agent_alert.id，可为空',
    status TINYINT NOT NULL DEFAULT 0 COMMENT '0 未读 1 已读 2 已回复 3 已忽略',
    create_date DATE NOT NULL COMMENT '按天去重用的日期',
    created_at DATETIME NOT NULL,
    read_at DATETIME NULL,
    replied_at DATETIME NULL,
    UNIQUE KEY uk_proactive_elder_user_date (elder_id, user_id, trigger_type, create_date),
    KEY idx_proactive_user_status (user_id, status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '智能体主动对话开场白';
