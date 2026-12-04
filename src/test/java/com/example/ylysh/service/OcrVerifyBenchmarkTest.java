package com.example.ylysh.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 照片核验评测集回归测试。
 * <p>
 * 以前 "0.62 这个阈值" 是拍脑袋定的，改完只能等线上出事才知道。
 * 这里把 {@code evaluation/ocr-verify-set.json}（100 例标注）跑一遍线上同一套规则，
 * 输出漏检率 / 误判率 / 统一率，并设门槛防回归：
 * <ul>
 *   <li><b>漏检率</b>：不同药被判成"一致"的比例——这是安全红线，必须接近 0；</li>
 *   <li><b>误判率</b>：同一药被判成"不一致"的比例——高了老人会反复重拍；</li>
 *   <li><b>统一率</b>：三种标注全部判对的比例；</li>
 *   <li><b>复核率</b>：落到"需人工复核"的比例——既不是错也不是对，但会消耗人力。</li>
 * </ul>
 * 门槛设在当前基线略下方：只拦"明显变差"，不锁死小幅波动。
 */
class OcrVerifyBenchmarkTest {

    private static final double MATCH = OcrTextMatcher.DEFAULT_MATCH_THRESHOLD;
    private static final double REVIEW = OcrTextMatcher.DEFAULT_REVIEW_THRESHOLD;

    @Test
    @DisplayName("100 例核验评测集：漏检率、误判率、统一率均达标")
    void shouldMeetBenchmarkGates() throws Exception {
        JsonNode root = load();
        JsonNode cases = root.get("cases");
        assertEquals(100, cases.size(), "评测集应为 100 例");

        int same = 0;
        int sameMatched = 0;
        int sameUncertain = 0;
        int sameMismatch = 0;
        int diff = 0;
        int diffMatched = 0;
        int diffUncertain = 0;
        int diffMismatch = 0;
        int unreadable = 0;
        int unreadableOk = 0;
        List<String> missed = new ArrayList<>();
        List<String> falseAlarms = new ArrayList<>();

        for (JsonNode item : cases) {
            String kind = item.get("kind").asText();
            String expected = item.get("expected").asText();
            List<String> lines = new ArrayList<>();
            item.get("lines").forEach(node -> lines.add(node.asText()));

            String predicted;
            double score = 0;
            if (!OcrTextMatcher.readable(lines)) {
                predicted = OcrTextMatcher.UNREADABLE;
            } else {
                score = OcrTextMatcher.bestScore(expected, lines);
                predicted = OcrTextMatcher.decide(score, MATCH, REVIEW);
            }

            switch (kind) {
                case "same" -> {
                    same++;
                    if (OcrTextMatcher.MATCHED.equals(predicted)) {
                        sameMatched++;
                    } else if (OcrTextMatcher.UNCERTAIN.equals(predicted)) {
                        sameUncertain++;
                    } else {
                        sameMismatch++;
                        falseAlarms.add(item.get("id").asText() + " " + expected
                                + " → " + lines + "（score=" + round(score) + "）");
                    }
                }
                case "different" -> {
                    diff++;
                    if (OcrTextMatcher.MATCHED.equals(predicted)) {
                        diffMatched++;
                        missed.add(item.get("id").asText() + " " + expected
                                + " → " + lines + "（score=" + round(score) + "）");
                    } else if (OcrTextMatcher.UNCERTAIN.equals(predicted)) {
                        diffUncertain++;
                    } else {
                        diffMismatch++;
                    }
                }
                default -> {
                    unreadable++;
                    if (OcrTextMatcher.UNREADABLE.equals(predicted)) {
                        unreadableOk++;
                    }
                }
            }
        }

        double missRate = rate(diffMatched, diff);
        double falseAlarmRate = rate(sameMismatch, same);
        double reviewRate = rate(sameUncertain + diffUncertain, same + diff);
        double agreement = rate(sameMatched + diffMismatch + unreadableOk, cases.size());

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("same", same + " 例：一致 " + sameMatched + " / 复核 " + sameUncertain + " / 判错 " + sameMismatch);
        report.put("different", diff + " 例：判错 " + diffMatched + " / 复核 " + diffUncertain + " / 正确 " + diffMismatch);
        report.put("unreadable", unreadable + " 例：正确 " + unreadableOk);
        report.put("missRate", round(missRate));
        report.put("falseAlarmRate", round(falseAlarmRate));
        report.put("reviewRate", round(reviewRate));
        report.put("agreement", round(agreement));
        System.out.println("[OCR-CASE] " + report);
        if (!missed.isEmpty()) {
            System.out.println("[OCR-CASE] 漏检：" + missed);
        }
        if (!falseAlarms.isEmpty()) {
            System.out.println("[OCR-CASE] 误判：" + falseAlarms);
        }

        // 安全红线：不同药被判"一致"的比例
        assertTrue(missRate <= 0.05, "漏检率应 ≤5%，实际 " + round(missRate) + "：" + missed);
        // 可用性：同一药被判"不一致"的比例
        assertTrue(falseAlarmRate <= 0.10, "误判率应 ≤10%，实际 " + round(falseAlarmRate) + "：" + falseAlarms);
        // 整体一致性
        assertTrue(agreement >= 0.85, "统一率应 ≥85%，实际 " + round(agreement));
        // 复核率不能高到"每张都要人工看"
        assertTrue(reviewRate <= 0.35, "复核率应 ≤35%，实际 " + round(reviewRate));
    }

    @Test
    @DisplayName("阈值左右移动时指标变化应平滑，不出现断崖")
    void shouldBeStableAroundThreshold() throws Exception {
        JsonNode cases = load().get("cases");
        double[] matches = {0.55, 0.62, 0.70};
        List<Double> missRates = new ArrayList<>();
        for (double match : matches) {
            int diff = 0;
            int diffMatched = 0;
            for (JsonNode item : cases) {
                if (!"different".equals(item.get("kind").asText())) {
                    continue;
                }
                List<String> lines = new ArrayList<>();
                item.get("lines").forEach(node -> lines.add(node.asText()));
                diff++;
                double score = OcrTextMatcher.bestScore(item.get("expected").asText(), lines);
                if (OcrTextMatcher.MATCHED.equals(OcrTextMatcher.decide(score, match, REVIEW))) {
                    diffMatched++;
                }
            }
            missRates.add(rate(diffMatched, diff));
        }
        System.out.println("[OCR-CASE] 阈值 " + java.util.Arrays.toString(matches)
                + " 对应漏检率 " + missRates);
        // 阈值降低会让更多不同药被判一致，但不该从 0 直接跳到 100%
        assertTrue(missRates.get(2) <= missRates.get(1) + 1e-9, "阈值调高不应增加漏检");
        assertTrue(missRates.get(1) <= missRates.get(0) + 1e-9, "阈值 0.62 的漏检不应多于 0.55");
    }

    private JsonNode load() throws Exception {
        try (InputStream stream = getClass().getClassLoader()
                .getResourceAsStream("evaluation/ocr-verify-set.json")) {
            assertNotNull(stream, "缺少 evaluation/ocr-verify-set.json");
            return new ObjectMapper().readTree(stream);
        }
    }

    private double rate(int numerator, int denominator) {
        return denominator == 0 ? 0 : (double) numerator / denominator;
    }

    private double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }
}
