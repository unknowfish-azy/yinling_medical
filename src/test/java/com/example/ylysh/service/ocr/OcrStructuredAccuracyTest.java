package com.example.ylysh.service.ocr;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 结构化准确率回归：用四类标注样本统计字段级准确率，要求 ≥95%。
 * 这里是离线标注集，不代表真实照片的最终准确率；真实照片需另建评测集。
 */
class OcrStructuredAccuracyTest {

    private final OcrStructureService service = OcrStructureService.standalone();

    @Test
    @DisplayName("四类文档字段级准确率不低于 95%")
    void shouldReachAtLeast95Percent() {
        List<Case> cases = List.of(
                new Case("药盒", OcrDocumentClassifier.DRUG_BOX, """
                        药品名称：苯磺酸氨氯地平片
                        国药准字H20051234
                        规格：5mg×28片
                        生产企业：辉瑞制药有限公司
                        有效期至：2027-08-31
                        批号：A12345
                        用法用量：每日一次，每次一片
                        """, expected(
                        "drug_name", "苯磺酸氨氯地平片",
                        "specification", "5mgx28片",
                        "approval_number", "国药准字H20051234",
                        "manufacturer", "辉瑞制药有限公司",
                        "expiry_date", "2027-08-31",
                        "batch_number", "A12345",
                        "usage", "每日一次,每次一片")),

                new Case("身份证", OcrDocumentClassifier.ID_CARD, """
                        姓名 张伟
                        性别 男
                        民族 汉
                        出生 1950年3月12日
                        住址 北京市朝阳区某某路1号
                        公民身份号码 110105195003121234
                        签发机关 北京市公安局朝阳分局
                        有效期限 2015.03.12-2035.03.12
                        """, expected(
                        "name", "张伟",
                        "gender", "男",
                        "ethnicity", "汉",
                        "birth_date", "1950-03-12",
                        "address", "北京市朝阳区某某路1号",
                        "id_number", "110105195003121234",
                        "issuing_authority", "北京市公安局朝阳分局",
                        "valid_period", "2015.03.12-2035.03.12")),

                new Case("票据", OcrDocumentClassifier.RECEIPT, """
                        增值税电子普通发票
                        发票代码 011002100311
                        发票号码 12345678
                        开票日期 2026年12月01日
                        购买方名称 张三
                        销售方名称 某某大药房有限公司
                        价税合计 ￥128.50
                        """, expected(
                        "invoice_code", "011002100311",
                        "invoice_number", "12345678",
                        "date", "2026-12-01",
                        "buyer", "张三",
                        "seller", "某某大药房有限公司",
                        "amount", "128.50")),

                new Case("文档", OcrDocumentClassifier.DOCUMENT, """
                        关于社区老年人用药安全的通知
                        各社区服务站：
                        请于2026年12月31日前完成自查。
                        签字：王主任
                        """, expected(
                        "title", "关于社区老年人用药安全的通知",
                        "date", "2026-12-31",
                        "signature", "王主任")));

        int total = 0;
        int correct = 0;
        List<String> misses = new ArrayList<>();
        for (Case item : cases) {
            OcrStructuredDocument document = service.structureText(item.text());
            if (!item.type().equals(document.documentType())) {
                misses.add(item.name() + ".type expected=" + item.type()
                        + " actual=" + document.documentType());
            }
            for (Map.Entry<String, String> entry : item.expected().entrySet()) {
                total++;
                String actual = valueOf(document, entry.getKey());
                if (entry.getValue().equals(actual)) {
                    correct++;
                } else {
                    misses.add(item.name() + "." + entry.getKey()
                            + " expected=" + entry.getValue() + " actual=" + actual);
                }
            }
        }

        double accuracy = (double) correct / total;
        assertTrue(accuracy >= 0.95, "字段准确率=" + accuracy + "，未命中：" + misses);
        assertTrue(misses.isEmpty(), "存在未命中的字段：" + misses);
    }

    @Test
    @DisplayName("无法归类时返回 UNKNOWN 并保留原文")
    void shouldKeepRawTextForUnknownDocument() {
        OcrStructuredDocument document = service.structureText("今天天气不错");

        assertEquals(OcrDocumentClassifier.UNKNOWN, document.documentType());
        assertTrue(document.warnings().contains("UNKNOWN_DOCUMENT"));
        assertEquals(1, document.blocks().size());
        assertEquals("今天天气不错", document.blocks().get(0).text());
    }

    private static String valueOf(OcrStructuredDocument document, String key) {
        return document.fields().stream()
                .filter(field -> field.key().equals(key))
                .map(OcrStructuredDocument.Field::normalizedValue)
                .findFirst().orElse("");
    }

    private static Map<String, String> expected(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private record Case(String name, String type, String text, Map<String, String> expected) {
    }
}