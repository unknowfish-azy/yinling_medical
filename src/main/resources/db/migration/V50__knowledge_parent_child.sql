-- 父子索引（Parent Document Retriever）：检索命中子块，回填父条目全文。
-- 子块 = 标题 / 正文句窗 / 常见问法，各自独立向量化；父行只存全文与元数据，不参与排序。
-- 存量行默认 chunk_type='parent' 且 parent_key 为空，视作「自己就是父块」，升级后检索行为不变。
ALTER TABLE knowledge_chunk_vector
    ADD COLUMN chunk_type VARCHAR(16) NOT NULL DEFAULT 'parent' COMMENT '行类型：parent 父条目 / child 子块' AFTER chunk_key,
    ADD COLUMN parent_key VARCHAR(255) NULL COMMENT '子块所属父条目键；父行为空' AFTER chunk_type,
    ADD COLUMN field VARCHAR(24) NULL COMMENT '子块来源字段：title/body/question' AFTER parent_key,
    ADD COLUMN ordinal INT NOT NULL DEFAULT 0 COMMENT '同字段内的子块序号，从 0 开始' AFTER field;

CREATE INDEX idx_kcv_parent_key ON knowledge_chunk_vector (parent_key);

-- 重建索引时需要先按父键取回同一父块的兄弟子块，这里补一个覆盖索引避免回表。
CREATE INDEX idx_kcv_type_parent ON knowledge_chunk_vector (chunk_type, parent_key);
