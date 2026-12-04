-- 模型版本管理：训练产物入库，支持质量门禁、激活、回滚与灰度切换
-- 说明：增量表，兼容已有的 model/risk-model.json 文件；首次启动时会把当前模型登记为版本记录。

CREATE TABLE IF NOT EXISTS model_version (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    version VARCHAR(64) NOT NULL COMMENT '模型版本号，例如 risk-lr-20261113-094554',
    status VARCHAR(16) NOT NULL DEFAULT 'candidate' COMMENT 'candidate-候选，active-线上，rejected-门禁未通过，archived-历史版本',
    algorithm VARCHAR(200) NULL COMMENT '算法说明',
    trained_at VARCHAR(32) NULL COMMENT '训练时间',
    auc DOUBLE NULL COMMENT '测试集 AUC',
    auc_ci_lower DOUBLE NULL COMMENT 'AUC 95% 置信区间下限',
    auc_ci_upper DOUBLE NULL COMMENT 'AUC 95% 置信区间上限',
    cv_mean_auc DOUBLE NULL COMMENT '5 折交叉验证 AUC 均值',
    cv_std_auc DOUBLE NULL COMMENT '5 折交叉验证 AUC 标准差',
    recall_value DOUBLE NULL COMMENT '最优阈值下召回率',
    precision_value DOUBLE NULL COMMENT '最优阈值下精确率',
    f1_value DOUBLE NULL COMMENT '最优阈值下 F1',
    brier_after DOUBLE NULL COMMENT '校准后 Brier 分数',
    sample_total INT NULL COMMENT '训练样本总数',
    sample_positives INT NULL COMMENT '正样本数',
    model_json LONGTEXT NULL COMMENT '完整模型 JSON，用于一键回滚',
    train_duration_ms BIGINT NULL COMMENT '训练耗时（毫秒）',
    operator_id BIGINT NULL COMMENT '触发训练的用户ID',
    operator_name VARCHAR(50) NULL COMMENT '触发训练的用户名',
    gate_result VARCHAR(500) NULL COMMENT '质量门禁结论',
    gate_passed TINYINT NOT NULL DEFAULT 0 COMMENT '0-未通过，1-通过',
    note VARCHAR(200) NULL COMMENT '备注',
    created_at DATETIME NOT NULL COMMENT '创建时间',
    activated_at DATETIME NULL COMMENT '最近激活时间',
    UNIQUE KEY uk_model_version (version),
    KEY idx_model_status (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '模型版本与质量门禁记录';
