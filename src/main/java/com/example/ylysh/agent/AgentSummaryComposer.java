package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 长会话压缩摘要：只做原文摘录，不生成新事实。
 * <p>
 * 固定四段：{@code 主诉求 / 关键事实 / 待办 / 下一步}。
 * 被裁掉的问答里，问题进"主诉求"，含数字或指标名的句子进"关键事实"，
 * 含行动词的句子进"待办"；没有内容的段落写"（无）"，避免摘要看起来缺段。
 */
public final class AgentSummaryComposer {

    static final String MAIN = "主诉求";
    static final String FACT = "关键事实";
    static final String TODO = "待办";
    static final String NEXT = "下一步";

    private static final int MAIN_MAX = 2;
    private static final int FACT_MAX = 3;
    private static final int TODO_MAX = 2;
    private static final int NEXT_MAX = 1;
    private static final int ITEM_MAX = 70;
    private static final int DEFAULT_MAX_CHARS = 600;

    private static final Pattern SENTENCE = Pattern.compile("[。！？；\\n]");
    private static final Pattern FACT_WORD = Pattern.compile(
            "\\d|血压|血糖|体温|心率|依从率|漏服|呼救|毫克|毫升|mg");
    private static final Pattern ACTION_WORD = Pattern.compile(
            "建议|需要|请|记得|应|及时|尽快|联系|就医|复诊|观察|避免|不要");

    private AgentSummaryComposer() {
    }

    /** 把被裁掉的历史压缩成四段摘要；existing 为空时视为首次压缩 */
    public static String compose(String existing, List<AgentMemoryStore.Turn> evicted, int maxChars) {
        int limit = maxChars > 0 ? maxChars : DEFAULT_MAX_CHARS;
        Sections sections = parse(existing);
        if (evicted != null) {
            for (AgentMemoryStore.Turn turn : evicted) {
                if (turn == null) {
                    continue;
                }
                add(sections.main, clip(turn.question()), MAIN_MAX);
                for (String sentence : sentences(turn.answer())) {
                    if (FACT_WORD.matcher(sentence).find()) {
                        add(sections.facts, clip(sentence), FACT_MAX);
                    }
                    if (ACTION_WORD.matcher(sentence).find()) {
                        add(sections.todos, clip(sentence), TODO_MAX);
                    }
                }
            }
        }
        String result = render(sections);
        // 超出预算时从后往前收：先删待办，再删关键事实，最后删主诉求；四段标题始终保留
        while (result.length() > limit && !sections.todos.isEmpty()) {
            sections.todos.remove(sections.todos.size() - 1);
            result = render(sections);
        }
        while (result.length() > limit && !sections.facts.isEmpty()) {
            sections.facts.remove(sections.facts.size() - 1);
            result = render(sections);
        }
        while (result.length() > limit && !sections.main.isEmpty()) {
            sections.main.remove(sections.main.size() - 1);
            result = render(sections);
        }
        return result.length() > limit ? result.substring(0, limit) : result;
    }

    private static Sections parse(String existing) {
        Sections sections = new Sections();
        if (existing == null || existing.isBlank()) {
            return sections;
        }
        for (String line : existing.split("\\n")) {
            String text = line.trim();
            if (text.isEmpty()) {
                continue;
            }
            if (text.startsWith(MAIN + "：")) {
                addAll(sections.main, text.substring((MAIN + "：").length()), MAIN_MAX);
            } else if (text.startsWith(FACT + "：")) {
                addAll(sections.facts, text.substring((FACT + "：").length()), FACT_MAX);
            } else if (text.startsWith(TODO + "：")) {
                addAll(sections.todos, text.substring((TODO + "：").length()), TODO_MAX);
            } else if (text.startsWith(NEXT + "：")) {
                addAll(sections.next, text.substring((NEXT + "：").length()), NEXT_MAX);
            } else {
                // 兼容旧的 "Q:… A:…" 摘要：整段保留在关键事实里，升级时不丢历史
                add(sections.facts, clip(text), FACT_MAX);
            }
        }
        return sections;
    }

    private static List<String> sentences(String text) {
        List<String> result = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return result;
        }
        for (String part : SENTENCE.split(text)) {
            String clean = part.trim();
            if (!clean.isEmpty()) {
                result.add(clean);
            }
        }
        return result;
    }

    private static String clip(String text) {
        if (text == null) {
            return "";
        }
        String clean = text.replaceAll("\\s+", " ").trim();
        return clean.length() > ITEM_MAX ? clean.substring(0, ITEM_MAX) + "…" : clean;
    }

    private static void addAll(Set<String> target, String text, int max) {
        if (text == null || text.isBlank() || "（无）".equals(text.trim())) {
            return;
        }
        for (String part : text.split("[；;]")) {
            add(target, part.trim(), max);
        }
    }

    private static void add(Set<String> target, String item, int max) {
        if (item == null || item.isBlank() || target.size() >= max) {
            return;
        }
        target.add(item);
    }

    private static String render(Sections sections) {
        StringBuilder text = new StringBuilder();
        append(text, MAIN, sections.main);
        append(text, FACT, sections.facts);
        append(text, TODO, sections.todos);
        append(text, NEXT, sections.next);
        return text.toString();
    }

    private static void append(StringBuilder text, String label, Set<String> items) {
        if (text.length() > 0) {
            text.append('\n');
        }
        text.append(label).append("：");
        if (items.isEmpty()) {
            text.append("（无）");
        } else {
            text.append(String.join("；", items));
        }
    }

    private static final class Sections {
        private final Set<String> main = new LinkedHashSet<>();
        private final Set<String> facts = new LinkedHashSet<>();
        private final Set<String> todos = new LinkedHashSet<>();
        private final Set<String> next = new LinkedHashSet<>();
    }
}