-- 知识缺口中心：在既有 knowledge_gap 上增加状态机与分类维度，支撑运营闭环。
-- 历史数据默认 OPEN；category 由服务在记录时按命中情况推断，历史行留空由运营补录。
ALTER TABLE knowledge_gap
    ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT '缺口状态：OPEN/IN_PROGRESS/RESOLVED/IGNORED',
    ADD COLUMN category VARCHAR(32) NULL COMMENT '缺口类目：未收录/未给推荐量/误路由/虚假前提/概念混淆/其他',
    ADD COLUMN resolved_at DATETIME NULL COMMENT '解决时间',
    ADD COLUMN resolution_note VARCHAR(500) NULL COMMENT '处理说明',
    ADD COLUMN resolved_by BIGINT NULL COMMENT '处理人账号',
    ADD KEY idx_gap_status_created (status, created_at),
    ADD KEY idx_gap_category (category);
