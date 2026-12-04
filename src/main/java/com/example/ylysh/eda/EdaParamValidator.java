package com.example.ylysh.eda;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 参数与返回校验（纯函数，无框架依赖，便于单测）。
 * <p>
 * 未知参数一律拒绝：大模型多给的字段往往是臆造的限制条件，
 * 静默丢弃会让结果看起来"听话"，实际执行的是另一件事。
 */
public final class EdaParamValidator {

    private static final int MAX_STRING_LENGTH = 200;

    private EdaParamValidator() {
    }

    /**
     * 按工具声明的 schema 清洗参数。
     *
     * @return 清洗后的参数，数值字符串会转成数值
     * @throws EdaPlanException 参数未声明或类型不符
     */
    public static Map<String, Object> sanitize(EdaToolSpec spec, Map<String, Object> params) {
        Map<String, Object> clean = new LinkedHashMap<>();
        if (params == null || params.isEmpty()) {
            return clean;
        }
        Map<String, Object> schema = spec.parameters();
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            String key = entry.getKey();
            if (!schema.containsKey(key)) {
                throw new EdaPlanException(EdaErrorCode.INVALID_INPUT,
                        "工具 " + spec.name() + " 不支持参数 " + key);
            }
            clean.put(key, coerce(spec, key, entry.getValue(), schema.get(key)));
        }
        return clean;
    }

    private static Object coerce(EdaToolSpec spec, String key, Object value, Object schemaNode) {
        if (value == null) {
            return null;
        }
        String type = "string";
        if (schemaNode instanceof Map<?, ?> node && node.get("type") != null) {
            type = String.valueOf(node.get("type"));
        }
        switch (type) {
            case "integer", "number" -> {
                boolean integer = "integer".equals(type);
                if (value instanceof Number number) {
                    // 注意：不要写成三元表达式，int/double 会被整体提升成 double
                    if (integer) {
                        return number.intValue();
                    }
                    return number.doubleValue();
                }
                String text = String.valueOf(value).trim();
                try {
                    if (integer) {
                        return Integer.valueOf(text);
                    }
                    return Double.valueOf(text);
                } catch (NumberFormatException e) {
                    throw new EdaPlanException(EdaErrorCode.INVALID_INPUT,
                            "参数 " + key + " 需要数字，实际为 " + value);
                }
            }
            case "boolean" -> {
                if (value instanceof Boolean bool) {
                    return bool;
                }
                String text = String.valueOf(value).trim();
                if ("true".equalsIgnoreCase(text) || "false".equalsIgnoreCase(text)) {
                    return Boolean.valueOf(text);
                }
                throw new EdaPlanException(EdaErrorCode.INVALID_INPUT, "参数 " + key + " 需要布尔值");
            }
            default -> {
                String text = String.valueOf(value).trim();
                if (text.length() > MAX_STRING_LENGTH) {
                    throw new EdaPlanException(EdaErrorCode.INVALID_INPUT, "参数 " + key + " 过长");
                }
                return text;
            }
        }
    }

    /**
     * 返回校验：只认 {@code summary + data} 契约，空摘要视为失败。
     */
    public static void validateResult(EdaToolSpec spec, Map<String, Object> result) {
        if (result == null || result.isEmpty()) {
            throw new EdaPlanException(EdaErrorCode.TOOL_FAILED, "工具 " + spec.name() + " 返回为空");
        }
        Object summary = result.get("summary");
        if (!(summary instanceof String text) || text.isBlank()) {
            throw new EdaPlanException(EdaErrorCode.TOOL_FAILED, "工具 " + spec.name() + " 未返回结论摘要");
        }
    }
}
