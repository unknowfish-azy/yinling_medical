-- RAG 知识库切片向量存储：文档切片、向量转换结果与索引元数据落库。
-- 向量以 JSON 数组存在 vector_json，检索时读进内存做余弦排序（条目量为百级，无需独立向量数据库）。
-- content_hash 让重建时复用未变更条目的向量，避免每次启动重复消耗 embedding 额度。
CREATE TABLE IF NOT EXISTS knowledge_chunk_vector (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    chunk_key VARCHAR(255) NOT NULL COMMENT '切片唯一键（条目标题）',
    title VARCHAR(255) NOT NULL COMMENT '条目标题',
    content MEDIUMTEXT NULL COMMENT '切片正文，召回后直接进提示词',
    category VARCHAR(100) NULL COMMENT '分类',
    source VARCHAR(255) NULL COMMENT '来源文献',
    issuer VARCHAR(255) NULL COMMENT '发布机构',
    reviewed_at VARCHAR(32) NULL COMMENT '复核日期',
    tags VARCHAR(500) NULL COMMENT '标签（逗号分隔）',
    evidence_level VARCHAR(16) NULL COMMENT '证据等级：A/B/C/D',
    content_hash CHAR(32) NOT NULL COMMENT '正文 MD5，用于判断是否需要重算向量',
    embedding_model VARCHAR(128) NULL COMMENT '生成向量用的嵌入模型',
    vector_json MEDIUMTEXT NULL COMMENT '向量 JSON 数组；嵌入不可用时为空',
    dim INT NOT NULL DEFAULT 0 COMMENT '向量维度，0 表示没有向量',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_chunk_key (chunk_key),
    KEY idx_embedding_model (embedding_model)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '知识库切片向量存储';

-- 索引构建元数据：文档指纹、嵌入模型、最近构建时间，用于判断库里向量是否已过期。
CREATE TABLE IF NOT EXISTS knowledge_index_meta (
    meta_key VARCHAR(64) NOT NULL PRIMARY KEY,
    meta_value VARCHAR(500) NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '知识库向量索引元数据';
