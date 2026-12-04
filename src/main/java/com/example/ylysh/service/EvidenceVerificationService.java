package com.example.ylysh.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    /** 剂量描述，如 1片、2粒、10ml、0.5g */
    private static final Pattern DOSE_PATTERN = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(片|粒|袋|支|丸|毫升|ml|毫克|mg|克|g)", Pattern.CASE_INSENSITIVE);

    /** 匹配阈值：>=match 判为一致，>=review 判为需复核，其余判为不一致（可在 care.photo.* 配置） */
    private static final double DEFAULT_MATCH_THRESHOLD = OcrTextMatcher.DEFAULT_MATCH_THRESHOLD;
    private static final double DEFAULT_REVIEW_THRESHOLD = OcrTextMatcher.DEFAULT_REVIEW_THRESHOLD;

    private final HuaweiOcrService ocrService;
    private final com.example.ylysh.config.CareThresholds thresholds;

    private double matchThreshold() {
        return thresholds == null || thresholds.getPhotoMatchThreshold() <= 0
                ? DEFAULT_MATCH_THRESHOLD : thresholds.getPhotoMatchThreshold();
    }

    private double reviewThreshold() {
        return thresholds == null || thresholds.getPhotoReviewThreshold() <= 0
                ? DEFAULT_REVIEW_THRESHOLD : thresholds.getPhotoReviewThreshold();
    }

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

        // 图像质量前置：拍糊/过暗/过小直接说清楚怎么重拍，不必白跑一次云端 OCR
        ImageQuality.Report quality = ImageQuality.analyze(imageBytes);
        Map<String, Object> qualityMap = new LinkedHashMap<>();
        qualityMap.put("verdict", quality.verdict());
        qualityMap.put("width", quality.width());
        qualityMap.put("height", quality.height());
        qualityMap.put("brightness", quality.brightness());
        qualityMap.put("sharpness", quality.sharpness());
        qualityMap.put("text", quality.text());
        result.put("imageQuality", qualityMap);
        if (!quality.ok()) {
            result.put("status", "unreadable");
            result.put("statusText", "照片质量不足");
            result.put("confidence", 0);
            result.put("recognizedMedicine", "");
            result.put("recognizedText", "");
            result.put("doseCheck", "未执行剂量比对");
            result.put("detail", quality.text() + "。" + quality.suggestion()
                    + "（未调用云端识别，避免对同一张照片反复识别）");
            result.put("latencyMs", System.currentTimeMillis() - start);
            return result;
        }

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

        if (lines.isEmpty() || !OcrTextMatcher.readable(lines)) {
            result.put("status", "unreadable");
            result.put("statusText", "未能识别");
            result.put("confidence", 0);
            result.put("recognizedMedicine", "");
            result.put("doseCheck", "未执行剂量比对");
            result.put("detail", "照片中未识别到清晰药名，请靠近药盒重拍，或由家属复核照片。");
            result.put("latencyMs", System.currentTimeMillis() - start);
            return result;
        }

        // 比对规则集中在 OcrTextMatcher，离线评测集与线上核验走同一套
        String bestLine = OcrTextMatcher.bestLine(expected, lines);
        double bestScore = OcrTextMatcher.bestScore(expected, lines);

        String doseCheck = checkDosage(recognizedText, expectedDosage);
        result.put("recognizedMedicine", truncate(bestLine, 40));
        result.put("doseCheck", doseCheck);

        String status;
        int confidence;
        String detail;
        String verdict = OcrTextMatcher.decide(bestScore, matchThreshold(), reviewThreshold());
        if (OcrTextMatcher.MATCHED.equals(verdict)) {
            status = OcrTextMatcher.MATCHED;
            confidence = Math.min(99, (int) Math.round(88 + bestScore * 11));
            detail = "识别到「" + brief(bestLine) + "」，与计划「" + expected + "」一致；" + doseCheck;
        } else if (OcrTextMatcher.UNCERTAIN.equals(verdict)) {
            status = OcrTextMatcher.UNCERTAIN;
            confidence = (int) Math.round(45 + bestScore * 30);
            detail = "识别到「" + brief(bestLine) + "」，与计划「" + expected
                    + "」仅部分匹配，建议家属复核照片后再确认。";
        } else {
            status = OcrTextMatcher.MISMATCH;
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
                .filter(line -> OcrTextMatcher.hanCount(line) >= 2)
                .max((left, right) -> Integer.compare(left.length(), right.length()))
                .map(line -> truncate(line, 40))
                .orElse("");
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
