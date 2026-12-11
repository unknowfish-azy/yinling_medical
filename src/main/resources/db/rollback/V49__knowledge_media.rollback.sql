-- 回滚 V49：删除多模态入库相关表。文本知识库表（knowledge_chunk_vector）不受影响。
DROP TABLE IF EXISTS knowledge_media_chunk;
DROP TABLE IF EXISTS knowledge_media_asset;
