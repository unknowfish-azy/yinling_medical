-- M-02 OCR 字段确认与药品标准化
-- 设计原则：
--   1. OCR 识别成功不等于药品身份已核验，识别结果统一落"待确认"队列；
--   2. 每个字段保留原值、归一值、置信度、原图坐标与修正记录；
--   3. 低置信度字段必须人工确认，未确认字段不得回写为有效用药计划；
--   4. 只追加识别任务，确认动作更新确认字段并保留操作人、时间与备注。
-- 回滚脚本：docs/db/rollback/U36__ocr_field_confirmation_rollback.sql
-- 版本说明：V34/V35 已被并发开展的幂等键与照护授权迁移占用，本迁移顺延为 V36；
-- 部署时须按 V32→V33→V34→V35→V36 顺序执行，不得跳序。

CREATE TABLE IF NOT EXISTS ocr_recognition (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    recognition_id VARCHAR(64) NOT NULL COMMENT '业务识别号，全局唯一',
    elder_id BIGINT NOT NULL COMMENT '关联老人ID',
    document_type VARCHAR(32) NOT NULL COMMENT '文档类型：DRUG_BOX/ID_CARD/RECEIPT/DOCUMENT/UNKNOWN',
    document_type_confidence DECIMAL(4,3) NULL COMMENT '文档类型置信度 0.000-1.000',
    image_width INT NULL COMMENT '原图宽度（像素）',
    image_height INT NULL COMMENT '原图高度（像素）',
    block_count INT NOT NULL DEFAULT 0 COMMENT 'OCR 文字块数量',
    warning_text VARCHAR(500) NULL COMMENT '结构化告警，逗号分隔',
    review_status VARCHAR(20) NOT NULL DEFAULT 'PENDING_REVIEW'
        COMMENT 'AUTO_ACCEPTED/PENDING_REVIEW/CONFIRMED/EMPTY',
    created_by BIGINT NULL COMMENT '发起识别的账号ID',
    created_role VARCHAR(20) NULL COMMENT '发起角色：family/elder/community/admin',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NULL,
    UNIQUE KEY uk_ocr_recognition_id (recognition_id),
    KEY idx_ocr_recognition_elder (elder_id, created_at),
    KEY idx_ocr_recognition_status (review_status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='OCR 识别任务（一次上传一条）';

CREATE TABLE IF NOT EXISTS ocr_field_confirmation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    recognition_id VARCHAR(64) NOT NULL COMMENT '所属识别任务号',
    elder_id BIGINT NOT NULL COMMENT '关联老人ID，便于按老人隔离',
    field_key VARCHAR(40) NOT NULL COMMENT '字段键：drug_name/specification/approval_number/...',
    field_label VARCHAR(40) NOT NULL COMMENT '字段中文名',
    raw_value VARCHAR(255) NULL COMMENT 'OCR 原始值',
    normalized_value VARCHAR(128) NULL COMMENT '清洗归一值',
    confidence DECIMAL(4,3) NULL COMMENT '字段置信度 0.000-1.000',
    source_block_ids VARCHAR(200) NULL COMMENT '原图文字块ID，逗号分隔',
    region_x INT NULL COMMENT '字段所在行外接框 x',
    region_y INT NULL COMMENT '字段所在行外接框 y',
    region_width INT NULL COMMENT '字段所在行外接框宽度',
    region_height INT NULL COMMENT '字段所在行外接框高度',
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        COMMENT 'AUTO_ACCEPTED/PENDING/CONFIRMED/CORRECTED/REJECTED',
    requires_review TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否必须人工确认',
    standardized_name VARCHAR(100) NULL COMMENT '标准化后的通用名',
    ingredient VARCHAR(100) NULL COMMENT '标准化后的有效成分',
    standardization_status VARCHAR(20) NULL COMMENT 'STANDARDIZED/UNSTANDARDIZED',
    confirmed_value VARCHAR(128) NULL COMMENT '人工确认/修正后的值',
    confirmed_by BIGINT NULL COMMENT '确认人ID',
    confirmed_role VARCHAR(20) NULL COMMENT '确认人角色',
    confirmed_at DATETIME NULL COMMENT '确认时间',
    remark VARCHAR(255) NULL COMMENT '人工备注',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NULL,
    UNIQUE KEY uk_ocr_field (recognition_id, field_key),
    KEY idx_ocr_field_elder (elder_id, created_at),
    KEY idx_ocr_field_review (requires_review, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='OCR 字段级确认记录';