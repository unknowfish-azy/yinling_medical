-- Self-RAG 决策理由：把校验器的决策依据（decision_reason）与理由码（reason_code）结构化落库，
-- 便于回答「这次为什么采纳/改写/拒答」，并支持按理由码离线复盘。
-- 只新增两列，可空；旧轨迹为 null，不影响已有查询与写入。
ALTER TABLE rag_retrieval_trace
    ADD COLUMN decision_reason VARCHAR(500) NULL
        COMMENT '决策理由：采纳/改写/拒答的可读依据'
        AFTER validation_json,
    ADD COLUMN reason_code VARCHAR(64) NULL
        COMMENT '理由码：HIGH_RELEVANCE/RELEVANCE_OK/LOW_RELEVANCE/ENTITY_MISSING/NO_RECALL/LOW_COVERAGE/DISABLED/AGENTIC_OFF'
        AFTER decision_reason;
