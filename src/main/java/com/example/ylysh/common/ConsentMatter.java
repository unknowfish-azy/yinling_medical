package com.example.ylysh.common;

/**
 * 同意事项。命名与 subject_consent.matter 落库值一致，避免枚举与字符串两套口径。
 * <p>
 * 当前落地 C-06 所需的 PRIVACY 与 LOCATION；PHOTO/MEDICATION/SERVICE 等规划事项
 * 在对应阶段按需扩展，扩展时保持全大写命名与落库值一致。
 */
public enum ConsentMatter {

    /** 隐私政策同意 */
    PRIVACY,
    /** 定位数据同意 */
    LOCATION;

    public static ConsentMatter parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
