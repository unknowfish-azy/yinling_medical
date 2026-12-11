package com.example.ylysh.service.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 知识文档切片器：把 Markdown 源文档按二级标题切成条目切片。
 * <p>
 * 切分规则与知识库加载严格一致，独立出来是为了让「文档切片」这一步可以被单测直接验证：
 * 多长文档、哪种换行、有没有元数据行、标题重复或为空，都能在不启动 Spring 的情况下跑用例。
 * 也明确了兼容性边界——只认 {@code ## } 二级标题，说明段（第一个二级标题之前）不算条目；
 * 文档没有二级标题时整篇按一条处理，首行当标题（TXT/PDF 未转换就会退化成一条，见测试说明）。
 */
public final class KnowledgeMarkdownChunker {

    private static final Pattern HEADING = Pattern.compile("(?m)^##\\s+");

    private KnowledgeMarkdownChunker() {
    }

    /**
     * 切出切片草稿。<b>不做</b>元数据解析，正文原样返回，元数据行仍以 {@code >} 开头留在 body 里，
     * 由调用方按既有规则解析，避免切片器与知识库语义耦合。
     *
     * @param text Markdown 原文，可空
     * @return 切片列表；输入为空时返回空列表
     */
    public static List<Draft> split(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        // UTF-8 BOM 会让首个「## 」不在行首，必须先剥掉，否则第一条标题会带上不可见字符
        if (text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        // 从第一个二级标题开始解析：文档开头的说明段不算知识条目；
        // 用正则定位而不是 indexOf("\n## ")，否则文档以「## 」开头时第一条会被当成说明段丢掉
        Matcher matcher = HEADING.matcher(text);
        String source = matcher.find() ? text.substring(matcher.start()) : text;
        List<Draft> drafts = new ArrayList<>();
        for (String block : HEADING.split(source)) {
            String trimmed = block.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int lineEnd = trimmed.indexOf('\n');
            String title = lineEnd < 0 ? trimmed : trimmed.substring(0, lineEnd).trim();
            String body = lineEnd < 0 ? "" : trimmed.substring(lineEnd + 1);
            if (title.isEmpty()) {
                continue;
            }
            if (body.isBlank()) {
                // 只有标题没有正文的块不是知识条目，切片阶段就丢掉，避免空切片进向量库
                continue;
            }
            drafts.add(new Draft(title, body));
        }
        return List.copyOf(drafts);
    }

    /** 一个切片草稿：标题 + 未解析的正文（含元数据行） */
    public record Draft(String title, String body) {
    }
}