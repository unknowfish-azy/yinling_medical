package com.example.ylysh.service.rag;

import com.example.ylysh.service.knowledge.KnowledgeChunk;

import java.util.ArrayList;
import java.util.List;

/**
 * 父子索引里的子块：真正进向量库、参与余弦排序的最小单元。
 * <p>
 * 一个知识条目（父块）拆成标题、正文句窗与常见问法若干子块；命中任一子块都算命中父条目，
 * 回填给生成模型的是父条目全文，避免只召回半句话造成答非所问。
 * 关闭父子切分时退化为 1:1（子块即父块、键不变），检索结果与升级前逐条一致。
 *
 * @param chunk     子块本体，key 为「父键#字段序号」，元数据沿用父条目
 * @param parentKey 父条目键（{@link KnowledgeChunk#key()}），用于命中后回填全文
 * @param field     子块来源字段：{@code title} / {@code body} / {@code question}
 * @param ordinal   同字段内的序号，从 0 开始
 */
public record RagChildChunk(KnowledgeChunk chunk, String parentKey, String field, int ordinal) {

    public static final String FIELD_TITLE = "title";
    public static final String FIELD_BODY = "body";
    public static final String FIELD_QUESTION = "question";

    /**
     * 进向量库的文本：
     * 问法子块只放问题原文（标题会稀释口语问法的语义），标题子块只放标题，正文子块带上标题保证主题不丢。
     */
    public String text() {
        if (FIELD_QUESTION.equals(field)) {
            return chunk.content();
        }
        if (FIELD_TITLE.equals(field)) {
            return chunk.title();
        }
        return chunk.title() + "。" + chunk.content();
    }

    /** 子块唯一键：父键 + 字段 + 序号，保证同一父条目下多句正文、多条问法互不覆盖 */
    public static String childKey(String parentKey, String field, int ordinal) {
        return parentKey + "#" + field + ordinal;
    }

    /** 不切分时的退化形态：父块自己就是唯一子块，键与正文都保持不变，存量向量可直接复用 */
    public static RagChildChunk ofParent(KnowledgeChunk parent) {
        return new RagChildChunk(parent, parent.key(), FIELD_BODY, 0);
    }

    public static List<RagChildChunk> oneToOne(List<KnowledgeChunk> parents) {
        List<RagChildChunk> children = new ArrayList<>();
        for (KnowledgeChunk parent : parents == null ? List.<KnowledgeChunk>of() : parents) {
            children.add(ofParent(parent));
        }
        return List.copyOf(children);
    }
}
