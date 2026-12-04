package com.example.ylysh.service;

import com.example.ylysh.catalog.DrugCatalog;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 药名文本比对（纯函数层）：照片核验与离线评测共用同一套规则。
 * <p>
 * 抽出来的原因：{@link EvidenceVerificationService} 里的相似度与阈值以前只能靠线上真实照片验证，
 * 改一次阈值没有任何回归保护。把"怎么算像"与"多少算像"独立出来后，
 * {@code evaluation/ocr-verify-set.json} 里的标注样本可以直接跑这套规则，
 * 阈值调整前先看漏检率/误判率怎么变。
 * <p>
 * 三层判定：
 * <ol>
 *   <li>归一化后包含药名主干 → 1.0（"拜阿司匹灵 阿司匹林肠溶片 100mg" 命中）；</li>
 *   <li>去剂型后互相包含 → 0.9（"阿司匹林" vs "阿司匹林肠溶"）；</li>
 *   <li>否则取字符二元组 Dice 系数（对 OCR 错字、缺字比较宽容）。</li>
 * </ol>
 * <b>边界</b>：这是字面相似度，不懂药理。同成分不同商品名（拜阿司匹灵 vs 阿司匹林）
 * 会落到"需复核"而不是"一致"——宁可疑一下，也不要把吃错药判成没问题。
 */
public final class OcrTextMatcher {

    /** 常见剂型后缀，用于提取药名主干 */
    private static final Pattern FORM_SUFFIX = Pattern.compile(
            "(片剂|分散片|缓释片|控释片|肠溶片|肠溶胶囊|缓释胶囊|控释胶囊|咀嚼片|泡腾片|"
                    + "口腔崩解片|含片|软胶囊|胶囊|颗粒|口服液|糖浆|软膏|乳膏|凝胶|"
                    + "喷雾剂|气雾剂|滴眼液|滴耳液|滴鼻液|注射液|粉针剂|粉针|栓|散剂|贴剂|贴膏|"
                    + "膜剂|洗剂|酊剂|混悬液|干混悬剂|滴剂|合剂|溶液|胶浆|茶剂|片|丸|散|锭)+$");

    private static final Pattern HAN_PATTERN = Pattern.compile("[\\u4e00-\\u9fa5]");

    /** 默认阈值：>=match 判一致，>=review 判需复核，其余判不一致 */
    public static final double DEFAULT_MATCH_THRESHOLD = 0.62;
    public static final double DEFAULT_REVIEW_THRESHOLD = 0.38;

    public static final String MATCHED = "matched";
    public static final String UNCERTAIN = "uncertain";
    public static final String MISMATCH = "mismatch";
    public static final String UNREADABLE = "unreadable";

    private OcrTextMatcher() {
    }

    /** 去空白与标点，统一大写，避免"阿司匹林 肠溶片"与"阿司匹林肠溶片"被判成两回事 */
    public static String normalize(String text) {
        return text == null ? ""
                : text.replaceAll("[\\s\\p{Punct}，。；：、（）【】《》·]", "").toUpperCase();
    }

    /** 提取药名主干：去掉剂型后缀，便于"阿司匹林肠溶片"与"阿司匹林"互相匹配 */
    public static String core(String medicine) {
        String normalized = normalize(medicine);
        String core = FORM_SUFFIX.matcher(normalized).replaceAll("");
        if (core.length() < 2) {
            return normalized;
        }
        return core;
    }

    /** 汉字个数：少于 2 个汉字的行不参与药名比对（多为剂量、厂名、英文） */
    public static int hanCount(String text) {
        int count = 0;
        Matcher matcher = HAN_PATTERN.matcher(text == null ? "" : text);
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    /**
     * 药名主干与某一行文字的相似度，取值 0~1。
     *
     * @param core 由 {@link #core(String)} 得到的药名主干
     * @param line OCR 识别出的一行文字
     */
    public static double similarity(String core, String line) {
        String normalizedLine = normalize(line);
        if (normalizedLine.contains(core)) {
            return 1.0;
        }
        String lineCore = FORM_SUFFIX.matcher(normalizedLine).replaceAll("");
        if (lineCore.length() >= 2 && (core.contains(lineCore) || lineCore.contains(core))) {
            return 0.9;
        }
        return Math.max(dice(bigrams(core), bigrams(lineCore)), dice(bigrams(core), bigrams(normalizedLine)));
    }

    /** 在多行 OCR 结果里找最像的一行；没有含 ≥2 个汉字的行时返回空串 */
    public static String bestLine(String expectedMedicine, List<String> lines) {
        String best = "";
        double bestScore = 0;
        for (String line : lines == null ? List.<String>of() : lines) {
            if (hanCount(line) < 2) {
                continue;
            }
            double score = aliasAwareScore(expectedMedicine, line);
            if (score > bestScore) {
                bestScore = score;
                best = line;
            }
        }
        return best;
    }

    /** 最高相似度；没有任何可比行时返回 0 */
    public static double bestScore(String expectedMedicine, List<String> lines) {
        double best = 0;
        for (String line : lines == null ? List.<String>of() : lines) {
            if (hanCount(line) < 2) {
                continue;
            }
            best = Math.max(best, aliasAwareScore(expectedMedicine, line));
        }
        return best;
    }

    /**
     * 带药品词典的相似度：字面比对之外，再查一次"是不是同一成分的别名"。
     * <p>
     * 典型场景是"拜阿司匹灵"与计划里的"阿司匹林肠溶片"——字面相似度只有 0.57，
     * 会被判成需复核，但词典里两者是同一成分。命中别名给 0.95，
     * 仍低于完全相同（1.0），保留"完全一致"与"同成分不同写法"的区分度。
     */
    public static double aliasAwareScore(String expectedMedicine, String line) {
        double lexical = similarity(core(expectedMedicine), line);
        if (lexical >= 1.0) {
            return lexical;
        }
        DrugCatalog.Drug drug = DrugCatalog.resolve(expectedMedicine).orElse(null);
        if (drug == null) {
            return lexical;
        }
        String normalizedLine = normalize(line);
        for (String alias : drug.aliases()) {
            String aliasCore = core(alias);
            if (aliasCore.length() >= 2 && normalizedLine.contains(aliasCore)) {
                return Math.max(lexical, 0.95);
            }
        }
        return lexical;
    }

    /** 是否识别到了足够的汉字（不足则视为"未能识别"，不再进入相似度判定） */
    public static boolean readable(List<String> lines) {
        String joined = lines == null ? "" : String.join(" ", lines);
        return hanCount(joined) >= 2;
    }

    /** 按阈值给出三分类结论；不可读由调用方先判断 */
    public static String decide(double score, double matchThreshold, double reviewThreshold) {
        if (score >= matchThreshold) {
            return MATCHED;
        }
        return score >= reviewThreshold ? UNCERTAIN : MISMATCH;
    }

    private static Set<String> bigrams(String text) {
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i < text.length() - 1; i++) {
            grams.add(text.substring(i, i + 2));
        }
        return grams;
    }

    /** Dice 系数：2×交集 / (集合大小之和) */
    private static double dice(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        long overlap = left.stream().filter(right::contains).count();
        return 2.0 * overlap / (left.size() + right.size());
    }
}
