package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrDocumentClassifier;
import com.example.ylysh.service.ocr.OcrStructuredDocument;

import java.util.List;

/**
 * 专用分类器输出：只包含业务字段、标签与必填字段名，不修改底层识别结果。
 */
public record OcrTypeResult(
        String documentType,
        List<OcrStructuredDocument.Field> fields,
        List<String> tags,
        String requiredField) {

    public OcrTypeResult {
        fields = fields == null ? List.of() : List.copyOf(fields);
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    /** 未知类型或分类器异常时的统一降级结果 */
    public static OcrTypeResult unknown() {
        return new OcrTypeResult(OcrDocumentClassifier.UNKNOWN, List.of(), List.of("UNKNOWN"), null);
    }
}