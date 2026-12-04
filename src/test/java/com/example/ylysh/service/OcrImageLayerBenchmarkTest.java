package com.example.ylysh.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 照片核验 · 图像层评测（第二步：OCR 文字 -> 判定指标）。
 * <p>
 * 输入是 {@code scripts/ocr-benchmark/image-layer.py} 产出的
 * {@code image-ocr-results.json}（真实照片经 OCR 后的文字）。
 * 判定逻辑直接复用 {@link OcrTextMatcher}，与线上核验、文本层回归完全同一套阈值。
 * <p>
 * <b>没有真实照片时这个测试会跳过，而不是造数据。</b>图像层引入的是 OCR 引擎误差，
 * 用合成图去证明识别率属于自证；缺数据就明确说缺，指标宁缺勿假。
 */
class OcrImageLayerBenchmarkTest {

    private static final Path RESULT_FILE = Paths.get("scripts/ocr-benchmark/image-ocr-results.json");

    /** 与文本层同一组门槛 */
    private static final double MAX_MISS_RATE = 0.05;
    private static final double MAX_FALSE_ALARM_RATE = 0.10;
    private static final double MIN_AGREEMENT = 0.85;
    private static final double MAX_REVIEW_RATE = 0.35;

    @Test
    @DisplayName("图像层评测：有真实照片才跑，缺照片时明确跳过")
    void shouldEvaluateOnlyWhenRealPhotosAvailable() {
        Assumptions.assumeTrue(Files.isRegularFile(RESULT_FILE),
                "未采集真实照片：先按 photo-manifest.csv 拍照并运行 "
                        + "python scripts/ocr-benchmark/image-layer.py");
        try {
            JsonNode root = new ObjectMapper().readTree(Files.readAllBytes(RESULT_FILE));
            int same = 0;
            int different = 0;
            int miss = 0;
            int falseAlarm = 0;
            int correct = 0;
            int review = 0;
            List<String> problems = new ArrayList<>();

            for (JsonNode node : root) {
                String expected = node.path("expectedDrug").asText("");
                String truth = node.path("truth").asText("");
                List<String> lines = new ArrayList<>();
                node.path("ocrLines").forEach(item -> lines.add(item.asText()));
                if (expected.isBlank() || truth.isBlank()) {
                    continue;
                }
                double score = OcrTextMatcher.bestScore(expected, lines);
                String verdict = OcrTextMatcher.decide(score,
                        OcrTextMatcher.DEFAULT_MATCH_THRESHOLD, OcrTextMatcher.DEFAULT_REVIEW_THRESHOLD);
                boolean readable = OcrTextMatcher.readable(lines);

                if ("same".equals(truth)) {
                    same++;
                    if (OcrTextMatcher.MISMATCH.equals(verdict)) {
                        falseAlarm++;
                        problems.add(node.path("caseId").asText() + " 同药被判不一致（score="
                                + Math.round(score * 100) / 100.0 + "）");
                    } else if (OcrTextMatcher.UNCERTAIN.equals(verdict)) {
                        review++;
                    } else {
                        correct++;
                    }
                } else if ("different".equals(truth)) {
                    different++;
                    if (OcrTextMatcher.MATCHED.equals(verdict)) {
                        miss++;
                        problems.add(node.path("caseId").asText() + " 不同药被判一致（score="
                                + Math.round(score * 100) / 100.0 + "）");
                    } else if (OcrTextMatcher.UNCERTAIN.equals(verdict)) {
                        review++;
                    } else {
                        correct++;
                    }
                } else if ("unreadable".equals(truth) && !readable) {
                    correct++;
                }
            }

            int total = same + different;
            Assumptions.assumeTrue(total > 0, "结果文件里没有可判定的样本");

            double missRate = different == 0 ? 0 : miss * 1.0 / different;
            double falseAlarmRate = same == 0 ? 0 : falseAlarm * 1.0 / same;
            double agreement = correct * 1.0 / total;
            double reviewRate = review * 1.0 / total;
            System.out.println("[OCR-IMAGE] same=" + same + " different=" + different
                    + " missRate=" + round(missRate) + " falseAlarmRate=" + round(falseAlarmRate)
                    + " agreement=" + round(agreement) + " reviewRate=" + round(reviewRate)
                    + (problems.isEmpty() ? "" : " problems=" + problems));

            assertTrue(missRate <= MAX_MISS_RATE, "不同药判一致的比例应 ≤5%，实际 " + round(missRate));
            assertTrue(falseAlarmRate <= MAX_FALSE_ALARM_RATE, "同药判不一致的比例应 ≤10%，实际 " + round(falseAlarmRate));
            assertTrue(agreement >= MIN_AGREEMENT, "整体判对率应 ≥85%，实际 " + round(agreement));
            assertTrue(reviewRate <= MAX_REVIEW_RATE, "复核率应 ≤35%，实际 " + round(reviewRate));
            assertEquals(0, miss, "不同药不能被判成一致：" + problems);
        } catch (Exception e) {
            throw new IllegalStateException("图像层结果文件解析失败：" + e.getMessage(), e);
        }
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }
}
