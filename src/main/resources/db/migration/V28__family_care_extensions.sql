-- 家属端主动照护扩展：家属提醒、体征记录、复诊日程、照护者负担评估。
-- 四张表都以 elder_id 为隔离维度（照护者评估额外按 family_user_id 归属），
-- 接口层统一走 family_elder 绑定关系校验，不依赖前端传入的归属信息。

-- 家属主动提醒：家属点一下「提醒吃药」，老人端数字护士朗读并回执。
CREATE TABLE IF NOT EXISTS elder_reminder (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    elder_id       BIGINT       NOT NULL COMMENT '老人ID',
    family_user_id BIGINT       NULL COMMENT '发起提醒的家属账号ID',
    plan_id        BIGINT       NULL COMMENT '关联的用药计划ID，可为空',
    medicine_name  VARCHAR(100) NULL COMMENT '药品名称',
    dosage         VARCHAR(50)  NULL COMMENT '单次剂量',
    content        VARCHAR(300) NOT NULL COMMENT '提醒正文，数字护士直接朗读',
    status         TINYINT      NOT NULL DEFAULT 0 COMMENT '0待确认 1老人已确认 2已过期',
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ack_at         DATETIME     NULL COMMENT '老人确认时间',
    PRIMARY KEY (id),
    KEY idx_reminder_elder (elder_id, status, created_at),
    KEY idx_reminder_family (family_user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '家属主动提醒（数字护士朗读与回执）';

-- 体征记录：家属手动录入血压/血糖/心率/体重/血氧，与手环数据分表存放。
CREATE TABLE IF NOT EXISTS elder_vital (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    elder_id         BIGINT       NOT NULL COMMENT '老人ID',
    vital_type       VARCHAR(20)  NOT NULL COMMENT 'bp血压 glucose血糖 heart心率 weight体重 spo2血氧',
    systolic         INT          NULL COMMENT '收缩压 mmHg，仅血压使用',
    diastolic        INT          NULL COMMENT '舒张压 mmHg，仅血压使用',
    value            DECIMAL(6,2) NULL COMMENT '单一数值，血糖/心率/体重/血氧使用',
    unit             VARCHAR(20)  NOT NULL COMMENT '单位，如 mmHg / mmol/L / 次/分 / kg / %',
    measured_at      DATETIME     NOT NULL COMMENT '测量时间',
    recorder_user_id BIGINT       NULL COMMENT '录入人（家属账号ID）',
    note             VARCHAR(200) NULL COMMENT '备注，如「餐后2小时」「晨起空腹」',
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_vital_elder_type (elder_id, vital_type, measured_at),
    KEY idx_vital_elder_time (elder_id, measured_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '家属录入的体征记录';

-- 复诊/随访日程：下次复诊倒计时、检查项与准备清单、复诊后用药调整对比。
CREATE TABLE IF NOT EXISTS elder_follow_up (
    id                  BIGINT        NOT NULL AUTO_INCREMENT,
    elder_id            BIGINT        NOT NULL COMMENT '老人ID',
    hospital            VARCHAR(120)  NULL COMMENT '医院',
    department          VARCHAR(64)   NULL COMMENT '科室',
    doctor              VARCHAR(64)   NULL COMMENT '医生',
    visit_date          DATE          NOT NULL COMMENT '复诊日期',
    visit_time          VARCHAR(10)   NULL COMMENT '复诊时间，如 09:30',
    purpose             VARCHAR(200)  NULL COMMENT '复诊目的',
    check_items         VARCHAR(500)  NULL COMMENT '需要做的检查，逗号或换行分隔',
    preparations        VARCHAR(500)  NULL COMMENT '复诊前准备，如空腹、带药盒、带报告',
    medication_snapshot VARCHAR(1000) NULL COMMENT '建单时的在服用药快照，用于复诊后调整对比',
    status              VARCHAR(20)   NOT NULL DEFAULT 'planned' COMMENT 'planned待复诊 done已完成 canceled已取消',
    post_note           VARCHAR(1000) NULL COMMENT '复诊结论与用药调整',
    created_by          BIGINT        NULL COMMENT '创建人（家属账号ID）',
    created_at          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_followup_elder_date (elder_id, status, visit_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '复诊与随访日程';

-- 照护者负担评估：Zarit 简版量表得分、等级与分工建议，按家属账号归属。
CREATE TABLE IF NOT EXISTS caregiver_assessment (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    family_user_id BIGINT       NOT NULL COMMENT '填写评估的家属账号ID',
    elder_id       BIGINT       NULL COMMENT '评估时选中的照护对象',
    answers        VARCHAR(200) NOT NULL COMMENT '12题答案，逗号分隔，每题0-4分',
    score          INT          NOT NULL COMMENT '总分0-48',
    level          VARCHAR(20)  NOT NULL COMMENT 'low低 mild轻 moderate中 high高',
    suggestions    VARCHAR(1000) NULL COMMENT '按高分题项生成的分工与喘息建议',
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_caregiver_user (family_user_id, created_at),
    KEY idx_caregiver_elder (elder_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '照护者负担评估';
