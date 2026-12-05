package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrDocumentClassifier;
import com.example.ylysh.service.ocr.OcrFieldExtractor;
import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 普通文档分类器：标题、日期、签字等通用文档要素。
 */
@Component
public class GeneralDocumentTypeClassifier implements OcrTypeClassifier {

    @Override
    public String documentType() {
        return OcrDocumentClassifier.DOCUMENT;
    }

    @Override
    public OcrTypeResult classify(OcrLayoutAnalyzer.Result layout) {
        return new OcrTypeResult(documentType(),
                OcrFieldExtractor.extract(documentType(), layout.lines()),
                List.of("TEXT"), null);
    }
}