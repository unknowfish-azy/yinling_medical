-- 照护任务引擎：把对话里的「提醒我 / 安排复诊 / 记得测血压」变成可跟踪任务。
-- 与社区工单分工：任务是家属自查自办，工单需要社区介入；任务到期未完成才升级。
CREATE TABLE IF NOT EXISTS agent_care_task (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    elder_id       BIGINT       NOT NULL COMMENT '老人ID',
    user_id        BIGINT       NULL COMMENT '创建人账号ID',
    title          VARCHAR(200) NOT NULL COMMENT '任务标题',
    category       VARCHAR(32)  NOT NULL DEFAULT 'other' COMMENT 'visit复诊 purchase购药 vital测量 medication服药 other其他',
    due_at         DATETIME     NOT NULL COMMENT '截止时间',
    status         TINYINT      NOT NULL DEFAULT 0 COMMENT '0待办 1已提醒 2已完成 3已升级 4已取消',
    source         VARCHAR(300) NULL COMMENT '创建时的原话，便于回溯',
    dedupe_key     VARCHAR(120) NULL COMMENT '去重键：分类+标题+日期',
    remind_count   INT          NOT NULL DEFAULT 0,
    last_remind_at DATETIME     NULL,
    completed_at   DATETIME     NULL,
    created_at     DATETIME     NOT NULL,
    updated_at     DATETIME     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_dedupe (elder_id, dedupe_key),
    KEY idx_task_due (status, due_at),
    KEY idx_task_elder (elder_id, status, due_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '智能体照护任务';
