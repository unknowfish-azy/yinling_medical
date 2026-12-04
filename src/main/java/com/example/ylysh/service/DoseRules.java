package com.example.ylysh.service;

import com.example.ylysh.catalog.DrugCatalog;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 剂量合理性规则引擎（纯函数，不查库、不调模型）。
 * <p>
 * 判断依据只有四类，都是药师复核过的说明书级常识：
 * 过敏史冲突、肾功能（eGFR）、肝功能（Child-Pugh / ALT）、日剂量上限。
 * 另外补两条工程规则：老年慎用提示、同一成分重复用药。
 * <p>
 * <b>边界</b>：输出是「提示」不是「处方建议」。任何 block 级结论都只拦「明显的冲突」
 * （如过敏史里明确写了这个药），其余一律 warn，并固定附带"请遵医嘱"的声明。
 * 临床档案缺失时返回 unknown，绝不因为查不到就当正常。
 */
public final class DoseRules {

    public static final String BLOCK = "block";
    public static final String WARN = "warn";
    public static final String INFO = "info";
    public static final String OK = "ok";
    public static final String UNKNOWN = "unknown";

    /** 与 DrugMaster 对应的一层视图；表里没有时由 DrugCatalog 兜底填充 */
    public record DrugInfo(String name, String ingredient, String criticality, String standardDose,
                           BigDecimal maxDailyDose, String doseUnit, String mealAdvice,
                           String renalNote, String hepaticNote, String elderlyNote, String source) {
    }

    /**
     * 判断所需的临床信息。年龄来自 elder 表，其余来自 elder_clinical。
     */
    public record Clinical(Integer age, BigDecimal weightKg, BigDecimal egfr, BigDecimal alt,
                           String childPugh, String allergies) {

        /**
         * 是否缺少「判断真正要用到的」信息。
         * 体重不参与当前规则，所以只录了体重仍算信息不足——不能因为有一条数据就说校验过了。
         */
        public boolean empty() {
            // 年龄来自 elder 表，每位老人都有，不能作为"档案已录入"的证据
            return egfr == null && alt == null && blank(childPugh) && blank(allergies);
        }
    }

    public record Finding(String level, String item, String message, String basis) {
    }

    public record Verdict(String level, List<Finding> findings, String summary, boolean profileMissing) {
    }

    private static final Pattern DOSE_PATTERN = Pattern.compile(
            "([0-9]+(?:\\.[0-9]+)?)\\s*(mg|毫克|g|克|ug|μg|微克|ml|毫升|u|iu|单位|片|粒|袋|支)",
            Pattern.CASE_INSENSITIVE);

    private DoseRules() {
    }

    /**
     * 执行校验。
     *
     * @param drug             药品信息（表或词典）
     * @param clinical         临床档案，允许为空字段
     * @param dosage           单次剂量文本，如 "5mg" "0.5g" "1片"
     * @param dosesPerDay      每日次数，用于换算日剂量
     * @param currentMedicines 该老人当前在用的其他药名，用于重复成分检测
     */
    public static Verdict check(DrugInfo drug, Clinical clinical, String dosage,
                                int dosesPerDay, List<String> currentMedicines) {
        List<Finding> findings = new ArrayList<>();
        Clinical safe = clinical == null
                ? new Clinical(null, null, null, null, null, null) : clinical;
        boolean profileMissing = safe.empty();

        if (drug == null) {
            findings.add(new Finding(UNKNOWN, "药品识别", "未识别出药品，无法校验剂量", "药品主数据"));
            return new Verdict(UNKNOWN, findings, "未识别出药品「" + dosage + "」，无法判断剂量的适宜性。", true);
        }

        if (profileMissing) {
            findings.add(new Finding(UNKNOWN, "临床档案",
                    "未录入体重、eGFR、肝功能与过敏史，只能做通用提示", "elder_clinical 缺失"));
        } else {
            checkAllergy(drug, safe, findings);
            checkRenal(drug, safe, findings);
            checkHepatic(drug, safe, findings);
            checkElderly(drug, safe, findings);
        }
        checkDose(drug, dosage, dosesPerDay, findings);
        checkDuplicate(drug, currentMedicines, findings);
        if (DrugCatalog.L1.equals(drug.criticality())) {
            findings.add(new Finding(INFO, "关键性",
                    "该药属于 L1 关键药物，漏服与错服后果较重，提醒阈值已自动收紧", "DrugCatalog 分级"));
        }

        String level = aggregate(findings);
        return new Verdict(level, findings,
                summary(drug, dosage, dosesPerDay, findings, level, profileMissing), profileMissing);
    }

    /** 汇总等级：block > warn > unknown（信息不足）> ok */
    private static String aggregate(List<Finding> findings) {
        boolean warn = false;
        boolean info = false;
        boolean unknown = false;
        for (Finding finding : findings) {
            if (BLOCK.equals(finding.level())) {
                return BLOCK;
            }
            if (WARN.equals(finding.level())) {
                warn = true;
            }
            if (INFO.equals(finding.level())) {
                info = true;
            }
            if (UNKNOWN.equals(finding.level())) {
                unknown = true;
            }
        }
        if (warn) {
            return WARN;
        }
        // 档案缺失时即使剂量在范围内，也不能给"未发现冲突"的结论——那等于用缺数据假装校验过了
        if (unknown) {
            return UNKNOWN;
        }
        return info ? OK : UNKNOWN;
    }

    private static void checkAllergy(DrugInfo drug, Clinical clinical, List<Finding> findings) {
        String allergies = clinical.allergies();
        if (blank(allergies)) {
            findings.add(new Finding(INFO, "过敏史", "未录入过敏史，未做过敏冲突校验", "elder_clinical"));
            return;
        }
        for (String token : allergies.split("[,，、;；/\\s]+")) {
            String allergy = DrugCatalog.normalize(token);
            if (allergy.length() < 2 || DrugCatalog.normalize(drug.name()).isEmpty()) {
                continue;
            }
            String drugName = DrugCatalog.normalize(drug.name());
            String ingredient = DrugCatalog.normalize(drug.ingredient());
            if (allergy.contains(drugName) || drugName.contains(allergy)
                    || (!ingredient.isEmpty() && (allergy.contains(ingredient) || ingredient.contains(allergy)))) {
                findings.add(new Finding(BLOCK, "过敏史",
                        "过敏史中记录「" + token + "」，与本次用药同成分，应停止使用并联系医生",
                        "elder_clinical.allergies"));
                return;
            }
        }
        findings.add(new Finding(INFO, "过敏史", "过敏史未命中该药成分", "elder_clinical.allergies"));
    }

    private static void checkRenal(DrugInfo drug, Clinical clinical, List<Finding> findings) {
        BigDecimal egfr = clinical.egfr();
        if (egfr == null) {
            findings.add(new Finding(INFO, "肾功能", "未录入 eGFR，未做肾功能剂量校验", "elder_clinical.egfr"));
            return;
        }
        String note = blank(drug.renalNote()) ? "该药说明书中未见明确肾功能调整要求" : drug.renalNote();
        double value = egfr.doubleValue();
        if (value < 30) {
            findings.add(new Finding(WARN, "肾功能",
                    "eGFR " + trim(egfr) + " 属重度肾功能不全，" + note, "elder_clinical.egfr"));
        } else if (value < 60) {
            findings.add(new Finding(WARN, "肾功能",
                    "eGFR " + trim(egfr) + " 属中度肾功能不全，需核对剂量：" + note, "elder_clinical.egfr"));
        } else {
            findings.add(new Finding(INFO, "肾功能",
                    "eGFR " + trim(egfr) + "，肾功能无需调整剂量", "elder_clinical.egfr"));
        }
    }

    private static void checkHepatic(DrugInfo drug, Clinical clinical, List<Finding> findings) {
        String note = blank(drug.hepaticNote()) ? "该药说明书中未见明确肝功能调整要求" : drug.hepaticNote();
        boolean abnormal = false;
        String childPugh = clinical.childPugh();
        if (!blank(childPugh) && !"A".equalsIgnoreCase(childPugh.trim())) {
            abnormal = true;
            findings.add(new Finding(WARN, "肝功能",
                    "Child-Pugh " + childPugh.trim().toUpperCase(Locale.ROOT) + " 级，需评估减量：" + note,
                    "elder_clinical.child_pugh"));
        }
        BigDecimal alt = clinical.alt();
        if (alt != null && alt.doubleValue() >= 120) {
            abnormal = true;
            findings.add(new Finding(WARN, "肝功能",
                    "ALT " + trim(alt) + " U/L 超过正常上限 3 倍，需先查明原因：" + note,
                    "elder_clinical.alt"));
        }
        if (!abnormal) {
            findings.add(new Finding(INFO, "肝功能", "肝功能未见明显异常记录", "elder_clinical"));
        }
    }

    private static void checkElderly(DrugInfo drug, Clinical clinical, List<Finding> findings) {
        Integer age = clinical.age();
        if (age == null) {
            return;
        }
        if (age >= 75 && !blank(drug.elderlyNote())) {
            findings.add(new Finding(WARN, "老年用药",
                    age + " 岁，" + drug.elderlyNote(), "药品主数据 elderly_note"));
        }
    }

    private static void checkDose(DrugInfo drug, String dosage, int dosesPerDay, List<Finding> findings) {
        if (blank(dosage)) {
            findings.add(new Finding(INFO, "剂量", "未填写单次剂量，未做剂量上限校验", "用药计划"));
            return;
        }
        ParsedDose parsed = parse(dosage);
        if (parsed == null) {
            findings.add(new Finding(INFO, "剂量", "剂量「" + dosage + "」无法换算为数值，未做上限校验", "用药计划"));
            return;
        }
        BigDecimal max = drug.maxDailyDose();
        if (max == null || blank(drug.doseUnit())) {
            findings.add(new Finding(INFO, "剂量",
                    "单次 " + parsed.raw() + "，该药未配置日剂量上限，未做上限校验", "药品主数据"));
            return;
        }
        BigDecimal single = toBase(parsed.value(), parsed.unit());
        BigDecimal maxBase = toBase(max, drug.doseUnit());
        if (single == null || maxBase == null) {
            findings.add(new Finding(INFO, "剂量",
                    "单位（" + parsed.unit() + " / " + drug.doseUnit() + "）不可直接换算，未做上限校验", "药品主数据"));
            return;
        }
        int times = Math.max(dosesPerDay, 1);
        BigDecimal daily = single.multiply(BigDecimal.valueOf(times));
        if (daily.compareTo(maxBase.multiply(new BigDecimal("1.2"))) > 0) {
            findings.add(new Finding(BLOCK, "剂量",
                    "按每日 " + times + " 次计算，日剂量 " + trim(daily) + drug.doseUnit()
                            + " 已明显超过上限 " + trim(max) + drug.doseUnit() + "，请与医生核对",
                    "药品主数据 max_daily_dose"));
        } else if (daily.compareTo(maxBase) > 0) {
            findings.add(new Finding(WARN, "剂量",
                    "按每日 " + times + " 次计算，日剂量 " + trim(daily) + drug.doseUnit()
                            + " 超过常用上限 " + trim(max) + drug.doseUnit() + "，需确认是否为医嘱加量",
                    "药品主数据 max_daily_dose"));
        } else {
            findings.add(new Finding(INFO, "剂量",
                    "日剂量 " + trim(daily) + drug.doseUnit() + "，在说明书常用范围内", "药品主数据 max_daily_dose"));
        }
    }

    private static void checkDuplicate(DrugInfo drug, List<String> currentMedicines, List<Finding> findings) {
        if (currentMedicines == null || currentMedicines.isEmpty() || blank(drug.ingredient())) {
            return;
        }
        String target = DrugCatalog.normalize(drug.name());
        for (String other : currentMedicines) {
            String otherName = DrugCatalog.normalize(other);
            if (blank(other) || otherName.isEmpty()
                    // 同一个药的不同写法（华法林 / 华法林钠片）不算重复用药，那是同一条医嘱
                    || otherName.contains(target) || target.contains(otherName)) {
                continue;
            }
            if (DrugCatalog.sameIngredient(other, drug.ingredient())) {
                findings.add(new Finding(WARN, "重复用药",
                        "当前在用的「" + other + "」与本品同成分（" + drug.ingredient() + "），存在重复用药风险",
                        "用药计划 + 药品主数据"));
                return;
            }
        }
    }

    private static String summary(DrugInfo drug, String dosage, int dosesPerDay,
                                  List<Finding> findings, String level, boolean profileMissing) {
        StringBuilder text = new StringBuilder();
        text.append("《").append(drug.name()).append("》");
        if (!blank(dosage)) {
            text.append(dosage).append("/次");
        }
        if (dosesPerDay > 1) {
            text.append("、每日 ").append(dosesPerDay).append(" 次");
        }
        text.append("：");

        List<String> important = new ArrayList<>();
        for (Finding finding : findings) {
            if (BLOCK.equals(finding.level()) || WARN.equals(finding.level())) {
                important.add(finding.message());
            }
        }
        if (important.isEmpty() && profileMissing) {
            text.append("未录入临床档案，临床信息不足，只能给出通用提示");
        } else if (important.isEmpty()) {
            text.append("未发现明确冲突");
            findings.stream()
                    .filter(finding -> INFO.equals(finding.level()))
                    .findFirst()
                    .ifPresent(finding -> text.append("；").append(finding.message()));
        } else {
            text.append(String.join("；", important));
        }

        if (BLOCK.equals(level)) {
            text.append("。建议暂不服用，先与医生或药师确认");
        } else if (WARN.equals(level)) {
            text.append("。建议与医生或药师确认后再服用");
        }
        text.append("（提示仅供参考，不替代医嘱）");
        return text.toString();
    }

    // ---------------- 剂量解析 ----------------

    private record ParsedDose(BigDecimal value, String unit, String raw) {
    }

    private static ParsedDose parse(String dosage) {
        Matcher matcher = DOSE_PATTERN.matcher(dosage.trim());
        if (!matcher.find()) {
            return null;
        }
        try {
            BigDecimal value = new BigDecimal(matcher.group(1));
            return new ParsedDose(value, normalizeUnit(matcher.group(2)), matcher.group().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String normalizeUnit(String unit) {
        String lower = unit.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "毫克" -> "mg";
            case "克" -> "g";
            case "μg", "微克" -> "ug";
            case "毫升" -> "ml";
            case "iu", "单位" -> "u";
            default -> lower;
        };
    }

    /** 换算到基准单位：质量类统一 mg，其余保持原值（不可跨维度比较返回 null） */
    private static BigDecimal toBase(BigDecimal value, String unit) {
        if (value == null || unit == null) {
            return null;
        }
        return switch (normalizeUnit(unit)) {
            case "mg" -> value;
            case "g" -> value.multiply(BigDecimal.valueOf(1000));
            case "ug" -> value.divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
            default -> null;
        };
    }

    private static String trim(BigDecimal value) {
        if (value == null) {
            return "-";
        }
        return value.stripTrailingZeros().toPlainString();
    }

    private static boolean blank(String text) {
        return text == null || text.isBlank();
    }
}
