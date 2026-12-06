-- U-03/U-04 数据域授权与访问审计。
-- 授权粒度：被授权人 + 老人 + 数据域 + 操作 + 有效期。
-- 角色只决定默认能力，最终是否放行以本表为准；有显式授权时以显式授权为准。
CREATE TABLE IF NOT EXISTS caregiver_authorization (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    grantee_type VARCHAR(16) NOT NULL COMMENT 'FAMILY/COMMUNITY',
    grantee_id BIGINT NOT NULL COMMENT '家属账号ID或社区人员ID',
    elder_id BIGINT NOT NULL COMMENT '被授权老人ID',
    data_domain VARCHAR(24) NOT NULL COMMENT 'MEDICATION/RECORD/LOCATION/PHOTO/HEALTH/RISK',
    access_action VARCHAR(16) NOT NULL COMMENT 'READ/WRITE',
    valid_from DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '授权生效时间',
    valid_until DATETIME NULL COMMENT '授权失效时间，NULL 表示长期有效',
    granted_by BIGINT NULL COMMENT '授权人ID',
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/REVOKED',
    remark VARCHAR(200) NULL COMMENT '授权说明',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_caregiver_authorization_lookup
        (grantee_type, grantee_id, elder_id, data_domain, access_action, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '照护数据域授权';

CREATE TABLE IF NOT EXISTS data_access_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_type VARCHAR(16) NOT NULL COMMENT 'FAMILY/COMMUNITY/ELDER/ADMIN',
    actor_id BIGINT NOT NULL COMMENT '操作人ID',
    elder_id BIGINT NULL COMMENT '涉及老人ID',
    data_domain VARCHAR(24) NOT NULL COMMENT '数据域',
    access_action VARCHAR(16) NOT NULL COMMENT 'READ/WRITE',
    resource_type VARCHAR(40) NULL COMMENT '资源类型，如 medication_event',
    resource_id VARCHAR(64) NULL COMMENT '资源ID',
    decision VARCHAR(8) NOT NULL COMMENT 'ALLOW/DENY',
    reason VARCHAR(200) NULL COMMENT '放行或拒绝原因',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_data_access_log_elder_time (elder_id, created_at),
    KEY idx_data_access_log_actor_time (actor_type, actor_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '数据访问审计';