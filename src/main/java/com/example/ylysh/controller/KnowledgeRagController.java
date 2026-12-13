package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphStore;
import com.example.ylysh.service.rag.KnowledgeVectorStore;
import com.example.ylysh.service.rag.RagAnswerService;
import com.example.ylysh.service.rag.RagMetrics;
import com.example.ylysh.service.rag.RagTraceStore;
import com.example.ylysh.service.rag.sag2.Sag2IndexBuilder;
import com.example.ylysh.service.rag.sag2.Sag2Properties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RAG 知识问答与索引运维。
 * <p>
 * {@code /api/knowledge/ask} 面向家属端：一次调用走完规划、召回、校验、生成、溯源五步，
 * 响应里带检索决策、图谱证据与耗时；{@code /api/admin/knowledge/rag/**} 只对管理员开放
 * （由 AuthInterceptor 统一拦截），提供向量索引、图谱自检、链路指标与决策轨迹。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class KnowledgeRagController {

    /** 问题长度上限：过长问题既浪费 embedding 也更容易召回噪声 */
    private static final int MAX_QUESTION_CHARS = 200;

    private final RagAnswerService ragAnswerService;
    private final KnowledgeVectorStore vectorStore;
    private final RagMetrics metrics;
    private final CareKnowledgeService careKnowledgeService;
    private final KnowledgeGraphStore graphStore;
    private final RagTraceStore traceStore;

    /** SAG2 索引构建器；可选注入，仅用于状态接口暴露索引规模 */
    @Autowired(required = false)
    private Sag2IndexBuilder sag2IndexBuilder;

    /** SAG2 配置；可选注入 */
    @Autowired(required = false)
    private Sag2Properties sag2Properties;

    /** 基于知识库作答，答案末尾附参考来源，响应带检索决策与图谱关联 */
    @PostMapping("/api/knowledge/ask")
    public Result<Map<String, Object>> ask(@RequestBody(required = false) Map<String, Object> body) {
        String question = body == null ? "" : String.valueOf(body.getOrDefault("question", "")).trim();
        if (question.isEmpty()) {
            return Result.fail("请输入问题");
        }
        if (question.length() > MAX_QUESTION_CHARS) {
            return Result.fail("问题最长 " + MAX_QUESTION_CHARS + " 字");
        }
        Object channelValue = body == null ? null : body.get("channel");
        String channel = channelValue == null ? null : String.valueOf(channelValue).trim();
        if (channel != null && !channel.isEmpty() && !channel.matches("(?i)auto|sag2|vector")) {
            return Result.fail("channel 仅支持 auto / sag2 / vector");
        }
        Long userId = UserContext.getUserId();
        // 未显式指定通道时走原 3 参接口（内部按配置默认），保持既有调用方式与测试桩不变
        RagAnswerService.RagAnswer answer = (channel == null || channel.isBlank())
                ? ragAnswerService.answer(question, null, userId)
                : ragAnswerService.answer(question, null, userId, channel);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("answer", answer.answer());
        data.put("tier", answer.tier());
        data.put("citations", answer.citations());
        data.put("chunks", answer.chunks());
        data.put("fromLlm", answer.fromLlm());
        data.put("grounded", answer.grounded());
        data.put("latencyMs", answer.latencyMs());
        data.put("entities", answer.entities());
        data.put("relations", answer.relations());
        data.put("paths", answer.paths());
        data.put("retrieval", answer.retrieval());
        return Result.ok(data);
    }

    /** 索引与图谱状态 + 链路指标（幻觉率/匹配度/延迟/检索决策） */
    @GetMapping("/api/admin/knowledge/rag/stats")
    public Result<Map<String, Object>> stats() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("index", vectorStore.stats());
        data.put("graph", graphStore.stats());
        data.put("metrics", metrics.snapshot());
        if (sag2Properties != null) {
            Map<String, Object> sag2 = new LinkedHashMap<>();
            sag2.put("enabled", sag2Properties.isEnabled());
            sag2.put("channel", sag2Properties.getChannel());
            sag2.put("indexPath", sag2Properties.getIndexPath());
            sag2.put("topK", sag2Properties.getTopK());
            sag2.put("adaptive", sag2Properties.getAdaptive().isEnabled());
            if (sag2IndexBuilder != null) {
                try {
                    sag2.put("indexChunks", sag2IndexBuilder.count());
                } catch (Exception e) {
                    sag2.put("indexChunks", -1);
                }
            }
            data.put("sag2", sag2);
        }
        return Result.ok(data);
    }

    /** 重建向量索引：切片 → 向量转换 → 入库，未变更切片复用旧向量 */
    @PostMapping("/api/admin/knowledge/rag/rebuild")
    public Result<Map<String, Object>> rebuild() {
        long start = System.currentTimeMillis();
        KnowledgeVectorStore.BuildReport report = vectorStore.rebuild(careKnowledgeService.library());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("chunks", report.chunks());
        data.put("embedded", report.embedded());
        data.put("reused", report.reused());
        data.put("embeddingModel", report.embeddingModel());
        data.put("vectorReady", report.vectorReady());
        data.put("elapsedMs", System.currentTimeMillis() - start);
        log.info("知识库向量索引手动重建完成：{}", data);
        return Result.ok(data);
    }

    /** 近期检索决策轨迹：跳过/检索/改写/不足及校验指标，供运营复盘 */
    @GetMapping("/api/admin/knowledge/rag/traces")
    public Result<Map<String, Object>> traces(@RequestParam(value = "limit", defaultValue = "20") int limit) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("limit", Math.max(1, Math.min(limit, 100)));
        data.put("items", traceStore.recent(limit));
        return Result.ok(data);
    }
}
