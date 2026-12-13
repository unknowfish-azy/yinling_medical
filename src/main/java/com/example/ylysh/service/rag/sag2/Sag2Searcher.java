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
        try (Sag2IndexStore store = new Sag2IndexStore(properties.getIndexPath())) {
            return store.search(query, limit);
        }
    }

    /** 默认配额（{@code care.sag2.top-n}）下的检索 */
    public List<Sag2IndexStore.Sag2Hit> search(String query) {
        return search(query, properties.getTopN());
    }
}
