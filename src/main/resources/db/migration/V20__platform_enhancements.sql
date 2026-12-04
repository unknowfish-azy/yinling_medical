-- 技术底座增强：分布式调度锁、可配置告警规则、IoT 事件小时聚合。

-- 1) ShedLock：多副本部署时保证同一轮定时任务只在一个实例执行。
--    字段与 shedlock 5.x 的 JdbcTemplateLockProvider 约定一致。
CREATE TABLE IF NOT EXISTS shedlock (
    name VARCHAR(64) NOT NULL COMMENT '任务名',
    lock_until TIMESTAMP(3) NOT NULL COMMENT '锁到期时间',
    locked_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '加锁时间',
    locked_by VARCHAR(255) NOT NULL COMMENT '持有者：主机名/IP',
    PRIMARY KEY (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '定时任务分布式锁';

-- 2) 可配置告警规则：把心率/体温等阈值从代码里搬到管理端，支持 SpEL 表达式。
--    expression 使用 #value 等变量；action：emergency-触发紧急呼救，alert-仅分级告警，ignore-忽略。
CREATE TABLE IF NOT EXISTS alert_rule (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(64) NOT NULL COMMENT '规则名称',
    event_type VARCHAR(32) NOT NULL COMMENT 'IoT 事件类型，如 heart_rate/temp',
    expression VARCHAR(500) NOT NULL COMMENT 'SpEL 条件表达式，如 #value > 120',
    level VARCHAR(16) NOT NULL DEFAULT 'warning' COMMENT '命中后的级别：info/warning/danger',
    action VARCHAR(16) NOT NULL DEFAULT 'alert' COMMENT 'emergency-呼救，alert-告警，ignore-忽略',
    title VARCHAR(128) NULL COMMENT '紧急事件标题',
    content VARCHAR(255) NULL COMMENT '事件说明，可用 {value} 占位',
    enabled TINYINT NOT NULL DEFAULT 1 COMMENT '0-停用，1-启用',
    priority INT NOT NULL DEFAULT 100 COMMENT '数字越小越先匹配',
    description VARCHAR(255) NULL COMMENT '配置说明',
    hit_count BIGINT NOT NULL DEFAULT 0 COMMENT '累计命中次数',
    last_hit_at DATETIME NULL COMMENT '最近命中时间',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_alert_rule_match (event_type, enabled, priority)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '可配置 IoT 告警规则';

-- 默认规则与原有硬编码阈值保持一致，升级后行为不变；管理端修改后立即生效。
INSERT INTO alert_rule (name, event_type, expression, level, action, title, content, priority, description)
VALUES
    ('心率严重异常', 'heart_rate', '#value > 120 || #value < 45', 'danger', 'emergency',
     '智能手环心率异常', '检测到心率 {value} bpm，超出安全阈值，需立即联系老人。', 10,
     '与历史硬编码阈值一致：低于 45 或高于 120 触发紧急呼救'),
    ('心率偏离', 'heart_rate', '#value >= 55 && #value <= 100', 'normal', 'ignore',
     NULL, NULL, 20, '正常区间直接放行；未命中任何规则的异常值由兜底逻辑按 warn 处理'),
    ('体温异常', 'temp', '#value >= 390 || (#value > 0 && #value < 350)', 'danger', 'emergency',
     '体温异常', '检测到体温 {display} ℃，需排查发热或设备佩戴异常。', 10,
     '以 0.1℃ 为单位上报；39.0℃ 及以上或低于 35.0℃ 触发紧急告警'),
    ('体温偏高', 'temp', '#value >= 375', 'warning', 'alert',
     '体温偏高', '检测到体温 {display} ℃，建议持续观察。', 20, '37.5℃ 及以上按警告级别提醒');

-- 3) IoT 事件小时聚合：大屏与趋势查询不再扫全量事件表。
CREATE TABLE IF NOT EXISTS iot_event_hourly (
    id BIGINT NOT NULL AUTO_INCREMENT,
    bucket_hour DATETIME NOT NULL COMMENT '统计小时，整点',
    event_type VARCHAR(32) NOT NULL COMMENT '事件类型',
    elder_id BIGINT NULL COMMENT '老人ID，NULL 表示设备未绑定',
    total BIGINT NOT NULL DEFAULT 0 COMMENT '事件总数',
    danger_count BIGINT NOT NULL DEFAULT 0 COMMENT 'danger 级别数',
    warning_count BIGINT NOT NULL DEFAULT 0 COMMENT 'warning 级别数',
    blocked_count BIGINT NOT NULL DEFAULT 0 COMMENT '命中屏蔽规则数',
    duplicate_count BIGINT NOT NULL DEFAULT 0 COMMENT '跨源去重合并数',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_hourly (bucket_hour, event_type, elder_id),
    KEY idx_hourly_time (bucket_hour)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'IoT 事件小时聚合';
