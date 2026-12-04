-- 社区端「线下服务闭环」与管理端「目标、结算、规则、成本」扩展。
-- 所有表按最小必要原则建，社区数据统一带 community 字段，便于按片区隔离。

-- ============ 社区端：上门走访任务（服务履约） ============
CREATE TABLE IF NOT EXISTS elder_visit_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '老人ID',
    elder_name VARCHAR(50) NULL COMMENT '老人姓名快照',
    community VARCHAR(64) NULL COMMENT '所属社区',
    source VARCHAR(16) NOT NULL DEFAULT 'manual' COMMENT 'followup-慢病随访，order-工单转上门，manual-手工创建',
    order_id BIGINT NULL COMMENT '来源工单',
    title VARCHAR(128) NOT NULL COMMENT '走访任务标题',
    service_items VARCHAR(500) NULL COMMENT '服务项，逗号分隔',
    scheduled_date DATE NOT NULL COMMENT '计划上门日期',
    time_slot VARCHAR(16) NULL COMMENT '上午/下午/晚间',
    assignee_id BIGINT NULL COMMENT '负责人 community_user.id',
    assignee_name VARCHAR(64) NULL COMMENT '负责人姓名快照',
    status TINYINT NOT NULL DEFAULT 0 COMMENT '0待上门 1已签到 2已完成 3已取消',
    checkin_time DATETIME NULL COMMENT '到场签到时间',
    checkin_lat DECIMAL(10, 6) NULL COMMENT '签到纬度',
    checkin_lng DECIMAL(10, 6) NULL COMMENT '签到经度',
    checkin_address VARCHAR(255) NULL COMMENT '签到地址',
    finish_time DATETIME NULL COMMENT '完成时间',
    finish_note VARCHAR(500) NULL COMMENT '服务小结',
    family_confirm TINYINT NOT NULL DEFAULT 0 COMMENT '0待确认 1已确认 2有异议',
    family_rating TINYINT NULL COMMENT '家属评分 1-5',
    family_comment VARCHAR(255) NULL COMMENT '家属评价',
    created_by BIGINT NULL COMMENT '创建人',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_visit_community_date (community, scheduled_date, status),
    KEY idx_visit_assignee (assignee_id, status),
    KEY idx_visit_elder (elder_id, scheduled_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '社区上门走访任务';

-- ============ 社区端：处置 SOP 与话术库 ============
CREATE TABLE IF NOT EXISTS care_sop (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    source VARCHAR(16) NOT NULL COMMENT '对应工单来源，all 表示通用',
    risk_level VARCHAR(10) NULL COMMENT '适用风险等级，空表示全部',
    title VARCHAR(128) NOT NULL COMMENT 'SOP 标题',
    steps TEXT NULL COMMENT '处置步骤，每行一条',
    scripts TEXT NULL COMMENT '家属沟通话术，每行一条',
    enabled TINYINT NOT NULL DEFAULT 1,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '社区处置 SOP 与话术库';

INSERT INTO care_sop (source, risk_level, title, steps, scripts, enabled)
VALUES
    ('sos', 'high', '紧急呼救处置',
     '1. 立即回拨老人电话确认意识与位置\n2. 10 分钟内联系家属，说明已介入\n3. 需要时同步 120 与街道值班\n4. 到场后拍照留证并填写处置结果\n5. 完成后请家属确认',
     '您别着急，我们已经收到呼救，工作人员正在赶过去。\n请您保持电话畅通，我们会随时同步进展。',
     1),
    ('missed', 'medium', '严重漏服干预',
     '1. 核对药盒与当日服药记录\n2. 电话确认是否已补服，避免重复用药\n3. 检查分装与提醒设置是否正常\n4. 连续两次漏服安排上门核实\n5. 记录处置结果并通知家属',
     '今天这顿药系统没收到确认，想跟您核实一下有没有吃。\n如果已经吃过了就不用再补，避免重复。',
     1),
    ('heart', 'high', '心率异常处置',
     '1. 查看手环最近 24 小时心率曲线\n2. 电话确认有无胸闷、心慌、气短\n3. 有症状立即建议就医并联系家属\n4. 无主观不适则提示静坐复测\n5. 复测仍异常按紧急流程升级',
     '手环显示您心率有点异常，现在有没有不舒服？\n如果有胸闷心慌，我们先联系家属和医生。',
     1),
    ('device', 'low', '设备离线处置',
     '1. 确认设备是否在充电或已摘除\n2. 指导老人重新佩戴并开机\n3. 检查家庭网络与网关状态\n4. 2 小时仍离线安排上门\n5. 登记设备故障并通知家属',
     '您的手环/药盒暂时连不上网，方便看一下是不是没电了？\n如果弄不好，我们安排人上门帮您看看。',
     1),
    ('location', 'high', '走失预警处置',
     '1. 立即查看最后定位与围栏外方向\n2. 电话联系老人确认当前位置\n3. 同步家属与邻里志愿者协助寻找\n4. 30 分钟未找到联动街道与公安\n5. 找到后评估原因并调整围栏',
     '系统提示您走出了日常活动范围，您现在在哪里？\n别着急，我们和家里人一起找您。',
     1),
    ('all', NULL, '通用上门礼仪',
     '1. 提前电话预约，确认老人在家\n2. 到场先亮明身份与来意\n3. 全程尊重老人意愿，不强行进入\n4. 离开前留下联系卡\n5. 当日完成服务记录',
     '您好，我是社区的小X，今天按预约来看看您。\n方便的话我帮您看看药盒和手环。',
     1);

-- ============ 社区端：交接班 ============
CREATE TABLE IF NOT EXISTS shift_handover (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    community VARCHAR(64) NOT NULL COMMENT '所属社区',
    shift_date DATE NOT NULL COMMENT '班次日期',
    shift_type VARCHAR(16) NOT NULL DEFAULT 'day' COMMENT 'day-白班，night-夜班',
    from_staff_id BIGINT NULL COMMENT '交班人',
    from_staff_name VARCHAR(64) NULL,
    to_staff_id BIGINT NULL COMMENT '接班人',
    to_staff_name VARCHAR(64) NULL,
    summary VARCHAR(1000) NULL COMMENT '交接说明',
    open_order_count INT NOT NULL DEFAULT 0 COMMENT '未结工单数快照',
    pending_visit_count INT NOT NULL DEFAULT 0 COMMENT '待上门任务数快照',
    device_alert_count INT NOT NULL DEFAULT 0 COMMENT '设备异常数快照',
    status TINYINT NOT NULL DEFAULT 0 COMMENT '0待接班 1已接班',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    accepted_at DATETIME NULL,
    KEY idx_handover_community (community, shift_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '社区交接班记录';

-- ============ 社区端：邻里志愿者池 ============
CREATE TABLE IF NOT EXISTS community_volunteer (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    community VARCHAR(64) NOT NULL,
    name VARCHAR(50) NOT NULL,
    phone VARCHAR(20) NULL,
    address VARCHAR(255) NULL,
    lat DECIMAL(10, 6) NULL COMMENT '常驻纬度，用于就近推荐',
    lng DECIMAL(10, 6) NULL COMMENT '常驻经度',
    skill VARCHAR(128) NULL COMMENT '擅长事项，如陪同就医、代买药品',
    status TINYINT NOT NULL DEFAULT 1 COMMENT '0停用 1启用',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_volunteer_community (community, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '邻里志愿者池';

-- 每个已有社区预置 3 位志愿者，方便直接演示就近推荐
INSERT INTO community_volunteer (community, name, phone, address, lat, lng, skill, status)
SELECT c.community, v.name, v.phone, CONCAT(c.community, '邻里中心'),
       v.lat, v.lng, v.skill, 1
FROM (SELECT DISTINCT community FROM elder WHERE deleted = 0 AND community IS NOT NULL AND community <> '') c
CROSS JOIN (
    SELECT '张桂芳' AS name, '13800000011' AS phone, 39.921500 AS lat, 116.443000 AS lng, '陪同就医、代买药品' AS skill
    UNION ALL SELECT '李建国', '13800000012', 39.924800, 116.447600, '上门探视、简单维修'
    UNION ALL SELECT '王秀兰', '13800000013', 39.918200, 116.439800, '做饭送餐、情绪陪伴'
) v;

-- ============ 社区端：公告与健康宣教 ============
CREATE TABLE IF NOT EXISTS community_announcement (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    community VARCHAR(64) NOT NULL,
    title VARCHAR(128) NOT NULL,
    content VARCHAR(2000) NOT NULL,
    category VARCHAR(16) NOT NULL DEFAULT 'notice' COMMENT 'notice-通知，education-健康宣教',
    tags VARCHAR(255) NULL COMMENT '目标人群标签，如 高血压,糖尿病',
    sender_id BIGINT NULL,
    sender_name VARCHAR(64) NULL,
    read_count INT NOT NULL DEFAULT 0,
    target_count INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_announcement_community (community, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '社区公告与健康宣教';

-- ============ 家属回访评分 ============
CREATE TABLE IF NOT EXISTS order_followup (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    elder_id BIGINT NULL,
    community VARCHAR(64) NULL,
    rating TINYINT NOT NULL COMMENT '1-5 星',
    comment VARCHAR(255) NULL,
    family_user_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_followup_order (order_id),
    KEY idx_followup_community (community, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '家属对社区处置的回访评分';

-- ============ 管理端：KPI 目标 ============
CREATE TABLE IF NOT EXISTS community_kpi_target (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    community VARCHAR(64) NOT NULL,
    metric VARCHAR(32) NOT NULL COMMENT 'adherence-依从率，sla-SLA达成率，family_bind-家属绑定率，visit_done-走访完成率',
    target_value DECIMAL(6, 2) NOT NULL,
    period CHAR(7) NOT NULL COMMENT '统计周期 YYYY-MM',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_kpi_target (community, metric, period)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '社区 KPI 目标';

-- 每个社区按当月预置目标，后续可在管理端调整
INSERT INTO community_kpi_target (community, metric, target_value, period)
SELECT c.community, m.metric, m.target_value, DATE_FORMAT(CURDATE(), '%Y-%m')
FROM (SELECT DISTINCT community FROM elder WHERE deleted = 0 AND community IS NOT NULL AND community <> '') c
CROSS JOIN (
    SELECT 'adherence' AS metric, 85.00 AS target_value
    UNION ALL SELECT 'sla', 95.00
    UNION ALL SELECT 'family_bind', 80.00
    UNION ALL SELECT 'visit_done', 90.00
) m;

-- ============ 管理端：服务结算单价 ============
CREATE TABLE IF NOT EXISTS service_price (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    item VARCHAR(64) NOT NULL COMMENT '结算项编码',
    item_name VARCHAR(64) NOT NULL COMMENT '结算项名称',
    unit VARCHAR(16) NOT NULL DEFAULT '次',
    price DECIMAL(8, 2) NOT NULL DEFAULT 0,
    enabled TINYINT NOT NULL DEFAULT 1,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_service_item (item)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '政府购买服务结算单价';

INSERT INTO service_price (item, item_name, unit, price, enabled)
VALUES
    ('sos_order', '紧急呼救工单处置', '单', 45.00, 1),
    ('high_order', '高风险工单处置', '单', 40.00, 1),
    ('normal_order', '常规工单处置', '单', 25.00, 1),
    ('visit', '上门走访服务', '次', 60.00, 1),
    ('followup', '家属回访确认', '次', 8.00, 1);

-- ============ 管理端：规则版本快照 ============
CREATE TABLE IF NOT EXISTS rule_version (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    rule_id BIGINT NOT NULL,
    rule_name VARCHAR(64) NULL,
    snapshot TEXT NOT NULL COMMENT '规则 JSON 快照',
    action VARCHAR(16) NOT NULL DEFAULT 'publish' COMMENT 'publish-发布版本，toggle-启停，rollback-回滚',
    operator VARCHAR(64) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_rule_version (rule_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '告警规则版本快照';

-- ============ 管理端：灰度开关 ============
CREATE TABLE IF NOT EXISTS feature_flag (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    flag_key VARCHAR(64) NOT NULL,
    name VARCHAR(64) NOT NULL,
    description VARCHAR(255) NULL,
    enabled TINYINT NOT NULL DEFAULT 0,
    communities VARCHAR(500) NULL COMMENT '灰度社区，逗号分隔；为空表示全部',
    rollout_percent INT NOT NULL DEFAULT 100 COMMENT '灰度比例 0-100',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_flag_key (flag_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '灰度开关';

INSERT INTO feature_flag (flag_key, name, description, enabled, communities, rollout_percent)
VALUES
    ('visit_family_confirm', '上门服务家属确认', '走访完成后要求家属确认并评分，关闭后仅留痕', 1, NULL, 100),
    ('agent_stream_answer', '智能体流式回答', '关闭后回退为一次性返回，便于低带宽环境演示', 1, NULL, 100),
    ('risk_model_shadow', '风险模型影子流量', '新模型先影子运行，不直接影响线上风险分', 1, NULL, 30);

-- ============ 管理端：模型影子对比 ============
CREATE TABLE IF NOT EXISTS model_shadow_run (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    candidate_version VARCHAR(64) NOT NULL,
    active_version VARCHAR(64) NULL,
    sample_size INT NOT NULL DEFAULT 0,
    agree_rate DECIMAL(6, 2) NULL COMMENT '两模型预测差 <= 0.1 的占比',
    avg_abs_diff DECIMAL(6, 4) NULL COMMENT '平均绝对差',
    band_shift INT NULL COMMENT '风险档位发生变化的样本数',
    candidate_auc DECIMAL(6, 4) NULL,
    active_auc DECIMAL(6, 4) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'done',
    detail VARCHAR(1000) NULL,
    operator VARCHAR(64) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_shadow_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '风险模型影子对比记录';
