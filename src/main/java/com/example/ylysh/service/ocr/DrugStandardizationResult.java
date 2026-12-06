package com.example.ylysh.service.ocr;

/**
 * 药品标准化结果。
 * <p>
 * 只返回可解释的匹配结论：命中药品主数据或内置词典才算 {@link #STATUS_STANDARDIZED}，
 * 其余一律 {@link #STATUS_UNSTANDARDIZED}，不按相似度猜通用名。
 */
public record DrugStandardizationResult(
        String status,
        String query,
        String source,
        Long drugId,
        String genericName,
        String ingredient,
        String criticality) {

    public static final String STATUS_STANDARDIZED = "STANDARDIZED";
    public static final String STATUS_UNSTANDARDIZED = "UNSTANDARDIZED";

    public static final String SOURCE_DRUG_MASTER = "DRUG_MASTER";
    public static final String SOURCE_BUILTIN_CATALOG = "BUILTIN_CATALOG";
    public static final String SOURCE_NONE = "NONE";

    public boolean standardized() {
        return STATUS_STANDARDIZED.equals(status);
    }

    public static DrugStandardizationResult unstandardized(String query) {
        return new DrugStandardizationResult(
                STATUS_UNSTANDARDIZED, query, SOURCE_NONE, null, null, null, null);
    }
}