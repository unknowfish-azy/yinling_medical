package com.example.ylysh.service.rag.context;

/**
 * 一条待纳入提示词的上下文切片。
 * <p>
 * 预算以「字符数」为单位，与现有 {@code RagAnswerService} 的 {@code MAX_CONTEXT_CHARS} 口径一致，
 * 便于无缝替换硬上限逻辑。切片顺序即相关性顺序，预算器<b>不重排</b>，只按序纳入。
 *
 * @param title    条目标题，渲染为「[序号] 标题」
 * @param content  正文，超预算时按字符截断
 * @param metaLine 来源行（含「来源/复核日期/证据等级」或「媒体类型/文件/定位」），可为空
 * @param kind     切片类型，决定单条上限与是否走图谱预算
 * @param score    相关性分数，仅用于低分丢弃；0 表示不参与低分过滤
 */
public record ContextSlice(String title, String content, String metaLine,
                           SliceKind kind, double score) {

    public ContextSlice {
        title = title == null ? "" : title;
        content = content == null ? "" : content;
        metaLine = metaLine == null ? "" : metaLine;
        kind = kind == null ? SliceKind.DOCUMENT : kind;
    }

    /** 纳入该切片所需的字符成本：标题 + 正文 + 来源行 + 固定分隔 */
    public int cost() {
        return title.length() + content.length() + metaLine.length() + 4;
    }

    public static ContextSlice document(String title, String content) {
        return new ContextSlice(title, content, "", SliceKind.DOCUMENT, 0);
    }

    public static ContextSlice media(String title, String content, String metaLine) {
        return new ContextSlice(title, content, metaLine, SliceKind.MEDIA, 0);
    }

    public static ContextSlice graph(String title, String entities) {
        return new ContextSlice(title, "- 《" + title + "》 ← " + entities, "", SliceKind.GRAPH, 0);
    }
}
