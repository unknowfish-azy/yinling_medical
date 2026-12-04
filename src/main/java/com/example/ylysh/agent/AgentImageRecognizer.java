package com.example.ylysh.agent;

import com.example.ylysh.service.HuaweiOcrService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对话内图片识别：药盒拍照取药名、检查报告拍照取指标。
 * <p>
 * 云端 OCR 未配置或识别失败时不做硬失败，返回 {@code degraded=true}
 * 与可执行的下一步提示，让家属直接手输药名/指标继续问；
 * 报告只做文字与指标整理，不下诊断结论。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentImageRecognizer {

    public static final String KIND_BOX = "box";
    public static final String KIND_REPORT = "report";

    /** 报告原文回传上限，避免超长 OCR 文本把对话与审计撑爆 */
    private static final int REPORT_TEXT_LIMIT = 3000;

    private final HuaweiOcrService huaweiOcrService;

    /**
     * 识别一张图片。
     *
     * @param bytes 图片内容
     * @param kind  box 药盒 / report 检查报告，未知值按药盒处理
     */
    public Map<String, Object> recognize(byte[] bytes, String kind) {
        if (KIND_REPORT.equalsIgnoreCase(kind == null ? "" : kind.trim())) {
            return recognizeReport(bytes);
        }
        return recognizeBox(bytes);
    }

    private Map<String, Object> recognizeBox(byte[] bytes) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", KIND_BOX);
        try {
            String medicineName = huaweiOcrService.recognizeText(bytes);
            data.put("ok", true);
            data.put("degraded", false);
            data.put("medicineName", medicineName);
            data.put("message", "识别到药名：" + medicineName);
            data.put("suggestions", List.of(
                    "这个药能不能吃", "帮我看看有没有相互作用", "帮我加到用药计划"));
            return data;
        } catch (Exception e) {
            log.warn("药盒图片识别失败：{}", e.getMessage());
            data.put("ok", false);
            data.put("degraded", true);
            data.put("medicineName", "");
            data.put("message", "当前未配置云端 OCR 或图片不够清晰，没能自动识别药名。"
                    + "可以直接把药名打出来，我照样能帮你查用法、相互作用和用药计划。");
            data.put("suggestions", List.of("帮我查一下这个药的注意事项", "这个药和正在吃的药能一起吃吗"));
            return data;
        }
    }

    private Map<String, Object> recognizeReport(byte[] bytes) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", KIND_REPORT);
        try {
            List<String> lines = huaweiOcrService.recognizeLines(bytes);
            String raw = String.join("\n", lines);
            if (raw.isBlank()) {
                throw new IllegalStateException("未识别到文字");
            }
            List<String> indicators = new ArrayList<>();
            AgentFamilyToolCatalog.collectIndicators(indicators, raw);
            List<String> subtypes = AgentFamilyToolCatalog.reportSubtypes("", raw);

            data.put("ok", true);
            data.put("degraded", false);
            data.put("text", truncate(raw));
            data.put("indicators", indicators);
            data.put("subtypes", subtypes);
            data.put("message", indicators.isEmpty()
                    ? "已识别报告文字，但没有抽到明确的「指标+数值」。可以把关键指标打出来，我帮你整理并与历史报告对比。"
                    : "识别到 " + indicators.size() + " 项指标：" + String.join("；", indicators));
            data.put("suggestions", List.of(
                    "帮我解读一下这份报告", "这份报告和上次比指标有什么变化", "帮我准备下次复诊要带的材料"));
            return data;
        } catch (Exception e) {
            log.warn("报告图片识别失败：{}", e.getMessage());
            data.put("ok", false);
            data.put("degraded", true);
            data.put("text", "");
            data.put("indicators", List.of());
            data.put("subtypes", List.of());
            data.put("message", "当前未配置云端 OCR 或图片不够清晰，没能读出报告内容。"
                    + "可以把关键指标打出来，或到「病例档案」上传原件后让我解读。");
            data.put("suggestions", List.of("帮我看看最近有哪些检查报告", "帮我准备下次复诊要带的材料"));
            return data;
        }
    }

    private String truncate(String text) {
        return text.length() <= REPORT_TEXT_LIMIT ? text : text.substring(0, REPORT_TEXT_LIMIT) + "…";
    }
}
