package com.example.ylysh.service.ocr;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OCR 文本清洗与格式归一化（纯函数，无外部依赖）。
 * 目标是把全角、空白、日期、金额、批准文号等常见噪声收敛成统一格式，
 * 同时保留原始值，避免清洗后无法追溯。
 */
public final class OcrTextCleaner {

    private static final Pattern HAN_SPACE = Pattern.compile("(?<=\\p{IsHan})\\s+(?=\\p{IsHan})");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern DATE = Pattern.compile(
            "(\\d{4})\\s*[年./-]\\s*(\\d{1,2})(?:\\s*[月./-]\\s*(\\d{1,2})\\s*日?)?");
    private static final Pattern COMPACT_DATE = Pattern.compile("(?<!\\d)(\\d{4})(\\d{2})(\\d{2})(?!\\d)");
    private static final Pattern AMOUNT = Pattern.compile("(\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?)");
    private static final Pattern APPROVAL = Pattern.compile("国药准字[A-Za-z]?\\d{8,}");
    private static final Pattern ID_NUMBER = Pattern.compile("\\d{17}[\\dXx]");
    private static final Pattern SPEC = Pattern.compile(
            "\\d+(?:\\.\\d+)?(?:mg|g|ml|μg|ug|毫克|克|毫升)(?:[xX*×]\\d+(?:片|粒|袋|支|丸|盒))?");

    private OcrTextCleaner() {
    }

    /** 全角转半角、去零宽字符、合并空白，并去掉汉字之间的 OCR 噪声空格 */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c == '\u3000') {
                builder.append(' ');
            } else if (c >= '\uFF01' && c <= '\uFF5E') {
                builder.append((char) (c - 0xFEE0));
            } else if (c != '\u200B' && c != '\uFEFF') {
                builder.append(c);
            }
        }
        String value = builder.toString().replace('\u00A0', ' ').trim();
        value = MULTI_SPACE.matcher(value).replaceAll(" ");
        return HAN_SPACE.matcher(value).replaceAll("");
    }

    /** 日期归一化为 yyyy-MM-dd；只有年月时返回 yyyy-MM；无法识别时返回原值 */
    public static String date(String raw) {
        String text = normalize(raw);
        Matcher matcher = DATE.matcher(text);
        if (matcher.find()) {
            return formatDate(matcher.group(1), matcher.group(2), matcher.group(3));
        }
        matcher = COMPACT_DATE.matcher(text);
        if (matcher.find()) {
            return formatDate(matcher.group(1), matcher.group(2), matcher.group(3));
        }
        return text;
    }

    /** 金额去币种、千分位与“元”，保留两位小数 */
    public static String amount(String raw) {
        String text = normalize(raw).replace("￥", "").replace("¥", "").replace("元", "").trim();
        Matcher matcher = AMOUNT.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        try {
            BigDecimal value = new BigDecimal(matcher.group(1).replace(",", ""));
            return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
        } catch (NumberFormatException e) {
            return text;
        }
    }

    /** 身份证号去空格并大写 X，格式不符时返回原值 */
    public static String idNumber(String raw) {
        String text = normalize(raw).replace(" ", "").toUpperCase(Locale.ROOT);
        Matcher matcher = ID_NUMBER.matcher(text);
        return matcher.find() ? matcher.group() : text;
    }

    /** 批准文号统一为“国药准字+字母+数字”，找不到时返回清洗后的原值 */
    public static String approvalNumber(String raw) {
        String text = normalize(raw);
        Matcher matcher = APPROVAL.matcher(text);
        return matcher.find() ? matcher.group() : text;
    }

    /** 规格统一单位与乘号，如“5 毫克 × 28 片”归一为“5mgx28片” */
    public static String specification(String raw) {
        String text = normalize(raw)
                .replace(" ", "")
                .replace("×", "x")
                .replace("*", "x")
                .replace("微克", "μg")
                .replace("毫克", "mg")
                .replace("毫升", "ml")
                .replace("克", "g");
        Matcher matcher = SPEC.matcher(text);
        return matcher.find() ? matcher.group() : text;
    }

    /** 药名去标签、括号与首尾标点，保留剂型后缀 */
    public static String drugName(String raw) {
        String text = normalize(raw)
                .replaceAll("^(药品名称|通用名称|商品名称|商品名|药名)[:：]?", "")
                .replaceAll("^[【\\[（(]", "")
                .replaceAll("[】\\]）)]$", "")
                .replaceAll("^[\\s:：·、,，]+", "")
                .replaceAll("[\\s:：·、,，]+$", "");
        return text.isBlank() ? normalize(raw) : text;
    }

    /** 从“标签：值”中取值；标签独占一行时取下一行；取不到返回空串 */
    public static String labeled(String line, java.util.List<String> nextLines, String... labels) {
        String text = normalize(line);
        for (String label : labels) {
            int index = text.indexOf(label);
            if (index < 0) {
                continue;
            }
            String value = text.substring(index + label.length())
                    .replaceAll("^[\\s:：]+", "").trim();
            if (value.isBlank() && nextLines != null && !nextLines.isEmpty()) {
                value = normalize(nextLines.get(0));
            }
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String formatDate(String year, String month, String day) {
        int y;
        int m;
        try {
            y = Integer.parseInt(year);
            m = Integer.parseInt(month);
        } catch (NumberFormatException e) {
            return year + "-" + month;
        }
        if (m < 1 || m > 12) {
            return year + "-" + month;
        }
        if (day == null || day.isBlank()) {
            return String.format("%04d-%02d", y, m);
        }
        int d;
        try {
            d = Integer.parseInt(day);
        } catch (NumberFormatException e) {
            return String.format("%04d-%02d", y, m);
        }
        if (d < 1 || d > 31) {
            return String.format("%04d-%02d", y, m);
        }
        return String.format("%04d-%02d-%02d", y, m, d);
    }
}