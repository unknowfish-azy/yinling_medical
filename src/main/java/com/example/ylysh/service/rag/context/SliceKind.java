package com.example.ylysh.service.rag.context;

/**
 * 上下文切片类型：决定预算策略与渲染方式。
 * <ul>
 *   <li>{@link #DOCUMENT} 知识库文本条目（默认，预算最宽松）；</li>
 *   <li>{@link #MEDIA} 多模态素材（图片/音频/视频切片，单条上限更紧）；</li>
 *   <li>{@link #GRAPH} 图谱关联块（只列链路标题，使用独立的图谱预算）。</li>
 * </ul>
 */
public enum SliceKind {
    DOCUMENT, MEDIA, GRAPH
}
