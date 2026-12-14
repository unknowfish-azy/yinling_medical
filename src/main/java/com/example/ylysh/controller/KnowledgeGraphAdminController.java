package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.knowledge.graph.GraphRetriever;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraph;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphReviewExporter;
import com.example.ylysh.service.knowledge.graph.KnowledgeGraphStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识图谱运维与验收接口（仅管理员，由 AuthInterceptor 统一拦截）。
 * <p>
 * {@code /stats} 看规模与版本，{@code /rebuild} 做增量重建，{@code /query} 用真实问题验收
 * 实体链接、关联边与证据路径；{@code /chunks} 只返回命中条目与链路，便于人工核对。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class KnowledgeGraphAdminController {

    private final KnowledgeGraphStore graphStore;
    private final GraphRetriever graphRetriever;
    private final CareKnowledgeService careKnowledgeService;
    private final KnowledgeGraphReviewExporter reviewExporter;

    /** 图谱自检：节点/边数量、关系分布、词表与抽取器版本、构建时间，以及 G5 检索期灰度观测 */
    @GetMapping("/api/admin/knowledge/graph/stats")
    public Result<Map<String, Object>> stats() {
        Map<String, Object> data = new LinkedHashMap<>(graphStore.stats());
        data.put("graphRetrieval", graphRetriever.stats());
        return Result.ok(data);
    }

    /**
     * G5/D1：运行时调整检索期灰度档位（0–100），立即生效，无需重启或重建图谱。
     * <p>操作人与目标档位写入审计日志；切换档位后如需按档统计覆盖率，再调用 {@code /stats/reset} 清零观测。
     */
    @PostMapping("/api/admin/knowledge/graph/config/retrieval-gray")
    public Result<Map<String, Object>> updateRetrievalGray(
            @RequestParam("percent") int percent) {
        try {
            int current = graphRetriever.updateRetrievalGray(percent);
            log.info("检索期灰度档位已由管理端热更新：operatorId={}, percent={}", UserContext.getUserId(), current);
            return Result.ok(graphRetriever.stats());
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** G5/D4：设置白名单账号（逗号分隔 userId），这些账号 100% 命中图通道，单独计数不混入对照 */
    @PostMapping("/api/admin/knowledge/graph/config/retrieval-whitelist")
    public Result<Map<String, Object>> updateRetrievalWhitelist(@RequestParam("userIds") String userIds) {
        List<Long> parsed = List.copyOf(graphRetriever.updateRetrievalWhitelist(userIds));
        log.info("检索期白名单账号已更新：operatorId={}, userIds={}", UserContext.getUserId(), parsed);
        Map<String, Object> data = new LinkedHashMap<>(graphRetriever.stats());
        data.put("userIds", parsed);
        return Result.ok(data);
    }

    /** G5/D4：设置排除账号（逗号分隔 userId），内部/测试账号不参与灰度对照且不计入观测 */
    @PostMapping("/api/admin/knowledge/graph/config/retrieval-exclude")
    public Result<Map<String, Object>> updateRetrievalExclude(@RequestParam("userIds") String userIds) {
        List<Long> parsed = List.copyOf(graphRetriever.updateRetrievalExclude(userIds));
        log.info("检索期排除账号已更新：operatorId={}, userIds={}", UserContext.getUserId(), parsed);
        Map<String, Object> data = new LinkedHashMap<>(graphRetriever.stats());
        data.put("userIds", parsed);
        return Result.ok(data);
    }

    /** G5/D5：清零检索期观测（切换档位后按档重新统计时调用），不影响构建期数据 */
    @PostMapping("/api/admin/knowledge/graph/stats/reset")
    public Result<Map<String, Object>> resetRetrievalStats() {
        graphRetriever.resetRetrievalStats();
        log.info("检索期灰度观测已由管理端清零：operatorId={}", UserContext.getUserId());
        return Result.ok(graphRetriever.stats());
    }

    /** 增量重建：未变更切片复用旧边，返回节点/边数与复用明细 */
    @PostMapping("/api/admin/knowledge/graph/rebuild")
    public Result<Map<String, Object>> rebuild(
            @RequestParam(value = "async", defaultValue = "false") boolean async) {
        if (async) {
            // 增强开启时单次构建可达数分钟，同步调用会顶到网关超时，故提供任务化入口
            String taskId = graphStore.rebuildAsync(careKnowledgeService.library());
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("taskId", taskId);
            data.put("state", "RUNNING");
            log.info("知识图谱异步重建已提交：{}", taskId);
            return Result.ok(data);
        }
        KnowledgeGraphStore.BuildReport report = graphStore.rebuild(careKnowledgeService.library());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("nodes", report.nodes());
        data.put("edges", report.edges());
        data.put("reusedChunks", report.reusedChunks());
        data.put("extractedChunks", report.extractedChunks());
        data.put("elapsedMs", report.elapsedMs());
        data.put("reused", report.reused());
        data.put("message", report.message());
        log.info("知识图谱手动重建完成：{}", data);
        return Result.ok(data);
    }

    /**
     * D14：清理模型补充的节点与边，用于关闭增强后的回滚。
     * <p>只删 {@code props.source=llm}，人工词表建的图不受影响；清理后立即重载，无需重启。
     */
    @DeleteMapping("/api/admin/knowledge/graph/llm")
    public Result<Map<String, Object>> clearLlmData() {
        int removed = graphStore.clearLlmData();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("removed", removed);
        data.put("nodes", graphStore.stats().get("nodes"));
        data.put("edges", graphStore.stats().get("edges"));
        log.info("模型增强数据已清理：{} 条", removed);
        return Result.ok(data);
    }

    /**
     * G3：待复核清单（JSON）。
     * <p>返回模型节点/边总量、待复核节点与边明细，供灰度期间人工抽查并统计误报率。
     */
    @GetMapping("/api/admin/knowledge/graph/review")
    public Result<Map<String, Object>> review() {
        KnowledgeGraphReviewExporter.ReviewReport report = reviewExporter.collect();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("llmNodes", report.llmNodes());
        data.put("llmEdges", report.llmEdges());
        data.put("pendingNodes", report.nodes().size());
        data.put("pendingEdges", report.edges().size());
        data.put("pendingCount", report.pendingCount());
        data.put("noEvidenceEdges", report.noEvidenceEdges());
        data.put("nodes", report.nodes());
        data.put("edges", report.edges());
        return Result.ok(data);
    }

    /** G3：待复核清单 CSV 导出，带 BOM 与下载头，便于医学内容专员用表格逐条核对 */
    @GetMapping(value = "/api/admin/knowledge/graph/review.csv", produces = "text/csv")
    public ResponseEntity<String> reviewCsv() {
        KnowledgeGraphReviewExporter.ReviewReport report = reviewExporter.collect();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"knowledge-graph-review.csv\"")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(reviewExporter.toCsv(report));
    }

    /** 异步重建任务状态：RUNNING / DONE / FAILED，DONE 时带构建报告 */
    @GetMapping("/api/admin/knowledge/graph/rebuild/{taskId}")
    public Result<Map<String, Object>> rebuildTask(@PathVariable("taskId") String taskId) {
        KnowledgeGraphStore.RebuildTask task = graphStore.task(taskId);
        if (task == null) {
            return Result.fail("重建任务不存在或已过期");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("taskId", task.id());
        data.put("state", task.state());
        data.put("startedAt", task.startedAt());
        data.put("finishedAt", task.finishedAt());
        data.put("error", task.error());
        if (task.report() != null) {
            KnowledgeGraphStore.BuildReport report = task.report();
            data.put("nodes", report.nodes());
            data.put("edges", report.edges());
            data.put("reusedChunks", report.reusedChunks());
            data.put("extractedChunks", report.extractedChunks());
            data.put("elapsedMs", report.elapsedMs());
            data.put("reused", report.reused());
            data.put("message", report.message());
        }
        return Result.ok(data);
    }

    /** 调试与验收：实体种子、关联边、完整路径与证据 */
    @GetMapping("/api/admin/knowledge/graph/query")
    public Result<Map<String, Object>> query(@RequestParam("q") String question,
                                             @RequestParam(value = "hops", defaultValue = "2") int hops,
                                             @RequestParam(value = "limit", defaultValue = "4") int limit) {
        if (question == null || question.trim().isEmpty()) {
            return Result.fail("请输入查询内容");
        }
        GraphRetriever.Result result = graphRetriever.search(question.trim(), limit, hops);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("question", question);
        data.put("hops", hops);
        data.put("seeds", seeds(result));
        data.put("relations", relations(result));
        data.put("paths", paths(result));
        data.put("chunks", chunks(result));
        data.put("pathCompleteness", result.pathCompleteness());
        data.put("expandedQuery", result.expandedQuery(question));
        return Result.ok(data);
    }

    /** 图谱命中的条目与路径（验收展示用，与 /query 的 chunks 字段一致） */
    @GetMapping("/api/admin/knowledge/graph/chunks")
    public Result<Map<String, Object>> chunks(@RequestParam("q") String question,
                                              @RequestParam(value = "hops", defaultValue = "2") int hops,
                                              @RequestParam(value = "limit", defaultValue = "4") int limit) {
        if (question == null || question.trim().isEmpty()) {
            return Result.fail("请输入查询内容");
        }
        GraphRetriever.Result result = graphRetriever.search(question.trim(), limit, hops);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("question", question);
        data.put("chunks", chunks(result));
        data.put("pathCompleteness", result.pathCompleteness());
        return Result.ok(data);
    }

    private List<Map<String, Object>> seeds(GraphRetriever.Result result) {
        List<Map<String, Object>> seeds = new ArrayList<>();
        for (GraphRetriever.Seed seed : result.seeds()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", seed.key());
            row.put("name", seed.name());
            row.put("type", seed.type());
            row.put("alias", seed.alias());
            row.put("weight", seed.weight());
            seeds.add(row);
        }
        return seeds;
    }

    private List<Map<String, Object>> relations(GraphRetriever.Result result) {
        List<Map<String, Object>> relations = new ArrayList<>();
        for (GraphRetriever.Relation relation : result.relations()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from", relation.from());
            row.put("relation", relation.relation());
            row.put("to", relation.to());
            row.put("weight", relation.weight());
            row.put("chunkKey", relation.evidence().chunkKey());
            row.put("chunkTitle", relation.evidence().chunkTitle());
            row.put("snippet", relation.evidence().snippet());
            relations.add(row);
        }
        return relations;
    }

    private List<Map<String, Object>> paths(GraphRetriever.Result result) {
        List<Map<String, Object>> paths = new ArrayList<>();
        for (GraphRetriever.Path path : result.paths()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("seeds", path.seeds());
            row.put("score", path.score());
            row.put("complete", path.complete());
            List<Map<String, Object>> steps = new ArrayList<>();
            for (GraphRetriever.Step step : path.steps()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("from", step.from());
                item.put("relation", step.relation());
                item.put("to", step.to());
                item.put("chunkKey", step.evidence().chunkKey());
                item.put("chunkTitle", step.evidence().chunkTitle());
                item.put("snippet", step.evidence().snippet());
                item.put("offsetStart", step.evidence().offsetStart());
                item.put("offsetEnd", step.evidence().offsetEnd());
                steps.add(item);
            }
            row.put("steps", steps);
            paths.add(row);
        }
        return paths;
    }

    private List<Map<String, Object>> chunks(GraphRetriever.Result result) {
        List<Map<String, Object>> chunks = new ArrayList<>();
        KnowledgeGraph graph = graphStore.graph();
        for (GraphRetriever.ScoredChunk scored : result.chunks()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("title", scored.chunk().title());
            row.put("score", scored.score());
            row.put("seedCount", scored.seedCount());
            row.put("matchedEntities", scored.matchedEntities());
            row.put("source", scored.chunk().source());
            row.put("reviewedAt", scored.chunk().reviewedAt());
            row.put("evidenceLevel", scored.chunk().evidenceLevel());
            row.put("paths", paths(scored.paths()));
            // 正文留在服务端：验收只核对标题、路径与证据片段，不把整条正文外泄
            row.put("contentLength", scored.chunk().content() == null ? 0 : scored.chunk().content().length());
            row.put("chunkPresent", graph.chunk(scored.chunk().key()) != null);
            chunks.add(row);
        }
        return chunks;
    }

    private List<Map<String, Object>> paths(List<GraphRetriever.Path> source) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (GraphRetriever.Path path : source) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("seeds", path.seeds());
            row.put("score", path.score());
            row.put("complete", path.complete());
            List<Map<String, Object>> steps = new ArrayList<>();
            for (GraphRetriever.Step step : path.steps()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("from", step.from());
                item.put("relation", step.relation());
                item.put("to", step.to());
                item.put("snippet", step.evidence().snippet());
                item.put("chunkKey", step.evidence().chunkKey());
                steps.add(item);
            }
            row.put("steps", steps);
            result.add(row);
        }
        return result;
    }
}
