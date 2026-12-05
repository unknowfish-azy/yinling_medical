package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrDocumentClassifier;
import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 检验报告单分类器：负责 LAB_REPORT 类型字段抽取与业务标签。
 * <p>
 * 边界：只读通用版式结果；参数非法时抛出异常，由 OcrStructureService 统一记录并降级。
 */
@Component
public class LabReportTypeClassifier implements OcrTypeClassifier {

    @Override
    public String documentType() {
        return OcrDocumentClassifier.LAB_REPORT;
    }

    @Override
    public OcrTypeResult classify(OcrLayoutAnalyzer.Result layout) {
        if (layout == null || layout.lines() == null) {
            throw new IllegalArgumentException("检验报告分类器输入不能为空");
        }
        return new OcrTypeResult(
                documentType(),
                LabReportFieldExtractor.extract(layout.lines()),
                List.of("LAB"),
                "report_date");
    }
}