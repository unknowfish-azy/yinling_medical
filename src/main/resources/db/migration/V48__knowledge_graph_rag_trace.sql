-- GraphRAG 升级：知识图谱节点/边与检索决策轨迹。仅新增表，不改旧表，回滚时保留也不影响旧版本。
-- 图节点：实体/概念/主题/文本切片四类，chunk 节点携带条目元数据（正文、来源、复核日期、证据等级、标签）。
-- 图边：所有边都必须带 chunk_key + snippet + 偏移，保证「每条关系都能指回原文」；
--        词表里没有原文落点的 related 关系不建边，只用于查询扩展。
CREATE TABLE IF NOT EXISTS knowledge_graph_node (
    node_key VARCHAR(191) NOT NULL PRIMARY KEY COMMENT '节点键：entity:华法林 / concept:卒中 / topic:出血 / chunk:条目标题',
    node_type VARCHAR(16) NOT NULL COMMENT '节点类型：ENTITY/CONCEPT/TOPIC/CHUNK',
    name VARCHAR(191) NOT NULL COMMENT '展示名（实体名/术语/标签/条目标题）',
    category VARCHAR(100) NULL COMMENT '分类：实体分类或条目分类',
    aliases VARCHAR(500) NULL COMMENT '别名（逗号分隔），用于实体链接',
    props_json MEDIUMTEXT NULL COMMENT '属性：实体属性表、chunk 元数据（正文/来源/机构/复核日期/证据等级/标签/stale）',
    content_hash CHAR(32) NULL COMMENT 'chunk 节点专用：正文 MD5，用于增量抽取',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_node_type (node_type),
    KEY idx_node_name (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '知识图谱节点';

CREATE TABLE IF NOT EXISTS knowledge_graph_edge (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    edge_key CHAR(32) NOT NULL COMMENT 'md5(from|relation|to|chunkKey|snippet)，幂等写入',
    from_key VARCHAR(191) NOT NULL COMMENT '起点节点键',
    to_key VARCHAR(191) NOT NULL COMMENT '终点节点键',
    relation VARCHAR(32) NOT NULL COMMENT 'MENTIONS/CO_OCCURS/INTERACTS_WITH/HAS_ATTRIBUTE/SAME_TOPIC',
    weight DECIMAL(6,3) NOT NULL DEFAULT 0.5 COMMENT '路径打分权重',
    chunk_key VARCHAR(255) NOT NULL COMMENT '证据所在切片：每条边都能指回一条知识条目',
    snippet VARCHAR(500) NULL COMMENT '证据原文片段（句子/标签）',
    offset_start INT NOT NULL DEFAULT 0 COMMENT '片段在切片正文中的起始偏移',
    offset_end INT NOT NULL DEFAULT 0 COMMENT '片段在切片正文中的结束偏移',
    content_hash CHAR(32) NULL COMMENT '切片正文 MD5，用于增量复用抽取结果',
    props_json VARCHAR(1000) NULL COMMENT '别名、属性键值、共享标签等',
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_edge_key (edge_key),
    KEY idx_edge_from (from_key),
    KEY idx_edge_to (to_key),
    KEY idx_edge_relation (relation),
    KEY idx_edge_chunk (chunk_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '知识图谱边（带原文溯源）';

-- 检索决策轨迹：记录每次问答的检索判断（跳过/检索/改写/不足）、依据与校验指标。
-- 表不可用时写入静默降级，不影响问答主链路。
CREATE TABLE IF NOT EXISTS rag_retrieval_trace (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id VARCHAR(64) NOT NULL COMMENT '请求标识，响应里回传便于对账',
    scene VARCHAR(32) NULL COMMENT '场景：knowledge_ask / agent_tool / rag',
    user_id BIGINT NULL COMMENT '提问账号',
    elder_id BIGINT NULL COMMENT '关注老人',
    question VARCHAR(500) NULL COMMENT '用户原问题',
    normalized VARCHAR(500) NULL COMMENT '归一化后的问题',
    decision VARCHAR(16) NOT NULL COMMENT 'SKIP/RETRIEVE/REWRITE/INSUFFICIENT',
    reason VARCHAR(500) NULL COMMENT '决策依据（规则或模型给的原因）',
    source VARCHAR(16) NULL COMMENT '决策来源：llm/rule/fallback',
    attempt INT NOT NULL DEFAULT 1 COMMENT '本次问答的检索尝试次数',
    queries_json VARCHAR(2000) NULL COMMENT '实际使用的检索词序列',
    seeds_json VARCHAR(1000) NULL COMMENT '图谱实体种子',
    hit_titles_json VARCHAR(2000) NULL COMMENT '命中的条目标题',
    validation_json VARCHAR(1000) NULL COMMENT '相关性/完整性/可用性与最终动作',
    latency_ms BIGINT NOT NULL DEFAULT 0 COMMENT '端到端耗时',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_trace_created (created_at),
    KEY idx_trace_decision (decision)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'RAG 检索决策轨迹';
