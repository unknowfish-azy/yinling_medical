-- Phase 2 C-01：统一照护主体层。
-- elder 作为 subject_type='ELDER' 的一种，ref_id 关联 elder.id（1:1）。
-- 不修改、不删除既有 elder/family_user/community_user 表；旧 elder_id 路径保持兼容。
CREATE TABLE IF NOT EXISTS care_subject (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_type VARCHAR(16) NOT NULL COMMENT 'ELDER/FAMILY/COMMUNITY/GUARDIAN/DEVICE',
    ref_id BIGINT NULL COMMENT '关联既有表主键，如 elder.id/family_user.id',
    display_name VARCHAR(64) NULL,
    avatar VARCHAR(255) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/INACTIVE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_care_subject_type_ref (subject_type, ref_id),
    KEY idx_care_subject_ref (ref_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '统一照护主体';
