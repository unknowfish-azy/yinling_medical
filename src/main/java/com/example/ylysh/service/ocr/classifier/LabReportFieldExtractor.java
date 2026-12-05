package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrStructuredDocument;
import com.example.ylysh.service.ocr.OcrTextCleaner;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 检验报告单字段抽取：本类型专属，不复用也不修改既有四类的抽取分支。
 * 只读取版式行，不修改文字块、坐标或原始文本。
 */
public final class LabReportFieldExtractor {

    private static final Pattern REPORT_NUMBER = Pattern.compile(
            "(?:报告编号|检验单号|样本号|条码号)\\s*[:：]?\\s*([A-Za-z0-9-]{4,30})");
    private static final Pattern DATE = Pattern.compile(
            "\\d{4}\\s*[年./-]\\s*\\d{1,2}(?:\\s*[月./-]\\s*\\d{1,2}\\s*日?)?");
    private static final Pattern SPECIMEN = Pattern.compile(
            "血清|血浆|全血|尿液|粪便|拭子|脑脊液|标本");

    private LabReportFieldExtractor() {
    }

    public static List<OcrStructuredDocument.Field> extract(
            List<OcrStructuredDocument.Line> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<OcrStructuredDocument.Field> fields = new ArrayList<>();

        add(fields, "patient_name", "患者姓名", labeled(lines, "患者姓名", "姓名"),
                OcrTextCleaner::normalize, false);
        add(fields, "report_number", "报告编号", byPattern(lines, REPORT_NUMBER),
                OcrTextCleaner::normalize, true);

        Value date = labeled(lines, "报告日期", "检验日期", "出具日期");
        if (date == null) {
            date = firstMatch(lines, DATE);
        }
        add(fields, "report_date", "报告日期", date, OcrTextCleaner::date, true);

        Value specimen = labeled(lines, "标本类型", "标本");
        if (specimen == null) {
            specimen = firstMatch(lines, SPECIMEN);
        }
        add(fields, "specimen_type", "标本类型", specimen, OcrTextCleaner::normalize, false);
        add(fields, "department", "申请科室", labeled(lines, "申请科室", "科室"),
                OcrTextCleaner::normalize, false);
        return fields;
    }

    private static void add(List<OcrStructuredDocument.Field> fields, String key, String label,
                            Value value, java.util.function.UnaryOperator<String> normalizer,
                            boolean strong) {
        if (value == null || value.text() == null || value.text().isBlank()) {
            return;
        }
        String normalized = normalizer.apply(value.text());
        fields.add(field(key, label, value.text(), normalized, strong, value.line()));
    }

    private static OcrStructuredDocument.Field field(String key, String label, String value,
                                                     String normalized, boolean strong,
                                                     OcrStructuredDocument.Line line) {
        double base = line == null ? 0.80 : line.confidence();
        double confidence = strong ? Math.max(base, 0.90) : Math.min(base, 0.85);
        confidence = Math.max(0, Math.min(0.99, Math.round(confidence * 100.0) / 100.0));
        return new OcrStructuredDocument.Field(
                key, label, value, normalized, confidence,
                line == null || line.blockIds() == null ? List.of() : line.blockIds(),
                line == null ? 0 : line.x(),
                line == null ? 0 : line.y(),
                line == null ? 0 : line.width(),
                line == null ? 0 : line.height());
    }

    private static Value labeled(List<OcrStructuredDocument.Line> lines, String... labels) {
        for (int i = 0; i < lines.size(); i++) {
            OcrStructuredDocument.Line line = lines.get(i);
            if (line == null) {
                continue;
            }
            String text = OcrTextCleaner.normalize(line.text());
            for (String label : labels) {
                int index = text.indexOf(label);
                if (index < 0) {
                    continue;
                }
                String value = text.substring(index + label.length())
                        .replaceAll("^[\\s:：]+", "").trim();
                if (value.isBlank() && i + 1 < lines.size()) {
                    OcrStructuredDocument.Line next = lines.get(i + 1);
                    value = next == null ? "" : OcrTextCleaner.normalize(next.text());
                }
                if (!value.isBlank()) {
                    return new Value(value, line);
                }
            }
        }
        return null;
    }

    private static Value byPattern(List<OcrStructuredDocument.Line> lines, Pattern pattern) {
        for (OcrStructuredDocument.Line line : lines) {
            if (line == null) {
                continue;
            }
            Matcher matcher = pattern.matcher(OcrTextCleaner.normalize(line.text()));
            if (matcher.find()) {
                return new Value(matcher.group(1), line);
            }
        }
        return null;
    }

    private static Value firstMatch(List<OcrStructuredDocument.Line> lines, Pattern pattern) {
        for (OcrStructuredDocument.Line line : lines) {
            if (line == null) {
                continue;
            }
            Matcher matcher = pattern.matcher(OcrTextCleaner.normalize(line.text()));
            if (matcher.find()) {
                return new Value(matcher.group(), line);
            }
        }
        return null;
    }

    private record Value(String text, OcrStructuredDocument.Line line) {
    }
}