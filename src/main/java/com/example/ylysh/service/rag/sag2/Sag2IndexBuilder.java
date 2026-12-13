package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.rag.RagChildChunk;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * SAG2 索引构建器：把 {@link CareKnowledgeService} 的知识切片灌入本地 SQLite FTS5 库。
 * <p>
 * 与既有向量通道共用同一份 {@code Entry} 数据与父子切片口径（{@code library()} + {@code childChunks()}），
 * 保证「进索引的内容」与「生成时看到的内容」一致。索引键与切片键一一对应，可重复 upsert 幂等。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Sag2IndexBuilder {

    /** 知识来源文档标识：增量更新的幂等键 */
    public static final String DOC_CARE_KNOWLEDGE = "care-knowledge";

    private final CareKnowledgeService careKnowledgeService;
    private final Sag2Properties properties;

    /**
     * 全量重建：清空后按当前知识库内容重建。用于首次建库与知识大版本更新。
     *
     * @return 建库统计（段落数、来源条目数、耗时毫秒）
     */
    public synchronized Sag2BuildStats rebuildAll() {
        long start = System.currentTimeMillis();
        List<Sag2Chunk> chunks = collect();
        try (Sag2IndexStore store = open()) {
            store.clear();
            for (Sag2Chunk chunk : chunks) {
                store.upsert(chunk);
            }
            store.setMeta("built_at", String.valueOf(System.currentTimeMillis()));
            store.setMeta("source_doc", DOC_CARE_KNOWLEDGE);
            store.setMeta("source_entries", String.valueOf(careKnowledgeService.stats()
                    .getOrDefault("entries", 0)));
            int count = store.count();
            log.info("SAG2 索引全量重建完成：{} 段（耗时 {}ms）", count, System.currentTimeMillis() - start);
            return new Sag2BuildStats(count, chunks.size(), System.currentTimeMillis() - start);
        }
    }

    /**
     * 增量更新：按来源文档键 upsert（键相同则覆盖并递增版本，不产生重复行）。
     */
    public synchronized Sag2BuildStats upsertKnowledge() {
        long start = System.currentTimeMillis();
        List<Sag2Chunk> chunks = collect();
        try (Sag2IndexStore store = open()) {
            store.removeByDocPath(DOC_CARE_KNOWLEDGE);
            for (Sag2Chunk chunk : chunks) {
                store.upsert(chunk);
            }
            store.setMeta("updated_at", String.valueOf(System.currentTimeMillis()));
            int count = store.count();
            log.info("SAG2 索引增量更新完成：{} 段（耗时 {}ms）", count, System.currentTimeMillis() - start);
            return new Sag2BuildStats(count, chunks.size(), System.currentTimeMillis() - start);
        }
    }

    /**
     * 移除某来源文档的全部索引（知识文档下线时调用）。
     */
    public synchronized int removeDoc(String docPath) {
        try (Sag2IndexStore store = open()) {
            int removed = store.removeByDocPath(docPath);
            log.info("SAG2 索引移除文档 {}：{} 段", docPath, removed);
            return removed;
        }
    }

    /** 当前索引段落数；索引库不存在时返回 0 */
    public synchronized int count() {
        try (Sag2IndexStore store = open()) {
            return store.count();
        }
    }

    /**
     * 确保索引存在：库文件缺失或为空时自动全量建库。
     *
     * @return 是否执行了建库
     */
    public synchronized boolean ensureIndexed() {
        try (Sag2IndexStore store = open()) {
            if (store.count() > 0) {
                return false;
            }
        }
        rebuildAll();
        return true;
    }

    private Sag2IndexStore open() {
        return new Sag2IndexStore(properties.resolveIndexPath().toString());
    }

    /** 收集知识切片：父块 + 子块，与向量通道口径一致 */
    private List<Sag2Chunk> collect() {
        List<KnowledgeChunk> parents = careKnowledgeService.library();
        List<RagChildChunk> children = careKnowledgeService.childChunks(parents);
        List<Sag2Chunk> chunks = new ArrayList<>(parents.size() + children.size());
        for (KnowledgeChunk parent : parents) {
            chunks.add(toSag2(parent.key(), parent.title(), parent.content()));
        }
        for (RagChildChunk child : children) {
            KnowledgeChunk body = child.chunk();
            // 子块复用父块标题：溯源与引用展示需要人可读的条目标题，而不是 question/title 这类字段名
            chunks.add(new Sag2Chunk(
                    RagChildChunk.childKey(child.parentKey(), child.field(), child.ordinal()),
                    Sag2IndexStore.sourceTypeKnowledge(),
                    body.key(),
                    body.title(),
                    child.text(),
                    DOC_CARE_KNOWLEDGE,
                    hash(child.text())));
        }
        return chunks;
    }

    private Sag2Chunk toSag2(String key, String title, String content) {
        String text = (title == null ? "" : title) + "。" + (content == null ? "" : content);
        return new Sag2Chunk(key, Sag2IndexStore.sourceTypeKnowledge(), key,
                title, content, DOC_CARE_KNOWLEDGE, hash(text));
    }

    private static String hash(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", e);
        }
    }

    public record Sag2BuildStats(int indexedChunks, int sourceChunks, long costMs) {
    }
}
