package com.example.ylysh.service.knowledge;

import java.util.List;

/**
 * 知识库切片：RAG 的最小召回单元。
 * <p>
 * 切片由 {@code care-knowledge.md} 的二级标题段落切出，一个条目即一个切片，
 * 携带回答溯源所需的全部元数据（标题、来源、发布机构、复核日期、证据等级、标签）。
 * 这些字段随切片一起进入向量库，保证「召回什么就能标注什么」。
 *
 * @param key           切片唯一键（条目标题）
 * @param title         条目标题
 * @param content       正文
 * @param category      分类
 * @param source        来源文献
 * @param issuer        发布机构
 * @param reviewedAt    复核日期（可空）
 * @param tags          标签
 * @param evidenceLevel 证据等级
 */
public record KnowledgeChunk(String key, String title, String content, String category,
                             String source, String issuer, String reviewedAt,
                             List<String> tags, String evidenceLevel) {

    /** 向量化文本：标题进向量，避免「鼻胃管固定」这类短语只出现在标题时召不回 */
    public String text() {
        return title + "。" + content;
    }

    public List<String> tagsOrEmpty() {
        return tags == null ? List.of() : tags;
    }
}
