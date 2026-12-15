package com.example.ylysh.service;

import com.huaweicloud.sdk.core.auth.BasicCredentials;
import com.huaweicloud.sdk.ocr.v1.OcrClient;
import com.huaweicloud.sdk.ocr.v1.model.GeneralTextRequestBody;
import com.huaweicloud.sdk.ocr.v1.model.GeneralTextResult;
import com.huaweicloud.sdk.ocr.v1.model.GeneralTextWordsBlockList;
import com.huaweicloud.sdk.ocr.v1.model.RecognizeGeneralTextRequest;
import com.huaweicloud.sdk.ocr.v1.model.RecognizeGeneralTextResponse;
import com.huaweicloud.sdk.ocr.v1.region.OcrRegion;
import com.example.ylysh.config.HuaweiCloudProperties;
import com.example.ylysh.service.ocr.OcrTextBlock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 华为云 OCR 通用文字识别封装（药盒拍照 / 本地上传识别）。
 */
@Slf4j
@Service
public class HuaweiOcrService {

    /** 常见剂型后缀，用于从整行文字中截取药名；单片剂的“片”放在最后匹配 */
    private static final Pattern DOSAGE_FORM_PATTERN = Pattern.compile(
            "(片剂|分散片|缓释片|控释片|咀嚼片|泡腾片|含片|胶囊|颗粒|口服液|糖浆|软膏|乳膏|凝胶|"
                    + "喷雾剂|气雾剂|滴眼液|滴耳液|滴鼻液|注射液|粉针剂|粉针|栓|散剂|散|贴剂|贴膏|"
                    + "膜剂|洗剂|酊剂|混悬液|干混悬剂|滴剂|合剂|溶液|胶浆|茶剂|锭|片)");

    /** 剂型后允许跟随的包装/规格字符，用于区分“黄连上清片”与“散风清热” */
    private static final String PACKAGING_CHARS = "片粒袋盒支瓶丸装每毫升克厘";

    private static final Pattern HAN_PATTERN = Pattern.compile("[\\u4e00-\\u9fa5]");

    /** 中文之间的 OCR 空白通常是噪声，英文单词间的空格需保留 */
    private static final Pattern HAN_SPACE_PATTERN = Pattern.compile("(?<=\\p{IsHan})\\s+(?=\\p{IsHan})");

    /** 药盒上常见的非药名文字 */
    private static final List<String> NOISE_KEYWORDS = List.of(
            "国药准字", "批准文号", "药品名称", "规格", "生产日期", "有效期", "贮藏", "用法用量",
            "生产企业", "有限公司", "地址", "电话", "成分", "性状", "适应症", "功能主治",
            "不良反应", "禁忌", "注意事项", "包装", "批号", "每片", "每粒", "每袋", "每支",
            "说明书", "请仔细阅读", "执行标准", "OTC", "非处方", "运动员慎用", "孕妇");

    /** 带数字的规格/剂量描述 */
    private static final Pattern SPEC_PATTERN = Pattern.compile(
            "\\d+(\\.\\d+)?\\s*(mg|g|ml|μg|ug|kg|片|粒|袋|支|丸|毫升|毫克|克)");

    private final String ak;
    private final String sk;
    private final String projectId;
    private final String region;

    /** 懒加载：AK/SK 未配置时不阻断应用启动 */
    private volatile OcrClient ocrClient;

    public HuaweiOcrService(HuaweiCloudProperties properties) {
        this.ak = properties.getAk();
        this.sk = properties.getSk();
        this.projectId = properties.getProjectId();
        this.region = properties.getOcrRegion();
    }

    /** 测试用：直接给定凭据，等价于对应配置（仅收敛，不热更） */
    HuaweiOcrService(String ak, String sk, String projectId, String region) {
        this(propertiesOf(ak, sk, projectId, region));
    }

    private static HuaweiCloudProperties propertiesOf(String ak, String sk, String projectId,
                                                      String region) {
        HuaweiCloudProperties properties = new HuaweiCloudProperties();
        properties.setAk(ak);
        properties.setSk(sk);
        properties.setProjectId(projectId);
        properties.setOcrRegion(region);
        return properties;
    }

    /**
     * 识别图片中的文字，返回最可能的药品名称。
     */
    public String recognizeText(byte[] imageBytes) {
        String medicineName = extractMedicineName(recognize(imageBytes));
        if (medicineName.isBlank()) {
            throw new IllegalStateException("未识别到药品名称");
        }
        log.info("OCR 识别药名: {}", medicineName);
        return medicineName;
    }

    /**
     * 识别图片中的全部文字，供云端能力自检与调试使用。
     */
    public String recognizeRawText(byte[] imageBytes) {
        List<GeneralTextWordsBlockList> blocks = recognize(imageBytes).getWordsBlockList();
        if (blocks == null || blocks.isEmpty()) {
            return "";
        }
        return blocks.stream()
                .map(GeneralTextWordsBlockList::getWords)
                .filter(words -> words != null && !words.isBlank())
                .map(String::trim)
                .reduce((left, right) -> left + " " + right)
                .orElse("");
    }

    /**
     * 识别图片中的全部文字行（已做中文空白清洗），供照片核验做药名比对。
     */
    public List<String> recognizeLines(byte[] imageBytes) {
        List<GeneralTextWordsBlockList> blocks = recognize(imageBytes).getWordsBlockList();
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }
        return blocks.stream()
                .map(block -> cleanLine(block.getWords()))
                .filter(line -> line != null && !line.isBlank())
                .distinct()
                .toList();
    }

    /**
     * 返回带坐标与置信度的文字块，供结构化模块做版式还原与字段定位。
     * 未返回坐标的块保留空 polygon，由上层按原始顺序退化处理。
     */
    public List<OcrTextBlock> recognizeBlocks(byte[] imageBytes) {
        List<GeneralTextWordsBlockList> blocks = recognize(imageBytes).getWordsBlockList();
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }
        List<OcrTextBlock> result = new ArrayList<>();
        for (GeneralTextWordsBlockList block : blocks) {
            List<OcrTextBlock.Point> polygon = new ArrayList<>();
            if (block.getLocation() != null) {
                for (List<Integer> point : block.getLocation()) {
                    if (point != null && point.size() >= 2) {
                        polygon.add(new OcrTextBlock.Point(point.get(0), point.get(1)));
                    }
                }
            }
            double confidence = block.getConfidence() == null ? 0.9 : block.getConfidence();
            result.add(new OcrTextBlock(block.getWords(), confidence, polygon));
        }
        return result;
    }

    private GeneralTextResult recognize(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IllegalArgumentException("图片内容不能为空");
        }
        if (ak == null || ak.isBlank() || sk == null || sk.isBlank()) {
            throw new IllegalStateException("未配置 huawei.cloud.ak / huawei.cloud.sk，无法调用 OCR");
        }
        if (projectId == null || projectId.isBlank()) {
            throw new IllegalStateException("未配置 huawei.cloud.project-id，无法调用 OCR");
        }

        RecognizeGeneralTextRequest request = new RecognizeGeneralTextRequest()
                .withBody(new GeneralTextRequestBody()
                        .withImage(Base64.getEncoder().encodeToString(imageBytes))
                        .withQuickMode(false)
                        .withDetectDirection(false));

        RecognizeGeneralTextResponse response = client().recognizeGeneralText(request);
        if (response.getHttpStatusCode() != 200 || response.getResult() == null) {
            log.warn("华为云 OCR 返回异常，status={}，response={}", response.getHttpStatusCode(), response);
            throw new IllegalStateException("OCR 服务返回异常: HTTP " + response.getHttpStatusCode());
        }
        return response.getResult();
    }

    private OcrClient client() {
        if (ocrClient == null) {
            synchronized (this) {
                if (ocrClient == null) {
                    BasicCredentials credentials = new BasicCredentials()
                            .withAk(ak)
                            .withSk(sk)
                            .withProjectId(projectId);
                    ocrClient = OcrClient.newBuilder()
                            .withCredential(credentials)
                            .withRegion(OcrRegion.valueOf(region))
                            .build();
                }
            }
        }
        return ocrClient;
    }

    /**
     * 从 OCR 文字块中挑选最可能是药品名称的一行：
     * 1. 过滤规格、批准文号、厂家等噪声行；
     * 2. 含剂型后缀（片/胶囊/颗粒等）的行优先级最高；
     * 3. 命中剂型后截断后面的规格信息。
     */
    private String extractMedicineName(GeneralTextResult result) {
        List<GeneralTextWordsBlockList> blocks = result.getWordsBlockList();
        if (blocks == null || blocks.isEmpty()) {
            return "";
        }

        String bestName = "";
        double bestScore = -1;
        for (GeneralTextWordsBlockList block : blocks) {
            String line = cleanLine(block.getWords());
            if (isNoiseLine(line)) {
                continue;
            }

            Matcher matcher = DOSAGE_FORM_PATTERN.matcher(line);
            int dosageFormEnd = findDosageFormEnd(line, matcher);
            boolean hasDosageForm = dosageFormEnd > 0;
            String candidate = hasDosageForm ? line.substring(0, dosageFormEnd) : line;
            // 截断剂型后仍带规格数字的（如“0.25g×24粒”）不作为药名
            if (SPEC_PATTERN.matcher(candidate).find()) {
                continue;
            }

            double score = block.getConfidence() != null ? block.getConfidence() : 0.9;
            if (hasDosageForm) {
                score += 5;
            }
            if (candidate.length() <= 16) {
                score += 1;
            }
            if (candidate.matches(".*\\d.*")) {
                score -= 1.5;
            }
            if (score > bestScore) {
                bestScore = score;
                bestName = candidate;
            }
        }
        return bestName;
    }

    private String cleanLine(String words) {
        if (words == null) {
            return "";
        }
        return words.trim()
                .replaceAll(HAN_SPACE_PATTERN.pattern(), "")
                .replaceAll("\\s{2,}", " ")
                .replace("【药品名称】", "")
                .replaceAll("^药品名称[:：]?", "")
                .replaceAll("^[\\s:：·、]+", "");
    }

    /**
     * 找到真正位于药名末尾的剂型，避免把“散风清热”的“散”当成剂型。
     * 剂型后面只允许出现规格、数量、包装单位等字符。
     */
    private int findDosageFormEnd(String line, Matcher matcher) {
        while (matcher.find()) {
            int end = matcher.end();
            if (isSpecTail(line.substring(end))) {
                return end;
            }
        }
        return -1;
    }

    private boolean isSpecTail(String tail) {
        Matcher han = HAN_PATTERN.matcher(tail);
        while (han.find()) {
            if (PACKAGING_CHARS.indexOf(han.group()) < 0) {
                return false;
            }
        }
        return true;
    }

    private boolean isNoiseLine(String line) {
        if (line.length() < 2 || line.length() > 30) {
            return true;
        }
        if (line.matches("[\\d\\p{Punct}]+")) {
            return true;
        }
        for (String keyword : NOISE_KEYWORDS) {
            if (line.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
