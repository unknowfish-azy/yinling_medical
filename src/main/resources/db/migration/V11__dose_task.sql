-- 应服剂次台账：把"用药计划"展开成一天一条的"这一顿该吃什么"。
-- 建表动机：依从率的分母此前靠 DoseSchedule 用当前计划回推历史，
-- 一旦老人改了服药时间或停了一种药，历史分母会被今天的计划改写。
-- 台账物化之后，历史分母是当时真正应服的剂次，改计划只影响未来。
CREATE TABLE IF NOT EXISTS dose_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '老人ID',
    plan_id BIGINT NULL COMMENT '来源用药计划，计划删除后保留快照',
    due_date DATE NOT NULL COMMENT '应服日期',
    due_time TIME NOT NULL COMMENT '应服时间点',
    medicine_name VARCHAR(100) NULL COMMENT '药名快照，计划改名后历史不变',
    dosage VARCHAR(64) NULL COMMENT '剂量快照',
    criticality VARCHAR(8) NULL COMMENT 'L1/L2/L3，漏服判定阈值用',
    status TINYINT NOT NULL DEFAULT 0 COMMENT '0待服 1已服 2漏服 3已跳过 4已取消',
    source VARCHAR(16) NOT NULL DEFAULT 'auto' COMMENT 'auto=计划物化 manual=手工补录',
    record_id BIGINT NULL COMMENT '对应的语音/照片记录',
    created_at DATETIME NOT NULL,
    updated_at DATETIME NULL,
    UNIQUE KEY uk_dose_plan_slot (plan_id, due_date, due_time),
    KEY idx_dose_elder_date (elder_id, due_date, status),
    KEY idx_dose_date_status (due_date, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '应服剂次台账';
