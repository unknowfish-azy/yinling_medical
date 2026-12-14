-- 社区工单分类字典：把工单来源与业务分类集中维护，供社区端建单下拉、列表筛选与分类统计复用。
-- 编码全局唯一；source 与 community_work_order.source 对应，为空表示通用分类。
CREATE TABLE IF NOT EXISTS community_ticket_category (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    category_name VARCHAR(64) NOT NULL COMMENT '分类名称',
    category_code VARCHAR(32) NOT NULL COMMENT '分类编码，全局唯一',
    source VARCHAR(32) NULL COMMENT '关联工单来源 community_work_order.source，为空表示通用分类',
    sort_no INT NOT NULL DEFAULT 0 COMMENT '排序号，升序展示',
    enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用：1-启用，0-停用',
    remark VARCHAR(255) NULL COMMENT '备注',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_ticket_category_code (category_code),
    KEY idx_ticket_category_source (source, enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '社区工单分类字典';

-- 初始字典与现有工单来源保持一致，避免迁移后建单下拉为空
INSERT INTO community_ticket_category (category_name, category_code, source, sort_no, enabled, remark)
SELECT '紧急呼救', 'sos', 'sos', 10, 1, 'SOS 呼救自动建单'
WHERE NOT EXISTS (SELECT 1 FROM community_ticket_category WHERE category_code = 'sos');

INSERT INTO community_ticket_category (category_name, category_code, source, sort_no, enabled, remark)
SELECT '漏服干预', 'missed', 'missed', 20, 1, '严重漏服自动建单'
WHERE NOT EXISTS (SELECT 1 FROM community_ticket_category WHERE category_code = 'missed');

INSERT INTO community_ticket_category (category_name, category_code, source, sort_no, enabled, remark)
SELECT '心率异常', 'heart', 'heart', 30, 1, '心率异常自动建单'
WHERE NOT EXISTS (SELECT 1 FROM community_ticket_category WHERE category_code = 'heart');

INSERT INTO community_ticket_category (category_name, category_code, source, sort_no, enabled, remark)
SELECT '设备异常', 'device', 'device', 40, 1, '设备离线/异常自动建单'
WHERE NOT EXISTS (SELECT 1 FROM community_ticket_category WHERE category_code = 'device');

INSERT INTO community_ticket_category (category_name, category_code, source, sort_no, enabled, remark)
SELECT '走失预警', 'location', 'location', 50, 1, '电子围栏越界自动建单'
WHERE NOT EXISTS (SELECT 1 FROM community_ticket_category WHERE category_code = 'location');

INSERT INTO community_ticket_category (category_name, category_code, source, sort_no, enabled, remark)
SELECT '上门关怀', 'visit', 'visit', 60, 1, '人工上门关怀建单'
WHERE NOT EXISTS (SELECT 1 FROM community_ticket_category WHERE category_code = 'visit');

INSERT INTO community_ticket_category (category_name, category_code, source, sort_no, enabled, remark)
SELECT '人工创建', 'manual', 'manual', 99, 1, '社区人员手动建单'
WHERE NOT EXISTS (SELECT 1 FROM community_ticket_category WHERE category_code = 'manual');
