package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;

/**
 * 业务专用分类器扩展点。
 * <p>
 * 约束：实现类只能读取 {@link OcrLayoutAnalyzer.Result}，不得修改文字块、坐标或原始识别文本，
 * 也不得再次调用 OCR 引擎。新增类型只需实现本接口并注册为 Spring 组件。
 */
public interface OcrTypeClassifier {

    /** 该分类器负责的 documentType，必须与路由枚举一致 */
    String documentType();

    /** 基于通用识别结果做业务字段抽取 */
    OcrTypeResult classify(OcrLayoutAnalyzer.Result layout);
}