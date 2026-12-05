package com.example.ylysh.service.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 知识条目索引：按条目标题维护「用户可能怎么问」。
 * <p>
 * 知识正文仍以 {@code care-knowledge.md} 为准，这里只补两类检索信号：
 * <ol>
 *   <li><b>相关问题</b>：标题是书面语，用户多用口语提问；把同一主题的常见问法挂在条目下，
 *       检索时按整句相似度加分，比只靠二元组更稳；</li>
 *   <li><b>扩展关键词</b>：由 {@link KnowledgeLexicon} 的术语映射按标签归并生成，
 *       解决「褥疮/压疮/压力性损伤」这类同义不同词。</li>
 * </ol>
 * 索引缺失或格式错误时静默退回标题 + 标签，不影响知识库可用性。
 */
@Slf4j
public final class KnowledgeIndex {

    public record Entry(String title, List<String> questions) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String version;
    private final Map<String, Entry> entries;
    private final List<String> warnings;

    private KnowledgeIndex(String version, Map<String, Entry> entries, List<String> warnings) {
        this.version = version;
        this.entries = Collections.unmodifiableMap(entries);
        this.warnings = Collections.unmodifiableList(warnings);
    }

    public static KnowledgeIndex empty() {
        return new KnowledgeIndex("none", Map.of(), List.of());
    }

    public static KnowledgeIndex load(String location) {
        Resource resource = resolve(location);
        if (resource == null || !resource.exists()) {
            log.warn("知识条目索引不存在，退回首标题与标签检索：{}", location);
            return empty();
        }
        try (InputStream input = resource.getInputStream()) {
            KnowledgeIndex index = parse(MAPPER.readTree(input));
            for (String warning : index.warnings()) {
                log.warn("知识索引告警：{}", warning);
            }
            log.info("知识条目索引加载完成：version={} 条目={}", index.version(), index.entries().size());
            return index;
        } catch (Exception e) {
            log.warn("知识条目索引解析失败，退回首标题与标签检索：{}", e.getMessage());
            return empty();
        }
    }

    public static KnowledgeIndex parse(JsonNode root) {
        List<String> warnings = new ArrayList<>();
        String version = root.path("version").asText("external");
        Map<String, Entry> entries = new LinkedHashMap<>();
        JsonNode array = root.path("entries");
        if (array.isArray()) {
            for (JsonNode item : array) {
                String title = item.path("title").asText("").trim();
                if (title.isEmpty()) {
                    warnings.add("索引条目缺少 title，已跳过");
                    continue;
                }
                if (entries.containsKey(title)) {
                    warnings.add("索引条目重复「" + title + "」，保留首条");
                    continue;
                }
                Set<String> questions = new LinkedHashSet<>();
                for (JsonNode question : item.path("questions")) {
                    String text = question.asText("").trim();
                    if (text.length() >= 2) {
                        questions.add(text);
                    }
                }
                if (questions.isEmpty()) {
                    warnings.add("索引条目「" + title + "」没有相关问题，已跳过");
                    continue;
                }
                entries.put(title, new Entry(title, List.copyOf(questions)));
            }
        }
        return new KnowledgeIndex(version, entries, warnings);
    }

    public Entry find(String title) {
        return title == null ? null : entries.get(title.trim());
    }

    public String version() {
        return version;
    }

    public Map<String, Entry> entries() {
        return entries;
    }

    public int size() {
        return entries.size();
    }

    public int questionCount() {
        return entries.values().stream().mapToInt(entry -> entry.questions().size()).sum();
    }

    public List<String> warnings() {
        return warnings;
    }

    private static Resource resolve(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        if (location.startsWith("classpath:")) {
            return new ClassPathResource(location.substring("classpath:".length()));
        }
        return new FileSystemResource(location);
    }
}