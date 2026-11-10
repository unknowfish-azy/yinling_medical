package com.example.ylysh.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 服药照片核验：用华为云 OCR 识别药盒/药板文字，与用药计划做比对。
 * <p>
 * 证据链从"吃没吃"升级为"吃对没有"：
 * 识别药名与计划药名做字符级相似度匹配，同时比对剂量数值；
 * OCR 不可用时返回 degraded，照片仍会留存，不阻断老人确认流程。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvidenceVerificationService {

    /** 常见剂型后缀，用于提取药名主干 */
    private static final Pattern FORM_SUFFIX = Pattern.compile(
            "(片剂|分散片|缓释片|控释片|咀嚼片|泡腾片|含片|胶囊|颗粒|口服液|糖浆|软膏|乳膏|凝胶|"
                    + "喷雾剂|气雾剂|滴眼液|滴耳液|滴鼻液|注射液|粉针剂|粉针|栓|散剂|贴剂|贴膏|"
                    + "膜剂|洗剂|酊剂|混悬液|干混悬剂|滴剂|合剂|溶液|胶浆|茶剂|片|丸|散|锭)+$");

    /** 剂量描述，如 1片、2粒、10ml、0.5g */
    private static final Pattern DOSE_PATTERN = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(片|粒|袋|支|丸|毫升|ml|毫克|mg|克|g)", Pattern.CASE_INSENSITIVE);

    private static final Pattern HAN_PATTERN = Pattern.compile("[\\u4e00-\\u9fa5]");

    /** 匹配阈值：>=0.62 判为一致，>=0.38 判为需复核，其余判为不一致 */
    private static final double MATCH_THRESHOLD = 0.62;
    private static final double REVIEW_THRESHOLD = 0.38;

    private final HuaweiOcrService ocrService;

    /**
     * 核验一张服药照片。
     *
     * @param imageBytes       照片内容
     * @param expectedMedicine 计划中的药品名称（可为空，为空时只做文字识别）
     * @param expectedDosage   计划中的剂量描述（可为空）
     */
    public Map<String, Object> verify(byte[] imageBytes, String expectedMedicine, String expectedDosage) {
        long start = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        String expected = safe(expectedMedicine);
        result.put("expectedMedicine", expected);
        result.put("expectedDosage", safe(expectedDosage));

        List<String> lines;
        try {
            lines = ocrService.recognizeLines(imageBytes);
        } catch (Exception e) {
            log.warn("照片核验 OCR 调用失败，降级为人工复核：{}", e.getMessage());
            result.put("status", "degraded");
            result.put("statusText", "云端不可用");
            result.put("confidence", 0);
            result.put("recognizedMedicine", "");
            result.put("recognizedText", "");
            result.put("doseCheck", "未执行剂量比对");
            result.put("detail", "云端 OCR 暂不可用（" + brief(e.getMessage()) + "），照片已留存，建议家属人工复核。");
            result.put("latencyMs", System.currentTimeMillis() - start);
            return result;
        }

        String recognizedText = String.join(" ", lines);
        result.put("recognizedText", truncate(recognizedText, 300));

        if (expected.isEmpty()) {
            result.put("status", "unverified");
            result.put("statusText", "未关联计划");
            result.put("confidence", 0);
            result.put("recognizedMedicine", pickDisplayLine(lines));
            result.put("doseCheck", "未执行剂量比对");
            result.put("detail", "该记录未关联用药计划，仅完成文字识别，未做药品一致性比对。");
            result.put("latencyMs", System.currentTimeMillis() - start);
            return result;
        }

        if (lines.isEmpty() || countHan(recognizedText) < 2) {
            result.put("status", "unreadable");
            result.put("statusText", "未能识别");
            result.put("confidence", 0);
            result.put("recognizedMedicine", "");
            result.put("doseCheck", "未执行剂量比对");
            result.put("detail", "照片中未识别到清晰药名，请靠近药盒重拍，或由家属复核照片。");
            result.put("latencyMs", System.currentTimeMillis() - start);
            return result;
        }

        String core = core(expected);
        String bestLine = "";
        double bestScore = 0;
        for (String line : lines) {
            if (countHan(line) < 2) {
                continue;
            }
            double score = similarity(core, line);
            if (score > bestScore) {
                bestScore = score;
                bestLine = line;
            }
        }

        String doseCheck = checkDosage(recognizedText, expectedDosage);
        result.put("recognizedMedicine", truncate(bestLine, 40));
        result.put("doseCheck", doseCheck);

        String status;
        int confidence;
        String detail;
        if (bestScore >= MATCH_THRESHOLD) {
            status = "matched";
            confidence = Math.min(99, (int) Math.round(88 + bestScore * 11));
            detail = "识别到「" + brief(bestLine) + "」，与计划「" + expected + "」一致；" + doseCheck;
        } else if (bestScore >= REVIEW_THRESHOLD) {
            status = "uncertain";
            confidence = (int) Math.round(45 + bestScore * 30);
            detail = "识别到「" + brief(bestLine) + "」，与计划「" + expected
                    + "」仅部分匹配，建议家属复核照片后再确认。";
        } else {
            status = "mismatch";
            confidence = Math.min(95, (int) Math.round(62 + (1 - bestScore) * 30));
            detail = bestLine.isBlank()
                    ? "照片中未识别到与计划「" + expected + "」相符的文字，请核对是否吃错药或重拍。"
                    : "识别到「" + brief(bestLine) + "」，与计划「" + expected + "」不一致，请核对是否吃错药。";
        }

        result.put("status", status);
        result.put("statusText", statusText(status));
        result.put("confidence", confidence);
        result.put("detail", detail);
        result.put("latencyMs", System.currentTimeMillis() - start);
        log.info("照片核验完成：expected={}，recognized={}，score={}，status={}",
                expected, bestLine, round(bestScore), status);
        return result;
    }

    public static String statusText(String status) {
        return switch (String.valueOf(status)) {
            case "matched" -> "已核对一致";
            case "mismatch" -> "疑似不一致";
            case "uncertain" -> "需人工复核";
            case "unreadable" -> "未能识别";
            case "degraded" -> "云端不可用";
            default -> "未关联计划";
        };
    }

    /** 提取药名主干：去掉剂型后缀，便于"阿司匹林肠溶片"与"阿司匹林"互相匹配 */
    private String core(String medicine) {
        String normalized = normalize(medicine);
        String core = FORM_SUFFIX.matcher(normalized).replaceAll("");
        if (core.length() < 2) {
            return normalized;
        }
        return core;
    }

    private double similarity(String core, String line) {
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

    private Set<String> bigrams(String text) {
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i < text.length() - 1; i++) {
            grams.add(text.substring(i, i + 2));
        }
        return grams;
    }

    /** Dice 系数：2×交集 / (集合大小之和) */
    private double dice(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        long overlap = left.stream().filter(right::contains).count();
        return 2.0 * overlap / (left.size() + right.size());
    }

    /**
     * 剂量比对：只比对同单位数值；计划剂量无数字或照片未识别到剂量时给出明确说明。
     */
    private String checkDosage(String recognizedText, String expectedDosage) {
        Matcher expectedMatcher = DOSE_PATTERN.matcher(safe(expectedDosage));
        if (!expectedMatcher.find()) {
            return "计划剂量未包含可比对数值，未做剂量比对";
        }
        String expectedNumber = expectedMatcher.group(1);
        String unit = expectedMatcher.group(2);
        List<String> numbers = new ArrayList<>();
        Matcher found = DOSE_PATTERN.matcher(recognizedText);
        while (found.find()) {
            if (found.group(2).equalsIgnoreCase(unit)) {
                numbers.add(found.group(1));
            }
        }
        if (numbers.isEmpty()) {
            return "照片中未识别到剂量信息";
        }
        if (numbers.contains(expectedNumber)) {
            return "剂量核对：识别到 " + expectedNumber + unit + "，与计划一致";
        }
        return "剂量核对：照片中识别到 " + numbers.get(0) + unit + "，计划为 "
                + expectedNumber + unit + "，请核对";
    }

    private String pickDisplayLine(List<String> lines) {
        return lines.stream()
                .filter(line -> countHan(line) >= 2)
                .max((left, right) -> Integer.compare(left.length(), right.length()))
                .map(line -> truncate(line, 40))
                .orElse("");
    }

    private int countHan(String text) {
        int count = 0;
        Matcher matcher = HAN_PATTERN.matcher(safe(text));
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private String normalize(String text) {
        return safe(text)
                .replaceAll("[\\s\\p{Punct}，。；：、（）【】《》·]", "")
                .toUpperCase();
    }

    private String safe(String text) {
        return text == null ? "" : text.trim();
    }

    private String brief(String text) {
        return truncate(safe(text), 30);
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
