-- U-02 操作幂等：老人端确认/跳过等写操作允许客户端携带幂等键。
-- 唯一键保证「同一操作人 + 同一操作 + 同一对象 + 同一幂等键」只产生一次副作用；
-- 重复请求直接回放首次成功结果，而不是再次推进状态。
CREATE TABLE IF NOT EXISTS operation_idempotency (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    scope VARCHAR(16) NOT NULL COMMENT '调用方范围：ELDER/FAMILY/COMMUNITY',
    actor_id BIGINT NOT NULL COMMENT '操作人ID',
    operation VARCHAR(40) NOT NULL COMMENT '操作类型，如 VOICE_CONFIRM/NURSE_SKIP',
    target_id BIGINT NOT NULL COMMENT '操作对象ID，如 voice_record.id',
    idempotency_key VARCHAR(128) NOT NULL COMMENT '客户端生成的幂等键',
    status VARCHAR(16) NOT NULL DEFAULT 'PROCESSING' COMMENT 'PROCESSING/SUCCESS',
    result_json VARCHAR(1000) NULL COMMENT '首次成功结果，用于重复请求回放',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_operation_idempotency (scope, actor_id, operation, target_id, idempotency_key),
    KEY idx_operation_idempotency_created (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '写操作幂等记录';