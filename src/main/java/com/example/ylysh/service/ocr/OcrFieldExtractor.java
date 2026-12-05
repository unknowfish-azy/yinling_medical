package com.example.ylysh.service.ocr;

import com.example.ylysh.service.OcrTextMatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 关键信息抽取：按文档类型把文字行映射为带标签、置信度与坐标的字段。
 * 规则优先、可解释；抽不到就不输出，交由上层决定是否进入人工确认。
 */
public final class OcrFieldExtractor {

    private static final Pattern DATE = Pattern.compile(
            "\\d{4}\\s*[年./-]\\s*\\d{1,2}(?:\\s*[月./-]\\s*\\d{1,2}\\s*日?)?");
    private static final Pattern APPROVAL = Pattern.compile("国药准字[A-Za-z]?\\d{8,}");
    private static final Pattern SPEC = Pattern.compile(
            "\\d+(?:\\.\\d+)?\\s*(?:mg|g|ml|μg|ug|毫克|克|毫升)"
                    + "(?:\\s*[×xX*]\\s*\\d+\\s*(?:片|粒|袋|支|丸|盒))?");
    private static final Pattern BATCH = Pattern.compile(
            "(?:批号|生产批号)\\s*[:：]?\\s*([A-Za-z0-9-]{4,20})");
    private static final Pattern EXPIRY = Pattern.compile(
            "(?:有效期至|有效期|失效期)\\s*[:：]?\\s*(" + DATE.pattern() + ")");
    private static final Pattern DOSAGE_FORM = Pattern.compile(
            "片剂|分散片|缓释片|控释片|肠溶片|咀嚼片|泡腾片|含片|胶囊|颗粒|口服液|糖浆|软膏|乳膏|"
                    + "凝胶|喷雾剂|气雾剂|滴眼液|滴耳液|滴鼻液|注射液|粉针剂|粉针|栓剂|散剂|贴剂|贴膏|"
                    + "膜剂|洗剂|酊剂|混悬液|干混悬剂|滴剂|合剂|溶液|胶浆|茶剂");
    private static final Pattern ID_NUMBER = Pattern.compile("\\d{17}[\\dXx]");
    private static final Pattern AMOUNT = Pattern.compile(
            "(?:价税合计|合计金额|合计|金额)\\s*[:：]?\\s*[¥￥]?\\s*([\\d,]+(?:\\.\\d{1,2})?)");
    private static final Pattern INVOICE_CODE = Pattern.compile(
            "发票代码\\s*[:：]?\\s*(\\d{10,12})");
    private static final Pattern INVOICE_NUMBER = Pattern.compile(
            "发票号码\\s*[:：]?\\s*(\\d{8,20})");
    private static final Pattern TAX_NUMBER = Pattern.compile(
            "(?:纳税人识别号|税号)\\s*[:：]?\\s*([A-Za-z0-9]{15,20})");

    private static final List<String> DRUG_NOISE = List.of(
            "国药准字", "批准文号", "规格", "生产日期", "有效期", "贮藏", "用法用量",
            "生产企业", "有限公司", "地址", "电话", "成分", "性状", "适应症", "功能主治",
            "不良反应", "禁忌", "注意事项", "包装", "批号", "说明书", "请仔细阅读",
            "执行标准", "OTC", "非处方", "运动员慎用", "孕妇");

    private OcrFieldExtractor() {
    }

    public static List<OcrStructuredDocument.Field> extract(
            String documentType, List<OcrStructuredDocument.Line> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        return switch (documentType) {
            case OcrDocumentClassifier.DRUG_BOX -> drugFields(lines);
            case OcrDocumentClassifier.ID_CARD -> idFields(lines);
            case OcrDocumentClassifier.RECEIPT -> receiptFields(lines);
            case OcrDocumentClassifier.DOCUMENT -> documentFields(lines);
            default -> List.of();
        };
    }

    private static List<OcrStructuredDocument.Field> drugFields(List<OcrStructuredDocument.Line> lines) {
        List<OcrStructuredDocument.Field> fields = new ArrayList<>();
        String joined = join(lines);

        Value name = labeled(lines, "药品名称", "通用名称", "商品名称");
        if (name == null) {
            name = bestDrugName(lines);
        }
        add(fields, "drug_name", "药品名称", name, OcrTextCleaner::drugName, true);

        Matcher spec = SPEC.matcher(joined);
        if (spec.find()) {
            add(fields, "specification", "规格", new Value(spec.group(), lineOf(lines, spec.group())),
                    OcrTextCleaner::specification, true);
        }
        Matcher approval = APPROVAL.matcher(joined);
        if (approval.find()) {
            add(fields, "approval_number", "批准文号",
                    new Value(approval.group(), lineOf(lines, approval.group())),
                    OcrTextCleaner::approvalNumber, true);
        }
        Value manufacturer = manufacturer(lines);
        add(fields, "manufacturer", "生产企业", manufacturer, OcrTextCleaner::normalize, false);

        Matcher expiry = EXPIRY.matcher(joined);
        if (expiry.find()) {
            add(fields, "expiry_date", "有效期至",
                    new Value(expiry.group(1), lineOf(lines, expiry.group())), OcrTextCleaner::date, true);
        }
        Matcher batch = BATCH.matcher(joined);
        if (batch.find()) {
            add(fields, "batch_number", "批号",
                    new Value(batch.group(1), lineOf(lines, batch.group())), OcrTextCleaner::normalize, true);
        }
        Matcher form = DOSAGE_FORM.matcher(joined);
        if (form.find()) {
            add(fields, "dosage_form", "剂型",
                    new Value(form.group(), lineOf(lines, form.group())), OcrTextCleaner::normalize, true);
        }
        Value usage = labeled(lines, "用法用量");
        if (usage == null) {
            usage = firstLineContaining(lines, "口服", "每日", "每次");
        }
        add(fields, "usage", "用法用量", usage, OcrTextCleaner::normalize, false);
        return fields;
    }

    private static List<OcrStructuredDocument.Field> idFields(List<OcrStructuredDocument.Line> lines) {
        List<OcrStructuredDocument.Field> fields = new ArrayList<>();
        String joined = join(lines);

        Value id = null;
        Matcher idMatcher = ID_NUMBER.matcher(joined);
        if (idMatcher.find()) {
            id = new Value(idMatcher.group(), lineOf(lines, idMatcher.group()));
        }

        Value name = labeled(lines, "姓名");
        if (name == null) {
            name = firstHanName(lines);
        }
        add(fields, "name", "姓名", name, OcrTextCleaner::normalize, false);

        Value gender = labeled(lines, "性别");
        if (gender == null && id != null) {
            char digit = id.text().charAt(16);
            gender = new Value((digit - '0') % 2 == 1 ? "男" : "女", id.line());
        }
        add(fields, "gender", "性别", gender, OcrTextCleaner::normalize, false);

        Value ethnicity = labeled(lines, "民族");
        add(fields, "ethnicity", "民族", ethnicity, OcrTextCleaner::normalize, false);

        Value birth = labeled(lines, "出生");
        if (birth == null && id != null) {
            String digits = id.text().substring(6, 14);
            birth = new Value(digits.substring(0, 4) + "-" + digits.substring(4, 6) + "-"
                    + digits.substring(6, 8), id.line());
        }
        add(fields, "birth_date", "出生日期", birth, OcrTextCleaner::date, birth != null && id != null);

        add(fields, "address", "住址", labeled(lines, "住址"), OcrTextCleaner::normalize, false);
        add(fields, "id_number", "身份证号", id, OcrTextCleaner::idNumber, true);
        add(fields, "issuing_authority", "签发机关", labeled(lines, "签发机关"),
                OcrTextCleaner::normalize, false);
        add(fields, "valid_period", "有效期限", labeled(lines, "有效期限"),
                OcrTextCleaner::normalize, false);
        return fields;
    }

    private static List<OcrStructuredDocument.Field> receiptFields(
            List<OcrStructuredDocument.Line> lines) {
        List<OcrStructuredDocument.Field> fields = new ArrayList<>();
        String joined = join(lines);

        addMatch(fields, "invoice_code", "发票代码", INVOICE_CODE, joined, lines, 1,
                OcrTextCleaner::normalize);
        addMatch(fields, "invoice_number", "发票号码", INVOICE_NUMBER, joined, lines, 1,
                OcrTextCleaner::normalize);
        addMatch(fields, "tax_number", "税号", TAX_NUMBER, joined, lines, 1,
                OcrTextCleaner::normalize);
        addMatch(fields, "amount", "价税合计", AMOUNT, joined, lines, 1, OcrTextCleaner::amount);

        Value date = labeled(lines, "开票日期");
        if (date == null) {
            Matcher matcher = DATE.matcher(joined);
            if (matcher.find()) {
                date = new Value(matcher.group(), lineOf(lines, matcher.group()));
            }
        }
        add(fields, "date", "开票日期", date, OcrTextCleaner::date, true);

        add(fields, "buyer", "购买方", labeled(lines, "购买方名称", "购买方"),
                OcrTextCleaner::normalize, false);
        add(fields, "seller", "销售方", labeled(lines, "销售方名称", "销售方"),
                OcrTextCleaner::normalize, false);
        return fields;
    }

    private static List<OcrStructuredDocument.Field> documentFields(
            List<OcrStructuredDocument.Line> lines) {
        List<OcrStructuredDocument.Field> fields = new ArrayList<>();
        OcrStructuredDocument.Line titleLine = lines.stream()
                .filter(line -> {
                    String text = line.text();
                    return text.length() >= 4 && text.length() <= 40
                            && !text.contains("：") && !text.contains(":")
                            && !DATE.matcher(text).find()
                            && !text.matches("^第\\s*\\d+\\s*页$");
                })
                .findFirst().orElse(null);
        if (titleLine != null) {
            fields.add(field("title", "标题", titleLine.text(), titleLine.text(), false, titleLine));
        }

        OcrStructuredDocument.Line dateLine = lines.stream()
                .filter(line -> DATE.matcher(line.text()).find()).findFirst().orElse(null);
        if (dateLine != null) {
            Matcher matcher = DATE.matcher(dateLine.text());
            String raw = matcher.find() ? matcher.group() : dateLine.text();
            fields.add(field("date", "日期", raw, OcrTextCleaner.date(raw), true, dateLine));
        }

        Value signature = labeled(lines, "签字", "签名", "盖章");
        add(fields, "signature", "签字/盖章", signature, OcrTextCleaner::normalize, false);
        return fields;
    }

    private static Value bestDrugName(List<OcrStructuredDocument.Line> lines) {
        Value best = null;
        double bestScore = -1;
        for (OcrStructuredDocument.Line line : lines) {
            String text = OcrTextCleaner.normalize(line.text());
            if (isDrugNoise(text)) {
                continue;
            }
            boolean hasForm = DOSAGE_FORM.matcher(text).find();
            if (!hasForm) {
                continue;
            }
            double score = line.confidence() + 5
                    + (text.length() <= 16 ? 1 : 0)
                    - (text.matches(".*\\d.*") ? 1.5 : 0);
            if (score > bestScore) {
                bestScore = score;
                best = new Value(text, line);
            }
        }
        if (best != null) {
            return best;
        }
        for (OcrStructuredDocument.Line line : lines) {
            String text = OcrTextCleaner.normalize(line.text());
            int han = OcrTextMatcher.hanCount(text);
            if (han < 2 || han > 12 || text.matches(".*\\d.*") || isDrugNoise(text)) {
                continue;
            }
            return new Value(text, line);
        }
        return null;
    }

    private static Value manufacturer(List<OcrStructuredDocument.Line> lines) {
        for (OcrStructuredDocument.Line line : lines) {
            String text = OcrTextCleaner.normalize(line.text());
            if (text.contains("地址") || text.contains("电话")) {
                continue;
            }
            if (text.contains("生产企业") || text.contains("生产厂家")
                    || text.contains("有限公司") || text.contains("制药")
                    || text.contains("药业") || text.contains("药厂")) {
                String value = text.replaceAll("^(生产企业|生产厂家)\\s*[:：]?\\s*", "");
                return new Value(value, line);
            }
        }
        return null;
    }

    private static Value firstHanName(List<OcrStructuredDocument.Line> lines) {
        for (OcrStructuredDocument.Line line : lines) {
            String text = OcrTextCleaner.normalize(line.text());
            if (text.matches("[\\u4e00-\\u9fa5·]{2,4}")
                    && !text.contains("住址") && !text.contains("签发") && !text.contains("有效")) {
                return new Value(text, line);
            }
        }
        return null;
    }

    private static Value firstLineContaining(List<OcrStructuredDocument.Line> lines, String... words) {
        for (OcrStructuredDocument.Line line : lines) {
            String text = OcrTextCleaner.normalize(line.text());
            for (String word : words) {
                if (text.contains(word)) {
                    return new Value(text, line);
                }
            }
        }
        return null;
    }

    private static Value labeled(List<OcrStructuredDocument.Line> lines, String... labels) {
        for (int i = 0; i < lines.size(); i++) {
            List<String> next = i + 1 < lines.size() ? List.of(lines.get(i + 1).text()) : List.of();
            String value = OcrTextCleaner.labeled(lines.get(i).text(), next, labels);
            if (!value.isBlank()) {
                return new Value(value, lines.get(i));
            }
        }
        return null;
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

    private static void addMatch(List<OcrStructuredDocument.Field> fields, String key, String label,
                                 Pattern pattern, String joined,
                                 List<OcrStructuredDocument.Line> lines, int group,
                                 java.util.function.UnaryOperator<String> normalizer) {
        Matcher matcher = pattern.matcher(joined);
        if (!matcher.find()) {
            return;
        }
        String raw = matcher.group(group);
        OcrStructuredDocument.Line line = lineOf(lines, matcher.group());
        fields.add(field(key, label, raw, normalizer.apply(raw), true, line));
    }

    private static OcrStructuredDocument.Field field(String key, String label, String value,
                                                     String normalized, boolean strong,
                                                     OcrStructuredDocument.Line line) {
        double base = line == null ? 0.80 : line.confidence();
        double confidence = strong ? Math.max(base, 0.90) : Math.min(base, 0.85);
        confidence = Math.max(0, Math.min(0.99, Math.round(confidence * 100.0) / 100.0));
        return new OcrStructuredDocument.Field(
                key, label, value, normalized, confidence,
                line == null ? List.of() : line.blockIds(),
                line == null ? 0 : line.x(),
                line == null ? 0 : line.y(),
                line == null ? 0 : line.width(),
                line == null ? 0 : line.height());
    }

    private static OcrStructuredDocument.Line lineOf(
            List<OcrStructuredDocument.Line> lines, String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String needle = OcrTextCleaner.normalize(token);
        for (OcrStructuredDocument.Line line : lines) {
            if (OcrTextCleaner.normalize(line.text()).contains(needle)) {
                return line;
            }
        }
        return null;
    }

    private static boolean isDrugNoise(String text) {
        if (text.length() < 2) {
            return true;
        }
        for (String keyword : DRUG_NOISE) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static String join(List<OcrStructuredDocument.Line> lines) {
        return lines.stream().map(OcrStructuredDocument.Line::text)
                .reduce((left, right) -> left + "\n" + right).orElse("");
    }

    private record Value(String text, OcrStructuredDocument.Line line) {
    }
}