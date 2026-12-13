-- 生成用量归集：把 RAG 生成调用的 token 用量、模型、生成耗时与成本落到检索轨迹。
-- 对齐 LangSmith 的调用级可观测性：既能回答「这次问答花了多少 token / 多少钱」，
-- 也能按模型维度聚合成本。全部可空，旧轨迹为 null；写入失败仍是旁路降级，不影响问答。
ALTER TABLE rag_retrieval_trace
    ADD COLUMN prompt_tokens INT NULL
        COMMENT '本次生成的输入 token 数（未走大模型时为空）',
    ADD COLUMN completion_tokens INT NULL
        COMMENT '本次生成的输出 token 数（未走大模型时为空）',
    ADD COLUMN gen_model VARCHAR(64) NULL
        COMMENT '实际使用的模型配置名（主模型或备用源）',
    ADD COLUMN gen_latency_ms BIGINT NULL
        COMMENT '生成调用自身耗时，区别于端到端 latency_ms',
    ADD COLUMN cost_units DECIMAL(12, 6) NULL
        COMMENT '按配置单价估算的成本；单价为 0 时为空';
