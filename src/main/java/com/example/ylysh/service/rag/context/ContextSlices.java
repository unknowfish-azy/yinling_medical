package com.example.ylysh.service.rag.context;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 切片适配器：把 {@code RagAnswerService} 的命中 Map 与图谱结果转换为 {@link ContextSlice}。
 * <p>
 * 预留扩展点（P0 不接入主链路，仅提供转换能力）：后续在 {@code generate} 中以配置开关启用，
 * 即可用预算器替换现有 {@code MAX_CONTEXT_CHARS} 硬上限，关闭开关时行为与升级前完全一致。
 */
public final class ContextSlices {

    private ContextSlices() {
    }

    /** 单条命中 Map → 切片；{@code hit} 为 null 时返回 null，交由预算器记录 NULL_SLICE */
    public static ContextSlice fromHit(Map<String, Object> hit, double score) {
        if (hit == null) {
            return null;
        }
        boolean media = Boolean.TRUE.equals(hit.get("fromMedia"));
        String title = str(hit.get("title"));
        String content = str(hit.get("content"));
        if (media) {
            String metaLine = "媒体类型：" + str(hit.get("mediaLabel"))
                    + " ｜ 文件：" + str(hit.get("fileName"))
                    + " ｜ 定位：" + str(hit.get("locator"));
            return new ContextSlice(title, content, metaLine, SliceKind.MEDIA, score);
        }
        String metaLine = "来源：" + str(hit.get("source"))
                + " / " + str(hit.get("issuer"))
                + " ｜ 复核日期：" + str(hit.get("reviewedAt"))
                + " ｜ 证据等级：" + str(hit.get("evidenceLevel"));
        return new ContextSlice(title, content, metaLine, SliceKind.DOCUMENT, score);
    }

    /** 批量转换，保持顺序；入参可为 null */
    public static List<ContextSlice> fromHits(List<Map<String, Object>> hits) {
        List<ContextSlice> slices = new ArrayList<>();
        if (hits == null) {
            return slices;
        }
        for (Map<String, Object> hit : hits) {
            slices.add(fromHit(hit, 0));
        }
        return slices;
    }

    /** 图谱关联块：内容即整行文本，走独立图谱预算 */
    public static ContextSlice graph(String title, String entities) {
        return ContextSlice.graph(title, entities);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
