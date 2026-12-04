package com.example.ylysh.kg;

/**
 * 用药知识的四个考查维度，与图谱里的边一一对应。
 * <p>
 * 维度不是为了好看：家属最容易错的是「餐前餐后」和「特殊人群慎用」这两类，
 * 拆开统计才看得出该补哪一块，而不是笼统给一个「正确率 62%」。
 */
public enum KnowledgeDimension {

    /** 给药时机：餐前/餐后/空腹/随餐 */
    TIMING("给药时机"),
    /** 药理类别：这药是干什么的 */
    CATEGORY("药物分类"),
    /** 特殊人群：肾/肝/高龄 */
    SPECIAL("特殊人群"),
    /** 相互作用：和什么同服有风险 */
    INTERACTION("相互作用");

    private final String label;

    KnowledgeDimension(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static KnowledgeDimension of(String name) {
        if (name == null) {
            return null;
        }
        for (KnowledgeDimension dimension : values()) {
            if (dimension.name().equalsIgnoreCase(name.trim())) {
                return dimension;
            }
        }
        return null;
    }
}
