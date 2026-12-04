-- 老人长期偏好：只记「怎么跟他说话」，不记任何医学事实。
-- 医学事实（过敏、诊断、剂量）必须来自病历与用药计划，从对话里「学」等于让模型编病史；
-- 但称呼、忌讳话题、语气这类偏好丢了很可惜——家属每换一个会话就要重新交代一遍。
-- 写入只发生在用户明确表达时（"以后叫我王奶奶""别跟我提住院"），并保留原话便于确认与回滚。
CREATE TABLE IF NOT EXISTS elder_agent_preference (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    elder_id   BIGINT       NOT NULL COMMENT '老人ID',
    pref_key   VARCHAR(32)  NOT NULL COMMENT 'nickname 称呼 / avoid 忌讳话题',
    pref_value VARCHAR(200) NOT NULL COMMENT '偏好内容，如「王奶奶」「提住院」',
    source     VARCHAR(200) NULL COMMENT '用户原话，用于确认与回滚',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_elder_pref (elder_id, pref_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体长期沟通偏好，不存医学事实';
