package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrDocumentClassifier;
import com.example.ylysh.service.ocr.OcrFieldExtractor;
import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 药盒分类器：只负责药盒字段抽取与业务标签。
 */
@Component
public class DrugBoxTypeClassifier implements OcrTypeClassifier {

    @Override
    public String documentType() {
        return OcrDocumentClassifier.DRUG_BOX;
    }

    @Override
    public OcrTypeResult classify(OcrLayoutAnalyzer.Result layout) {
        return new OcrTypeResult(documentType(),
                OcrFieldExtractor.extract(documentType(), layout.lines()),
                List.of("MEDICATION"), "drug_name");
    }
}