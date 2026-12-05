package com.example.ylysh.service.ocr;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文档类型判定：按关键词加权打分，输出类型、置信度与各类得分。
 * 规则保守：没有足够证据时返回 UNKNOWN，而不是强行归类。
 * 同时覆盖药盒、证件、票据、检验报告与普通文档五类场景。
 */
public final class OcrDocumentClassifier {

    public static final String DRUG_BOX = "DRUG_BOX";
    public static final String ID_CARD = "ID_CARD";
    public static final String RECEIPT = "RECEIPT";
    public static final String LAB_REPORT = "LAB_REPORT";
    public static final String DOCUMENT = "DOCUMENT";
    public static final String UNKNOWN = "UNKNOWN";

    public record Result(String type, double confidence, Map<String, Integer> scores) {
    }

    private static final Map<String, Integer> DRUG_WORDS = words(
            "药品名称", 3, "国药准字", 5, "批准文号", 5, "规格", 2, "用法用量", 3,
            "生产企业", 2, "有效期", 2, "OTC", 2, "不良反应", 2, "禁忌", 2,
            "胶囊", 2, "颗粒", 2, "口服液", 2, "片", 1);

    private static final Map<String, Integer> ID_WORDS = words(
            "公民身份号码", 6, "姓名", 2, "性别", 2, "民族", 2, "出生", 2,
            "住址", 3, "签发机关", 3, "有效期限", 3);

    private static final Map<String, Integer> RECEIPT_WORDS = words(
            "发票代码", 5, "发票号码", 5, "价税合计", 5, "合计", 2, "开票日期", 3,
            "销售方", 3, "购买方", 3, "税号", 2, "金额", 2);

    private static final Map<String, Integer> LAB_WORDS = words(
            "检验报告", 5, "检验报告单", 5, "检验项目", 4, "参考范围", 3,
            "标本类型", 3, "检测结果", 3, "报告日期", 2, "申请科室", 2,
            "检验科", 2, "样本号", 2, "报告编号", 3);

    private static final Map<String, Integer> DOCUMENT_WORDS = words(
            "通知", 1, "标题", 1, "正文", 1, "签字", 2, "签名", 2, "盖章", 2, "附件", 1);

    private OcrDocumentClassifier() {
    }

    public static Result classify(List<String> lines) {
        Map<String, Integer> scores = new LinkedHashMap<>();
        scores.put(DRUG_BOX, score(lines, DRUG_WORDS));
        scores.put(ID_CARD, score(lines, ID_WORDS));
        scores.put(RECEIPT, score(lines, RECEIPT_WORDS));
        scores.put(LAB_REPORT, score(lines, LAB_WORDS));
        scores.put(DOCUMENT, score(lines, DOCUMENT_WORDS));

        String type = UNKNOWN;
        int best = 0;
        for (String candidate : List.of(DRUG_BOX, ID_CARD, RECEIPT, LAB_REPORT)) {
            if (scores.get(candidate) > best) {
                best = scores.get(candidate);
                type = candidate;
            }
        }
        if (type.equals(UNKNOWN) && scores.get(DOCUMENT) > 0) {
            type = DOCUMENT;
            best = scores.get(DOCUMENT);
        }
        if (type.equals(UNKNOWN) && lines != null && lines.size() >= 4) {
            type = DOCUMENT;
            best = 1;
        }

        double confidence;
        if (type.equals(UNKNOWN)) {
            confidence = 0.30;
        } else if (type.equals(DOCUMENT) && best <= 1) {
            confidence = 0.55;
        } else {
            confidence = Math.min(0.99, 0.50 + 0.06 * best);
        }
        return new Result(type, round(confidence), scores);
    }

    private static int score(List<String> lines, Map<String, Integer> words) {
        if (lines == null) {
            return 0;
        }
        String joined = String.join("\n", lines);
        int total = 0;
        for (Map.Entry<String, Integer> entry : words.entrySet()) {
            if (joined.contains(entry.getKey())) {
                total += entry.getValue();
            }
        }
        return total;
    }

    private static Map<String, Integer> words(Object... pairs) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put((String) pairs[i], (Integer) pairs[i + 1]);
        }
        return map;
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}