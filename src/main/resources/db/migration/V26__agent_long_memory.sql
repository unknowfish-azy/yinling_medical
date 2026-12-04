-- 智能体长期记忆：用户明确说「记住」时写入，跨会话注入系统提示
CREATE TABLE IF NOT EXISTS agent_long_memory (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '关联老人',
    user_id BIGINT NULL COMMENT '写入该记忆的账号',
    mem_key VARCHAR(64) NOT NULL COMMENT '记忆键，如 称呼/饮食禁忌',
    mem_value VARCHAR(500) NOT NULL COMMENT '记忆内容',
    source VARCHAR(200) NULL COMMENT '原始问句，便于回溯',
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    UNIQUE KEY uk_memory_elder_key (elder_id, mem_key),
    KEY idx_memory_elder_updated (elder_id, updated_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '智能体长期记忆';
