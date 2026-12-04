-- 知识库缺口日志：检索没命中（或命中分很低）的问题记一条，供运营按频次补知识。
-- 不存原始回答，只存"问的是什么"的量级信息，便于聚合去重。
CREATE TABLE IF NOT EXISTS knowledge_gap (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    query VARCHAR(500) NOT NULL COMMENT '原始检索词（截断）',
    normalized VARCHAR(200) NULL COMMENT '归一化检索词，用于聚合同一类缺口',
    scene VARCHAR(32) NULL COMMENT '来源场景：agent/knowledge_api/tool',
    elder_id BIGINT NULL COMMENT '提问时关注的老人',
    user_id BIGINT NULL COMMENT '提问账号',
    best_score DECIMAL(8,2) NULL COMMENT '本次检索的最高分，0 表示完全没命中',
    hits INT NOT NULL DEFAULT 0 COMMENT '命中条数',
    created_at DATETIME NOT NULL,
    KEY idx_gap_normalized_created (normalized, created_at),
    KEY idx_gap_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '护理知识库检索缺口';
