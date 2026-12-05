package com.example.ylysh.service.ocr;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OcrTextCleanerTest {

    @Test
    @DisplayName("全角转半角并合并空白")
    void shouldNormalizeFullWidthAndSpaces() {
        assertEquals("ABC 123", OcrTextCleaner.normalize("ＡＢＣ　１２３"));
        assertEquals("苯磺酸氨氯地平片", OcrTextCleaner.normalize("苯磺酸 氨氯地平片"));
    }

    @Test
    @DisplayName("日期统一为 yyyy-MM-dd")
    void shouldNormalizeDates() {
        assertEquals("2026-12-05", OcrTextCleaner.date("2026年12月5日"));
        assertEquals("2026-12-05", OcrTextCleaner.date("2026/12/05"));
        assertEquals("2026-12", OcrTextCleaner.date("2026年12月"));
    }

    @Test
    @DisplayName("金额去币种与千分位并保留两位小数")
    void shouldNormalizeAmount() {
        assertEquals("1280.50", OcrTextCleaner.amount("￥1,280.5元"));
        assertEquals("128.50", OcrTextCleaner.amount("¥128.50"));
    }

    @Test
    @DisplayName("规格统一单位与乘号")
    void shouldNormalizeSpecification() {
        assertEquals("5mgx28片", OcrTextCleaner.specification("5 毫克 × 28 片"));
    }

    @Test
    @DisplayName("批准文号、身份证号与药名清洗")
    void shouldNormalizeIdentifiersAndDrugName() {
        assertEquals("国药准字H20051234", OcrTextCleaner.approvalNumber("批准文号：国药准字H20051234"));
        assertEquals("110105195003121234", OcrTextCleaner.idNumber("110105 19500312 1234"));
        assertEquals("苯磺酸氨氯地平片", OcrTextCleaner.drugName("药品名称：苯磺酸氨氯地平片"));
    }
}