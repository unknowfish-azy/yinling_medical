package com.example.ylysh.service.rag.sag2;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * SAG2 BM25 检索入口。
 * <p>
 * P0 只做单轮 BM25 粗召回；P1 在此之上叠加扩词、多跳与 JEV 相关性判定。
 * 每次检索独立打开索引库（SQLite WAL，读不阻塞写），避免长驻连接与构建过程互相影响。
 */
@Component
@RequiredArgsConstructor
public class Sag2Searcher {

    private final Sag2Properties properties;

    /** 单轮 BM25 检索，按相关度降序 */
    public List<Sag2IndexStore.Sag2Hit> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        try (Sag2IndexStore store = new Sag2IndexStore(properties.resolveIndexPath().toString())) {
            return store.search(query, limit);
        }
    }

    /**
     * 多片段混合检索（问题 + 扩词），片段分别切片后合并去重。
     * <p>扩词单独成段，避免与问题文本拼接后产生跨边界无效三元组。</p>
     */
    public List<Sag2IndexStore.Sag2Hit> searchSegments(List<String> segments, int limit) {
        if (segments == null || segments.isEmpty()) {
            return List.of();
        }
        try (Sag2IndexStore store = new Sag2IndexStore(properties.resolveIndexPath().toString())) {
            return store.searchSegments(segments, limit);
        }
    }

    /** 默认配额（{@code care.sag2.top-n}）下的检索 */
    public List<Sag2IndexStore.Sag2Hit> search(String query) {
        return search(query, properties.getTopN());
    }
}
