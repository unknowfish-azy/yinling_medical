-- 多模态知识素材入库：图片 / 音频 / 视频的资产台账与抽取切片向量存储。
-- 与文本侧的 knowledge_chunk_vector 完全独立：文本重建索引末尾会删除「不在当前文档里的所有行」，
-- 媒体切片一旦混进同一张表就会被文本重建清空；独立表让「文本检索不受多模态影响」成为结构性保证。
-- 向量仍以 JSON 数组存在 vector_json，检索时读进内存做余弦排序，与文本侧口径一致。
CREATE TABLE IF NOT EXISTS knowledge_media_asset (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(255) NOT NULL COMMENT '标题；留空时取文件名',
    note VARCHAR(500) NULL COMMENT '管理端备注',
    file_name VARCHAR(255) NOT NULL COMMENT '原始文件名，进向量文本与溯源展示',
    stored_path VARCHAR(500) NOT NULL COMMENT '落盘绝对路径',
    mime_type VARCHAR(100) NULL COMMENT '上传时的 Content-Type',
    media_kind VARCHAR(16) NOT NULL COMMENT '媒体类型：IMAGE/AUDIO/VIDEO',
    file_size BIGINT NOT NULL DEFAULT 0 COMMENT '文件字节数',
    content_sha256 CHAR(64) NOT NULL COMMENT '内容指纹，用于同内容去重',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/DONE/DEGRADED/FAILED',
    extractor VARCHAR(64) NULL COMMENT '实际生效的抽取器标识，便于排查是哪条链路产出',
    extracted_text MEDIUMTEXT NULL COMMENT '抽取文本（截断保存），便于管理端快速浏览',
    error_message VARCHAR(500) NULL COMMENT '失败或降级原因，可直接展示给管理端',
    duration_seconds INT NULL COMMENT '媒体时长（秒）；图片为空',
    segment_count INT NOT NULL DEFAULT 0 COMMENT '抽取片段数',
    uploaded_by BIGINT NULL COMMENT '上传管理员 ID',
    uploaded_name VARCHAR(64) NULL COMMENT '上传管理员展示名',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_content_sha256 (content_sha256),
    KEY idx_status (status),
    KEY idx_media_kind (media_kind)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '多模态知识素材台账';

-- 媒体切片：每片都带 asset_id + media_kind + file_name + locator，
-- 保证「召回什么就能标注什么」——回答里才能写出「来自 xxx.mp4 的 00:05 画面」。
CREATE TABLE IF NOT EXISTS knowledge_media_chunk (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    chunk_key VARCHAR(255) NOT NULL COMMENT '切片唯一键：media-{assetId}#{序号}',
    asset_id BIGINT NOT NULL COMMENT '所属资产 ID',
    file_name VARCHAR(255) NOT NULL COMMENT '原始文件名，溯源展示',
    media_kind VARCHAR(16) NOT NULL COMMENT '媒体类型：IMAGE/AUDIO/VIDEO',
    locator VARCHAR(64) NULL COMMENT '位置描述：整图 / 时间码（如 00:05 画面）',
    content TEXT NOT NULL COMMENT '切片正文，召回后直接进提示词',
    content_hash CHAR(32) NOT NULL COMMENT '正文 MD5，用于复用未变更切片的向量',
    embedding_model VARCHAR(128) NULL COMMENT '生成向量用的嵌入模型',
    vector_json MEDIUMTEXT NULL COMMENT '向量 JSON 数组；嵌入不可用时为空',
    dim INT NOT NULL DEFAULT 0 COMMENT '向量维度，0 表示没有向量',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_chunk_key (chunk_key),
    KEY idx_asset (asset_id),
    KEY idx_embedding_model (embedding_model)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '多模态知识切片向量存储';
