package com.example.ylysh.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用药护理知识库（轻量 RAG）。
 * <p>
 * 知识条目来自 classpath:knowledge/care-knowledge.md，按二级标题切块；
 * 检索使用「查询二元组 + 标题加权」的轻量打分，不依赖外部向量库，离线可演示。
 */
@Slf4j
@Service
public class CareKnowledgeService {

    private static final int TITLE_WEIGHT = 8;
    private static final int CONTENT_WEIGHT = 2;
    private static final int FULL_MATCH_BONUS = 10;
    private static final int MIN_SCORE = 2;

    private final List<Entry> entries = loadEntries();

    /**
     * 检索最相关的知识条目。
     */
    public List<Map<String, Object>> search(String query, int limit) {
        String normalized = normalize(query);
        if (normalized.length() < 2) {
            return List.of();
        }
        List<String> grams = bigrams(normalized);
        List<ScoredEntry> scored = new ArrayList<>();
        for (Entry entry : entries) {
            int score = 0;
            if (entry.title().contains(normalized)) {
                score += FULL_MATCH_BONUS;
            }
            if (entry.content().contains(normalized)) {
                score += FULL_MATCH_BONUS;
            }
            for (String gram : grams) {
                if (entry.title().contains(gram)) {
                    score += TITLE_WEIGHT;
                }
                if (entry.content().contains(gram)) {
                    score += CONTENT_WEIGHT;
                }
            }
            if (score >= MIN_SCORE) {
                scored.add(new ScoredEntry(entry, score));
            }
        }
        scored.sort(Comparator.comparingInt(ScoredEntry::score).reversed());
        int size = Math.min(Math.max(limit, 1), 5);
        List<Map<String, Object>> result = new ArrayList<>();
        for (ScoredEntry item : scored.stream().limit(size).toList()) {
            Map<String, Object> hit = new LinkedHashMap<>();
            hit.put("title", item.entry().title());
            hit.put("content", item.entry().content());
            hit.put("score", item.score());
            result.add(hit);
        }
        return result;
    }

    private List<Entry> loadEntries() {
        ClassPathResource resource = new ClassPathResource("knowledge/care-knowledge.md");
        if (!resource.exists()) {
            log.warn("护理知识库文件不存在：knowledge/care-knowledge.md");
            return List.of();
        }
        try (InputStream input = resource.getInputStream()) {
            String text = StreamUtils.copyToString(input, StandardCharsets.UTF_8);
            List<Entry> loaded = new ArrayList<>();
            for (String block : text.split("(?m)^##\\s+")) {
                String trimmed = block.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                int lineEnd = trimmed.indexOf('\n');
                String title = lineEnd < 0 ? trimmed : trimmed.substring(0, lineEnd).trim();
                String content = lineEnd < 0 ? "" : trimmed.substring(lineEnd + 1).trim();
                if (!title.isEmpty() && !content.isEmpty()) {
                    loaded.add(new Entry(title, content));
                }
            }
            log.info("护理知识库加载完成，共 {} 条", loaded.size());
            return List.copyOf(loaded);
        } catch (IOException e) {
            log.warn("护理知识库加载失败：{}", e.getMessage());
            return List.of();
        }
    }

    private String normalize(String query) {
        if (query == null) {
            return "";
        }
        return query.replaceAll("[\\s\\p{Punct}，。？！、；：“”‘’（）《》]", "");
    }

    private List<String> bigrams(String text) {
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i + 2 <= text.length(); i++) {
            grams.add(text.substring(i, i + 2));
        }
        return new ArrayList<>(grams);
    }

    private record Entry(String title, String content) {
    }

    private record ScoredEntry(Entry entry, int score) {
    }
}
