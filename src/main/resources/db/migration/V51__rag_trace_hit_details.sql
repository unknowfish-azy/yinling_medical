-- 检索归因：记录每条命中是靠哪一路召回（primary / 改写词 / hyde）、命中父条目的哪个子块字段。
-- 用于回答「父子索引到底靠标题、正文还是常见问法起作用」以及 Multi-Query / HyDE 是否真的带来增益。
-- 只新增一列，旧轨迹行为 null，不影响已有查询。
ALTER TABLE rag_retrieval_trace
    ADD COLUMN hit_details_json VARCHAR(4000) NULL
        COMMENT '命中明细：[{title, routes:[primary|改写词|hyde], field:title|body|question, score}]'
        AFTER hit_titles_json;
