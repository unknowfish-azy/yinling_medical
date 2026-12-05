package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 分类器注册表：按 documentType 查找专用分类器。
 * <p>
 * Spring 会自动注入所有 {@link OcrTypeClassifier} 实现；新增类型无需修改路由代码。
 * 未知类型统一返回 {@link OcrTypeResult#unknown()}，保留通用识别结果由上层输出。
 */
@Component
public class OcrClassifierRegistry {

    private final Map<String, OcrTypeClassifier> classifiers;

    public OcrClassifierRegistry(List<OcrTypeClassifier> classifiers) {
        Map<String, OcrTypeClassifier> registered = new LinkedHashMap<>();
        if (classifiers != null) {
            for (OcrTypeClassifier classifier : classifiers) {
                String type = normalize(classifier.documentType());
                if (registered.put(type, classifier) != null) {
                    throw new IllegalStateException("重复注册的 documentType 分类器：" + type);
                }
            }
        }
        this.classifiers = Collections.unmodifiableMap(registered);
    }

    /** 不启动 Spring 时使用的默认注册表，供单测与离线工具调用 */
    public static OcrClassifierRegistry defaultRegistry() {
        return new OcrClassifierRegistry(List.of(
                new DrugBoxTypeClassifier(),
                new IdCardTypeClassifier(),
                new ReceiptTypeClassifier(),
                new LabReportTypeClassifier(),
                new GeneralDocumentTypeClassifier()));
    }

    public boolean supports(String documentType) {
        return classifiers.containsKey(normalize(documentType));
    }

    public Set<String> supportedTypes() {
        return classifiers.keySet();
    }

    public OcrTypeResult classify(String documentType, OcrLayoutAnalyzer.Result layout) {
        OcrTypeClassifier classifier = classifiers.get(normalize(documentType));
        return classifier == null ? OcrTypeResult.unknown() : classifier.classify(layout);
    }

    private static String normalize(String documentType) {
        return documentType == null ? "" : documentType.trim().toUpperCase(Locale.ROOT);
    }
}