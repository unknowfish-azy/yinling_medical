package com.example.ylysh.service.nurse;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 未服药表达识别器。
 * <p>
 * 数字护士与老人端确认接口共用同一套规则，避免两处词表不一致：
 * 一处认为「没吃药」是反馈，另一处却认为「没听清」。
 * 覆盖「没吃药 / 还没吃 / 忘了吃 / 没按时吃 / 漏了一顿 / 药没吃」等口语，
 * 同时排除「没吃饭 / 忘了吃饭 / 没吃错药」等非用药场景。
 */
public final class MedicationNegation {

    /** 吃/服 后面紧跟这些词时属于进食或固定搭配，不是用药反馈 */
    private static final String NOT_FOOD_OR_IDIOM =
            "(?!饭|菜|东西|餐|水果|点心|零食|肉|面条|粥|汤|早点|早饭|午饭|晚饭"
                    + "|错|坏|好|醋|亏|几口|一口|两口)";

    /** 正向否定：没吃药 / 还没吃 / 忘了吃 / 没按时吃 / 漏吃 / 没服用 */
    private static final Pattern NEGATED = Pattern.compile(
            "(没有|还没|忘记|没|未|忘|漏)(了)?(按时|按点)?"
                    + "(吃" + NOT_FOOD_OR_IDIOM + "|服(?!气|务|从|饰|装|软))");

    /** 漏了一顿 / 漏了一次 / 漏了一回 */
    private static final Pattern MISSED_DOSE = Pattern.compile(
            "漏(了)?[一二三四五六七八九十0-9]+顿|漏(了)?(一次|一回)");

    private MedicationNegation() {
    }

    /**
     * 命中未服药表达时返回命中的片段，否则返回 null。
     */
    public static String find(String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        String text = message.replaceAll("\\s+", "");
        Matcher matcher = NEGATED.matcher(text);
        if (matcher.find()) {
            return matcher.group();
        }
        matcher = MISSED_DOSE.matcher(text);
        if (matcher.find()) {
            return matcher.group();
        }
        return null;
    }
}