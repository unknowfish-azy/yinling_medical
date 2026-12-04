-- 通知治理：多路由分流、统一屏蔽规则、跨源事件去重。
-- 三块能力共用一套“先过滤、再分流、后触达”的链路，避免规则散落在各业务服务里。

-- 1) 通知路由：同一家属可配置多条互不干扰的策略。
--    优先级数字越小越先匹配；event_types / keywords 为空表示不限。
CREATE TABLE IF NOT EXISTS notify_route (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL COMMENT '家属账号ID，对应 family_user.id',
    name VARCHAR(64) NOT NULL COMMENT '路由名称，如「紧急呼救直达」',
    enabled TINYINT NOT NULL DEFAULT 1 COMMENT '0-停用，1-启用',
    priority INT NOT NULL DEFAULT 100 COMMENT '匹配优先级，数字越小越先命中',
    event_types VARCHAR(255) NULL COMMENT '事件类型，逗号分隔；空表示不限。类型取自 bizKey 前缀',
    min_severity VARCHAR(16) NOT NULL DEFAULT 'info' COMMENT '最低级别 info/warning/critical',
    keywords VARCHAR(500) NULL COMMENT '关键词，逗号分隔；标题或正文命中任意一个即可',
    channels VARCHAR(64) NULL COMMENT '指定通道 feishu,sms；空表示沿用该家属已启用通道',
    quiet_policy VARCHAR(16) NOT NULL DEFAULT 'inherit' COMMENT '免打扰策略：inherit-沿用偏好，bypass-紧急穿透，batch-转早间聚合，drop-直接丢弃',
    template_prefix VARCHAR(32) NULL COMMENT '标题前缀，如【紧急】',
    min_interval_minutes INT NOT NULL DEFAULT 0 COMMENT '同一家属同一路由的最小发送间隔（分钟），0 表示不限制',
    description VARCHAR(255) NULL COMMENT '规则说明，便于复盘',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_route_user (user_id, enabled, priority)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '家属端通知路由';

-- 2) 统一屏蔽规则：入库前、推送前、失败重试前都走这一套。
--    scope 支持 all / event:xxx / device:xxx / elder:123。
CREATE TABLE IF NOT EXISTS notify_block_rule (
    id BIGINT NOT NULL AUTO_INCREMENT,
    pattern VARCHAR(200) NOT NULL COMMENT '关键词或正则表达式',
    mode VARCHAR(16) NOT NULL DEFAULT 'keyword' COMMENT 'keyword-关键词包含，regex-正则',
    scope VARCHAR(64) NOT NULL DEFAULT 'all' COMMENT '生效范围：all/event:xxx/device:xxx/elder:123',
    enabled TINYINT NOT NULL DEFAULT 1 COMMENT '0-停用，1-启用',
    note VARCHAR(255) NULL COMMENT '命中说明，写进通知日志便于追溯',
    hit_count BIGINT NOT NULL DEFAULT 0 COMMENT '累计命中次数',
    last_hit_at DATETIME NULL COMMENT '最近一次命中时间',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_block_enabled (enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '通知与事件统一屏蔽规则';

-- 3) 通知日志补充路由与规则溯源字段，诊断页据此回答“为什么发/为什么没发”。
ALTER TABLE notify_log
    ADD COLUMN route_id BIGINT NULL COMMENT '命中的通知路由ID' AFTER next_retry_at,
    ADD COLUMN route_name VARCHAR(64) NULL COMMENT '命中的路由名称快照' AFTER route_id,
    ADD COLUMN block_rule_id BIGINT NULL COMMENT '命中的屏蔽规则ID' AFTER route_name;

CREATE INDEX idx_notify_route ON notify_log (route_id, id);

-- 4) IoT 事件补充事件指纹与归并关系，用于多设备重复上报合并。
ALTER TABLE iot_event
    ADD COLUMN fingerprint VARCHAR(128) NULL COMMENT '事件指纹：老人+类型+数值/时间窗' AFTER handled,
    ADD COLUMN canonical_id BIGINT NULL COMMENT '归并到的主事件ID，自身为主事件时为空' AFTER fingerprint,
    ADD COLUMN dedupe_note VARCHAR(255) NULL COMMENT '去重与可信度仲裁说明' AFTER canonical_id;

CREATE INDEX idx_event_fingerprint ON iot_event (fingerprint);
CREATE INDEX idx_event_canonical ON iot_event (canonical_id, create_time);
