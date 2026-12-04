-- 受控进化：候选版本、门禁结果、晋级与回滚、评测记录。
-- 关键约束：同一时刻每类（kind）最多一个 ACTIVE 候选；回滚只改状态不动历史。

CREATE TABLE IF NOT EXISTS eda_candidate (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    candidate_key VARCHAR(80) NOT NULL COMMENT '候选唯一键，如 prompt.v1.9 / retry.v2',
    kind VARCHAR(24) NOT NULL COMMENT 'PROMPT / ROUTER / RETRY / THRESHOLD',
    payload_json TEXT NOT NULL COMMENT '候选内容，运行时按 kind 解析',
    baseline_json TEXT NULL COMMENT '生成候选时的基线指标快照',
    metrics_json TEXT NULL COMMENT '离线评测得到的指标',
    gate_result_json TEXT NULL COMMENT '门禁逐项结论',
    status VARCHAR(24) NOT NULL COMMENT 'DRAFT/EVALUATED/INSUFFICIENT_EVIDENCE/ACTIVE/ROLLED_BACK/REJECTED',
    created_by VARCHAR(64) NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    UNIQUE KEY uk_eda_candidate_key (candidate_key),
    KEY idx_eda_candidate_status (kind, status, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'EDA 进化候选版本';

CREATE TABLE IF NOT EXISTS eda_promotion (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    candidate_id BIGINT NOT NULL,
    kind VARCHAR(24) NOT NULL,
    gray_percent TINYINT NOT NULL DEFAULT 10 COMMENT '灰度流量百分比，0 表示停用',
    status VARCHAR(24) NOT NULL COMMENT 'SUPERSEDED / ACTIVE / ROLLED_BACK',
    gate_result_json TEXT NULL COMMENT '批准时冻结的门禁结论',
    approved_by VARCHAR(64) NULL COMMENT '批准人（管理员账号）',
    activated_at DATETIME NULL,
    rolled_back_at DATETIME NULL,
    rollback_reason VARCHAR(200) NULL,
    created_at DATETIME NOT NULL,
    KEY idx_eda_promotion_kind (kind, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'EDA 晋级与回滚：一键回滚只改本表状态';

CREATE TABLE IF NOT EXISTS eda_eval_run (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    set_version VARCHAR(24) NOT NULL COMMENT '金标集版本，不同版本之间不比较',
    candidate_id BIGINT NULL COMMENT '为空表示基线评测',
    total_cases INT NOT NULL,
    passed_cases INT NOT NULL,
    plan_accuracy DECIMAL(6, 4) NOT NULL COMMENT '必需工具全覆盖且未命中禁用工具的比例',
    tool_success_rate DECIMAL(6, 4) NOT NULL,
    p95_latency_ms INT NOT NULL,
    avg_steps DECIMAL(6, 2) NOT NULL,
    avg_cost_units DECIMAL(8, 2) NOT NULL,
    reward DECIMAL(6, 4) NOT NULL,
    metrics_json TEXT NULL COMMENT '分场景明细，便于定位退化',
    created_at DATETIME NOT NULL,
    KEY idx_eda_eval_candidate (candidate_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'EDA 评测记录：候选与基线各跑一次才能算差异';
