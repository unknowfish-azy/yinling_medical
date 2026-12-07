package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 唤醒词检测（<b>文本层</b>）。
 * <p>
 * 说明边界，避免把能力说大：这不是声学唤醒。系统不做本地音频唤醒词检测
 * （那需要 KWS 模型、麦克风常驻与功耗预算），而是在<b>语音识别之后</b>判断这句话
 * 有没有在叫助手。它解决的是同一个业务问题——"老人对着设备说话时，没叫名字的闲聊
 * 不该被当成指令"——但技术路径不同，成本相差两个数量级，适合当前没有专用硬件的阶段。
 * <p>
 * 为什么要处理同音字：老人说话带口音、ASR 会把"小犀"识别成"小西/小希/小熙"。
 * 这里不采用"差一个字就算命中"的通用模糊匹配——两字中文词几乎总能找到只差一字的组合，
 * 日常对话会被误唤醒成指令。改用显式白名单：命中变体给较低置信度，
 * 未列出的写法则视为没叫助手。
 */
public final class WakeWordDetector {

    /** 唤醒词表：产品名与常用称呼。顺序影响匹配优先级（靠前的更优先） */
    public static final List<String> WAKE_WORDS = List.of("小犀", "灵犀", "守护", "小灵");

    /**
     * ASR 常见同音写法，显式列出而不是用"差一个字"的通用模糊匹配。
     * <p>
     * 第一版就是用编辑距离做容错，结果日常对话里的两个字与唤醒词只差一个字，
     * 直接把闲聊唤醒成了指令。两字中文词几乎总能找到差一字的组合，
     * 因此这里改成白名单：宁可少认几个变体，也不要把闲聊当指令。
     */
    // 旧品牌的同音变体随品牌一并下线，不再保留；
    // 新词「守护」是通用词，ASR 误写概率低，暂不列举变体。
    private static final java.util.Map<String, List<String>> ASR_ALIASES = java.util.Map.of(
            "小犀", List.of("小西", "小希", "小熙", "小溪", "小锡"),
            "灵犀", List.of("灵西", "灵希", "灵溪", "凌西", "凌希"),
            "小灵", List.of("小玲", "晓玲", "小凌", "小龄"),
            "守护", List.of());

    /** 只允许在开头这段范围内找唤醒词，避免正文提到唤醒词被误唤醒 */
    private static final int PREFIX_WINDOW = 6;

    /** 唤醒词本身太短时（1 字）误触发率极高，直接不作为唤醒词 */
    private static final int MIN_WORD_LENGTH = 2;

    /** 归一化：去掉空白与常见标点，统一小写 */
    private static final Pattern NOISE = Pattern.compile("[\\s\\p{Punct}，。；：、！？…—·（）【】《》“”‘’]");

    private WakeWordDetector() {
    }

    /**
     * 检测结果。
     *
     * @param woke       是否命中唤醒词
     * @param command    去掉唤醒词后的指令文本；空串表示"只叫了名字没说事"
     * @param matched    命中的唤醒词（模糊命中时为识别到的写法）
     * @param confidence 置信度 0~100：精确 100，模糊 80
     * @param note       人话说明，便于前端提示"再说一句要做什么"
     */
    public record Result(boolean woke, String command, String matched, int confidence, String note) {

        public static Result none(String text) {
            return new Result(false, text == null ? "" : text, "", 0, "");
        }
    }

    /** 默认最小指令长度：短于该长度视为"只叫了名字" */
    public static final int DEFAULT_MIN_COMMAND = 2;

    public static Result detect(String text) {
        return detect(text, DEFAULT_MIN_COMMAND, WAKE_WORDS);
    }

    /**
     * @param text             ASR 文本
     * @param minCommandLength 去掉唤醒词后，短于该长度就提示"请再说一句要做什么"
     */
    public static Result detect(String text, int minCommandLength) {
        return detect(text, minCommandLength, WAKE_WORDS);
    }

    /**
     * 使用调用方给定的唤醒词表检测。
     * <p>
     * 唤醒词由 {@code care.agent.persona.wake-words} 配置，换名字后必须换这里，
     * 否则会出现「界面叫小犀，后台只认灵犀」的割裂。同音变体只对内置词生效，
     * 自定义词没有可枚举的变体，按精确匹配处理。
     *
     * @param wakeWords 自定义唤醒词；null / 空回退内置表
     */
    public static Result detect(String text, int minCommandLength, Collection<String> wakeWords) {
        if (text == null || text.isBlank()) {
            return Result.none(text);
        }
        String normalized = NOISE.matcher(text).replaceAll("");
        if (normalized.isEmpty()) {
            return Result.none(text);
        }
        String head = normalized.substring(0, Math.min(PREFIX_WINDOW, normalized.length()));
        List<String> candidates = normalizeWords(wakeWords);

        // 1) 精确命中：优先取最靠前的
        int bestIndex = -1;
        String bestWord = "";
        for (String word : candidates) {
            int index = head.indexOf(word);
            if (index >= 0 && (bestIndex < 0 || index < bestIndex)) {
                bestIndex = index;
                bestWord = word;
            }
        }
        int confidence = 100;
        if (bestIndex < 0) {
            // 2) 同音变体命中：只认白名单里的写法，且基础唤醒词仍在当前词表内
            Alias alias = aliasMatch(head, candidates);
            if (alias == null) {
                return Result.none(text);
            }
            bestIndex = alias.index();
            bestWord = alias.text();
            confidence = 80;
        }

        String command = strip(normalized.substring(bestIndex + bestWord.length()));
        if (command.length() < minCommandLength) {
            return new Result(true, "", bestWord, confidence,
                    "只听到了「" + bestWord + "」，请再说一句要做什么，比如「今天吃药了吗」");
        }
        return new Result(true, command, bestWord, confidence, "");
    }

    /**
     * 只取指令、不关心命中信息；未命中时原样返回。
     * 供对话入口在规划前调用：叫了名字就按后面的内容理解，不叫名字也照常处理。
     */
    public static String stripWakeWord(String text) {
        Result result = detect(text);
        return result.woke() && !result.command().isBlank() ? result.command() : text;
    }

    private record Alias(int index, String text) {
    }

    /** 在开头窗口里按白名单找同音写法，取最靠前的一个；基础词不在当前词表内则忽略 */
    private static Alias aliasMatch(String head, List<String> candidates) {
        Alias best = null;
        for (java.util.Map.Entry<String, List<String>> entry : ASR_ALIASES.entrySet()) {
            if (!candidates.contains(entry.getKey())) {
                continue;
            }
            for (String variant : entry.getValue()) {
                int index = head.indexOf(variant);
                if (index >= 0 && (best == null || index < best.index())) {
                    best = new Alias(index, variant);
                }
            }
        }
        return best;
    }

    /**
     * 规整词表：去空白、去重、过滤过短的词；为空回退内置表。
     * 与 {@link AgentPersona} 的规则保持一致，避免「配置能存、检测不认」。
     */
    private static List<String> normalizeWords(Collection<String> words) {
        if (words == null || words.isEmpty()) {
            return WAKE_WORDS;
        }
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        for (String word : words) {
            String trimmed = word == null ? "" : word.trim();
            if (trimmed.length() >= MIN_WORD_LENGTH) {
                cleaned.add(trimmed);
            }
        }
        return cleaned.isEmpty() ? WAKE_WORDS : new ArrayList<>(cleaned);
    }

    /** 去掉指令开头残留的标点与连接词 */
    private static String strip(String command) {
        String text = command.trim();
        while (!text.isEmpty() && "，,。.、；;：:！!？? ".indexOf(text.charAt(0)) >= 0) {
            text = text.substring(1);
        }
        return text;
    }

    /** 唤醒词表（供接口展示与设备端烧录），附带长度约束说明 */
    public static List<String> words() {
        return words(WAKE_WORDS);
    }

    /** 按给定词表返回可用的唤醒词（去重、过滤过短） */
    public static List<String> words(Collection<String> wakeWords) {
        return normalizeWords(wakeWords);
    }

    /** 归一化后再比较，供设备端做本地预判时复用同一套规则 */
    public static String normalize(String text) {
        return text == null ? "" : NOISE.matcher(text).replaceAll("").toLowerCase(Locale.ROOT);
    }
}
