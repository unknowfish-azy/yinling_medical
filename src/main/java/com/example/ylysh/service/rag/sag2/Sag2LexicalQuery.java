package com.example.ylysh.service.rag.sag2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SAG2 中文词法查询构造。
 * <p>
 * SQLite FTS5 的 trigram 分词要求查询串至少 3 个字符，无法直接匹配「褥疮 / 漏服」这类两字词，
 * 更无法匹配「尿管怎么固定」与「尿管固定方法」这类换序表述。这里做两层召回：
 * </p>
 * <ol>
 *   <li>把每个检索片段切成三元组（trigram），用 {@code OR} 组成 MATCH 表达式，走原生 bm25() 排序；</li>
 *   <li>把片段切成二元组，用 {@code LIKE} 补召回，补足短词与换序场景，分数压到三元组之下。</li>
 * </ol>
 * 多个片段（问题 + 扩词）分别切片后再合并，避免跨片段边界产生无意义的三元组。
 */
final class Sag2LexicalQuery {

    /** 三元组数量上限：过长查询均匀抽样，避免 MATCH 表达式失控 */
    static final int MAX_SHINGLES = 40;
    /** 二元组数量上限 */
    static final int MAX_BIGRAMS = 24;

    /**
     * 中文停用词：口语提问里高频但无语义指向的词。
     * <p>它们会让三元组/二元组召回被「什么、怎么、要注意」这类通用串淹没，
     * 既拉低相关性排序也拖慢检索；按长词优先顺序整体剔除。</p>
     */
    private static final List<String> STOPWORDS = List.of(
            "怎么办", "怎么样", "怎样", "怎么", "什么", "哪些", "哪个", "多少", "为什么", "为何",
            "如何", "是不是", "能不能", "会不会", "有没有", "需不需要", "要不要", "该不该", "可不可以",
            "请问", "想知道", "想了解", "的方法", "方法", "办法", "时候", "注意", "应该", "建议",
            "咨询", "处理", "进行", "我们", "你们", "他们", "它们", "自己", "这个", "那个", "这些",
            "那些", "老人", "家属",
            "的", "了", "吗", "呢", "吧", "啊", "呀", "嘛", "哦", "我", "你", "他", "她", "它",
            "们", "是", "有", "在", "和", "跟", "与", "或", "就", "都", "也", "又", "还", "把",
            "被", "让", "给", "对", "从", "到", "要", "会", "能", "可", "该", "得", "着", "过",
            "去", "来", "做", "想", "说", "看", "问", "个", "些", "及", "并");

    private Sag2LexicalQuery() {
    }

    /**
     * 口语 → 规范术语映射。
     * <p>词法降级（未配置 JEV 模型）时没有模型扩词，标注集里的口语改写会直接漏召回；
     * 这里内置一小份高置信映射，仅在问题里出现口语说法、且没有规范说法时追加，
     * 既补召回又不会给普通问题引入无关词。</p>
     */
    private static final Map<String, String> COLLOQUIAL = new LinkedHashMap<>();

    static {
        COLLOQUIAL.put("忘了吃药", "漏服");
        COLLOQUIAL.put("忘记吃药", "漏服");
        COLLOQUIAL.put("忘吃药", "漏服");
        COLLOQUIAL.put("没吃药", "漏服");
        COLLOQUIAL.put("噎着", "噎食");
        COLLOQUIAL.put("噎到", "噎食");
        COLLOQUIAL.put("呛着", "呛咳");
        COLLOQUIAL.put("拉肚子", "腹泻");
        COLLOQUIAL.put("发烧", "发热");
        COLLOQUIAL.put("喘不上气", "呼吸困难");
        COLLOQUIAL.put("血压高", "高血压");
    }

    /** 从问题里提取可追加的规范术语（保序去重，最多 3 个） */
    static List<String> synonyms(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : COLLOQUIAL.entrySet()) {
            if (question.contains(entry.getKey()) && !question.contains(entry.getValue())) {
                out.add(entry.getValue());
            }
        }
        return cap(new ArrayList<>(out), 3);
    }

    /** 归一化：仅保留字母数字并小写，再整体剔除中文停用词 */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String result = com.example.ylysh.service.rag.RagQueryPlanner.normalize(text);
        for (String stopword : STOPWORDS) {
            if (!stopword.isEmpty() && result.contains(stopword)) {
                result = result.replace(stopword, "");
            }
        }
        return result;
    }

    /** 字符 n 元组，去重保序 */
    static List<String> grams(String text, int n) {
        List<String> out = new ArrayList<>();
        if (text == null || text.length() < n) {
            return out;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i + n <= text.length(); i++) {
            seen.add(text.substring(i, i + n));
        }
        out.addAll(seen);
        return out;
    }

    /** 合并多个片段的 n 元组，去重保序后均匀抽样到上限 */
    static List<String> gramsOf(List<String> texts, int n, int max) {
        Set<String> seen = new LinkedHashSet<>();
        if (texts != null) {
            for (String text : texts) {
                for (int i = 0; text != null && i + n <= text.length(); i++) {
                    seen.add(text.substring(i, i + n));
                }
            }
        }
        return cap(new ArrayList<>(seen), max);
    }

    /** 均匀抽样，保留首尾分布，避免长查询只剩开头 */
    static List<String> cap(List<String> values, int max) {
        if (max <= 0 || values.size() <= max) {
            return values;
        }
        List<String> out = new ArrayList<>(max);
        double step = values.size() / (double) max;
        for (int i = 0; i < max; i++) {
            out.add(values.get((int) (i * step)));
        }
        return out;
    }

    /** FTS5 MATCH 表达式：三元组 OR；无三元组时返回空串 */
    static String matchExpression(List<String> texts, int maxTerms) {
        List<String> shingles = gramsOf(texts, 3, maxTerms);
        if (shingles.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String shingle : shingles) {
            if (sb.length() > 0) {
                sb.append(" OR ");
            }
            sb.append('"').append(shingle.replace("\"", "")).append('"');
        }
        return sb.toString();
    }
}
