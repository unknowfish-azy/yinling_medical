package com.example.ylysh.service.multimodal;

import com.example.ylysh.service.HuaweiOcrService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 图片内容抽取：走已有的华为云 OCR 通用文字识别。
 * <p>
 * 复用 {@link HuaweiOcrService#recognizeLines} 而不是自己拼 OCR 客户端，
 * 是为了沿用它已经做好的中文空白清洗与重复行去重——那套清洗是针对药盒与检验报告调出来的，
 * 多模态入库拿到的图片十有八九也是这两类。
 * <p>
 * 三种结果严格区分：
 * <ul>
 *   <li>识别到文字 → {@code success}，整张图作为单个片段，locator 记为「整图」；</li>
 *   <li>OCR 可用但没识别到任何文字 → {@code empty}，说明文件没问题只是没内容；</li>
 *   <li>OCR 未配置或调用失败 → {@code degraded}，提示管理端补配置后重试。</li>
 * </ul>
 * 降级时<b>不抛异常</b>：图片本身还在磁盘上，配置补上后重新处理即可，没必要让上传接口失败。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ImageMediaExtractor implements MediaExtractor {

    private static final String EXTRACTOR = "huawei-ocr";

    /** 定位描述：单张图片没有时间轴，用「整图」让溯源读起来自然 */
    private static final String LOCATOR = "整图";

    /** 单张图片的 OCR 文本上限：超长截图截断，避免一条切片把索引撑爆 */
    private static final int MAX_IMAGE_CHARS = 8000;

    private final HuaweiOcrService huaweiOcrService;

    @Override
    public MediaKind kind() {
        return MediaKind.IMAGE;
    }

    @Override
    public String name() {
        return EXTRACTOR;
    }

    @Override
    public MediaExtractResult extract(MediaSource source) {
        if (source == null || source.file() == null || !Files.isReadable(source.file())) {
            return MediaExtractResult.failed("图片文件不存在或不可读，请重新上传", EXTRACTOR);
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(source.file());
        } catch (IOException e) {
            return MediaExtractResult.failed("图片文件读取失败：" + reason(e), EXTRACTOR);
        }
        if (bytes.length == 0) {
            return MediaExtractResult.empty("图片文件内容为空", EXTRACTOR);
        }

        List<String> lines;
        try {
            lines = huaweiOcrService.recognizeLines(bytes);
        } catch (Exception e) {
            String message = reason(e);
            // 「未配置」是唯一可由管理端自助修复的原因，单独给出可执行的提示
            String hint = message.contains("未配置")
                    ? "未配置云端 OCR，图片内容未能抽取；配置 huawei.cloud.ak / sk 后可重新处理"
                    : "图片文字识别失败：" + abbreviate(message, 120);
            log.warn("图片 OCR 抽取失败（{}）：{}", source.fileName(), message);
            return MediaExtractResult.degraded(List.of(), hint, EXTRACTOR, null, false);
        }

        List<String> cleaned = new ArrayList<>();
        for (String line : lines == null ? List.<String>of() : lines) {
            if (line != null && !line.isBlank()) {
                cleaned.add(line.trim());
            }
        }
        if (cleaned.isEmpty()) {
            return MediaExtractResult.empty("图片中未识别到任何文字", EXTRACTOR);
        }

        String text = String.join("\n", cleaned);
        boolean truncated = text.length() > MAX_IMAGE_CHARS;
        if (truncated) {
            text = text.substring(0, MAX_IMAGE_CHARS);
        }
        MediaSegment segment = new MediaSegment(0, LOCATOR, text);
        return MediaExtractResult.success(List.of(segment), EXTRACTOR, null, truncated);
    }

    private static String reason(Exception e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static String abbreviate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
