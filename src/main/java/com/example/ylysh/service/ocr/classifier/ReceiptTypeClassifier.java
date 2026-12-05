package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrDocumentClassifier;
import com.example.ylysh.service.ocr.OcrFieldExtractor;
import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 票据分类器：只负责票据要素抽取与业务标签。
 */
@Component
public class ReceiptTypeClassifier implements OcrTypeClassifier {

    @Override
    public String documentType() {
        return OcrDocumentClassifier.RECEIPT;
    }

    @Override
    public OcrTypeResult classify(OcrLayoutAnalyzer.Result layout) {
        return new OcrTypeResult(documentType(),
                OcrFieldExtractor.extract(documentType(), layout.lines()),
                List.of("FINANCE"), "invoice_number");
    }
}