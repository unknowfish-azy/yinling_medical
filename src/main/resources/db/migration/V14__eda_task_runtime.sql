-- 可进化决策体（EDA）的任务运行时。
-- 设计要点：状态只前进不回退（除重试回队列），每次状态变化写事件表而不覆盖历史；
-- 重试新建一次 attempt，不修改失败记录，保证任何一次执行都能单独回放。

CREATE TABLE IF NOT EXISTS eda_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_no VARCHAR(40) NOT NULL COMMENT '对外任务号，幂等与排查都靠它',
    request_id VARCHAR(64) NULL COMMENT '调用方请求号，同一次用户动作内一致',
    trace_id VARCHAR(64) NULL COMMENT '链路标识，与 TraceIdFilter 的 X-Trace-Id 同源',
    scene VARCHAR(48) NOT NULL COMMENT '业务场景：care.qa / daily.review / dose.check',
    user_id BIGINT NULL COMMENT '发起人：家属账号 id',
    elder_id BIGINT NOT NULL COMMENT '任务作用的老人，创建前已校验归属',
    question VARCHAR(1000) NOT NULL COMMENT '原始输入，保留原文便于复盘',
    input_json TEXT NULL COMMENT '完整入参快照',
    status VARCHAR(24) NOT NULL COMMENT 'CREATED/QUEUED/RUNNING/WAITING_CONFIRMATION/SUCCEEDED/FAILED/CANCELLED/TIMEOUT',
    priority TINYINT NOT NULL DEFAULT 5 COMMENT '数字越小越先执行',
    attempt_count INT NOT NULL DEFAULT 0 COMMENT '已开始的执行次数',
    max_attempts INT NOT NULL DEFAULT 3 COMMENT '最大执行次数，含首次',
    timeout_seconds INT NOT NULL DEFAULT 60 COMMENT '单次执行超时',
    step_count INT NOT NULL DEFAULT 0 COMMENT '已记录的执行步骤数',
    plan_json TEXT NULL COMMENT '计划快照：工具、参数、风险等级',
    result_json TEXT NULL COMMENT '结构化结果或待确认步骤',
    reward DECIMAL(6, 4) NULL COMMENT '本次运行奖励，见 EdaReward',
    cost_json VARCHAR(500) NULL COMMENT '步数/模型调用/费用单元消耗',
    error_code VARCHAR(32) NULL COMMENT '失败错误码，见 EdaErrorCode',
    error_message VARCHAR(500) NULL COMMENT '失败原因，已脱敏',
    idempotency_key VARCHAR(128) NULL COMMENT '幂等键，同键重复提交返回原任务',
    planner_mode VARCHAR(24) NULL COMMENT '实际使用的规划模式：rule / llm / skill_direct',
    config_version VARCHAR(64) NULL COMMENT '生效的进化配置版本，便于归因',
    resume_step INT NOT NULL DEFAULT 1 COMMENT '恢复执行时从第几步开始，1 表示从头',
    resume_confirmed TINYINT NOT NULL DEFAULT 0 COMMENT '该步是否已获人工确认，1 是',
    worker_id VARCHAR(64) NULL COMMENT '当前执行的 Worker',
    lease_until DATETIME NULL COMMENT '租约到期时间，过期由看门狗回收',
    next_run_at DATETIME NULL COMMENT '下次可执行时间，退避重试用',
    created_at DATETIME NOT NULL,
    started_at DATETIME NULL,
    finished_at DATETIME NULL,
    updated_at DATETIME NOT NULL,
    UNIQUE KEY uk_eda_task_no (task_no),
    UNIQUE KEY uk_eda_task_idem (idempotency_key),
    KEY idx_eda_task_poll (status, next_run_at, priority, id),
    KEY idx_eda_task_user (user_id, created_at),
    KEY idx_eda_task_elder (elder_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'EDA 任务主表';

CREATE TABLE IF NOT EXISTS eda_task_attempt (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    attempt_no INT NOT NULL COMMENT '第几次执行，从 1 开始',
    status VARCHAR(24) NOT NULL COMMENT 'RUNNING/SUCCEEDED/FAILED/CANCELLED/TIMEOUT',
    worker_id VARCHAR(64) NULL,
    steps INT NOT NULL DEFAULT 0,
    model_calls INT NOT NULL DEFAULT 0,
    cost_units INT NOT NULL DEFAULT 0,
    error_code VARCHAR(32) NULL,
    error_message VARCHAR(500) NULL,
    started_at DATETIME NOT NULL,
    finished_at DATETIME NULL,
    UNIQUE KEY uk_eda_attempt (task_id, attempt_no),
    KEY idx_eda_attempt_task (task_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'EDA 执行尝试：重试新增一行，不覆盖失败记录';

CREATE TABLE IF NOT EXISTS eda_task_step (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    step_no INT NOT NULL,
    tool_name VARCHAR(64) NOT NULL,
    tool_version VARCHAR(24) NOT NULL,
    risk_level VARCHAR(16) NOT NULL COMMENT 'LOW/MEDIUM/HIGH',
    status VARCHAR(16) NOT NULL COMMENT 'SUCCESS/FAILED/TIMEOUT/SKIPPED',
    input_json TEXT NULL,
    output_json TEXT NULL COMMENT '截断后的结果，保留可回放的关键字段',
    duration_ms INT NOT NULL DEFAULT 0,
    error_code VARCHAR(32) NULL,
    created_at DATETIME NOT NULL,
    UNIQUE KEY uk_eda_step (task_id, attempt_no, step_no),
    KEY idx_eda_step_tool (tool_name, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'EDA 执行步骤：每步输入输出可回放';

CREATE TABLE IF NOT EXISTS eda_task_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    from_status VARCHAR(24) NULL,
    to_status VARCHAR(24) NOT NULL,
    reason VARCHAR(200) NULL,
    actor VARCHAR(64) NULL COMMENT 'system / worker:<id> / user:<id> / admin:<id>',
    created_at DATETIME NOT NULL,
    KEY idx_eda_event_task (task_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'EDA 状态事件：只追加，不更新';
