package com.example.ylysh.service.ocr;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class OcrStructuredDocumentJsonTest {

    @Test
    @DisplayName("结构化结果可直接序列化为统一 JSON")
    void shouldSerializeToUnifiedJson() throws Exception {
        OcrStructureService service = OcrStructureService.standalone();
        OcrStructuredDocument document = service.structureText("""
                药品名称：阿司匹林肠溶片
                国药准字H12345678
                规格：100mg×30片
                """);

        String json = new ObjectMapper().writeValueAsString(document);

        assertTrue(json.contains("\"version\":\"1.0\""));
        assertTrue(json.contains("\"documentType\":\"DRUG_BOX\""));
        assertTrue(json.contains("\"blocks\""));
        assertTrue(json.contains("\"lines\""));
        assertTrue(json.contains("\"paragraphs\""));
        assertTrue(json.contains("\"fields\""));
        assertTrue(json.contains("\"polygon\""));
        assertTrue(json.contains("\"confidence\""));
        assertTrue(json.contains("\"drug_name\""));
    }
}