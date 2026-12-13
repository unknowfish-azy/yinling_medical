package com.example.ylysh.service.rag.sag2;

/**
 * SAG2 索引单元：与既有知识切片一一对应，额外带来源文档与内容哈希以支持增量更新。
 *
 * @param chunkId     切片唯一键
 * @param sourceType  来源类型（knowledge / schema / column / metric / sample / sql_template）
 * @param sourceId    来源业务键
 * @param title       标题
 * @param content     正文
 * @param docPath     来源文档路径（增量更新的幂等键之一）
 * @param contentHash 内容哈希（增量更新的幂等键之一）
 */
public record Sag2Chunk(String chunkId, String sourceType, String sourceId, String title,
                        String content, String docPath, String contentHash) {

    /** 参与 BM25 的文本：标题 + 正文，与既有向量通道的 text() 口径一致 */
    public String text() {
        return (title == null ? "" : title) + "。" + (content == null ? "" : content);
    }

    public int tokenCount() {
        return text().length();
    }
}
