package com.example.ylysh.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 体征判定规则。
 * <p>
 * 只做「是否需要家属再看一眼」的分级，不做诊断。阈值取常见成人参考范围，
 * 前端与接口共用同一套判定，避免列表说正常、趋势图说偏高。
 */
public final class VitalRules {

    public static final String LEVEL_NORMAL = "normal";
    public static final String LEVEL_HIGH = "high";
    public static final String LEVEL_LOW = "low";

    private VitalRules() {
    }

    /** 判定结果：level 机器值、levelText 中文、reference 参考范围说明 */
    public record Assessment(String level, String levelText, String reference) {
    }

    public static boolean isSupported(String type) {
        return typeText(type) != null;
    }

    public static String typeText(String type) {
        if (type == null) {
            return null;
        }
        return switch (type) {
            case "bp" -> "血压";
            case "glucose" -> "血糖";
            case "heart" -> "心率";
            case "weight" -> "体重";
            case "spo2" -> "血氧";
            default -> null;
        };
    }

    public static String unitOf(String type) {
        if (type == null) {
            return "";
        }
        return switch (type) {
            case "bp" -> "mmHg";
            case "glucose" -> "mmol/L";
            case "heart" -> "次/分";
            case "weight" -> "kg";
            case "spo2" -> "%";
            default -> "";
        };
    }

    /**
     * 判定一次测量。血压用收缩压/舒张压，其余用 value。
     * 缺值时返回「无法判断」，不假装正常。
     */
    public static Assessment assess(String type, Integer systolic, Integer diastolic, BigDecimal value) {
        if (type == null) {
            return new Assessment(LEVEL_NORMAL, "无法判断", "缺少类型");
        }
        return switch (type) {
            case "bp" -> assessBloodPressure(systolic, diastolic);
            case "glucose" -> assessRange(value, 3.9, 7.8, "3.9–7.8 mmol/L（空腹）");
            case "heart" -> assessRange(value, 60, 100, "60–100 次/分");
            case "spo2" -> assessRange(value, 95, 100, "≥95%");
            case "weight" -> new Assessment(LEVEL_NORMAL, "已记录", "关注短期明显波动");
            default -> new Assessment(LEVEL_NORMAL, "无法判断", "未知类型");
        };
    }

    public static String levelText(String level) {
        if (LEVEL_HIGH.equals(level)) {
            return "偏高";
        }
        if (LEVEL_LOW.equals(level)) {
            return "偏低";
        }
        return "正常";
    }

    private static Assessment assessBloodPressure(Integer systolic, Integer diastolic) {
        String reference = "90–139 / 60–89 mmHg";
        if (systolic == null || diastolic == null) {
            return new Assessment(LEVEL_NORMAL, "无法判断", reference);
        }
        if (systolic >= 140 || diastolic >= 90) {
            return new Assessment(LEVEL_HIGH, levelText(LEVEL_HIGH), reference);
        }
        if (systolic < 90 || diastolic < 60) {
            return new Assessment(LEVEL_LOW, levelText(LEVEL_LOW), reference);
        }
        return new Assessment(LEVEL_NORMAL, levelText(LEVEL_NORMAL), reference);
    }

    private static Assessment assessRange(BigDecimal value, double min, double max, String reference) {
        if (value == null) {
            return new Assessment(LEVEL_NORMAL, "无法判断", reference);
        }
        double number = value.doubleValue();
        if (number > max) {
            return new Assessment(LEVEL_HIGH, levelText(LEVEL_HIGH), reference);
        }
        if (number < min) {
            return new Assessment(LEVEL_LOW, levelText(LEVEL_LOW), reference);
        }
        return new Assessment(LEVEL_NORMAL, levelText(LEVEL_NORMAL), reference);
    }

    /** 保留一位小数用于均值展示，避免血糖出现 6.466666 这类噪声 */
    public static BigDecimal average(java.util.Collection<BigDecimal> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal value : values) {
            if (value != null) {
                sum = sum.add(value);
            }
        }
        return sum.divide(BigDecimal.valueOf(values.size()), 1, RoundingMode.HALF_UP);
    }
}
