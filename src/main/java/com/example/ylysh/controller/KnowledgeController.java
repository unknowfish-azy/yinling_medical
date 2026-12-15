package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.KnowledgeGap;
import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.KnowledgeGapService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 护理知识库查询与缺口治理。
 * <p>
 * 家属端只读检索（带来源，便于家属判断这句话的出处）；
 * 缺口中心放在 /api/admin 下，属于平台运营动作，普通账号看不到。
 */
@RestController
@RequiredArgsConstructor
public class KnowledgeController {

    private final CareKnowledgeService knowledgeService;
    private final KnowledgeGapService gapService;

    /** 家属端 / 智能体检索：返回条目正文与来源信息 */
    @GetMapping("/api/knowledge/search")
    public Result<Map<String, Object>> search(@RequestParam("q") String query,
                                             @RequestParam(value = "limit", defaultValue = "3") int limit) {
        List<Map<String, Object>> hits = knowledgeService.search(query, limit, "knowledge_api", null, null);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("query", query);
        data.put("hits", hits);
        data.put("hitCount", hits.size());
        if (hits.isEmpty()) {
            data.put("hint", "知识库暂未收录该问题，已记入待补清单；涉及用药调整请咨询医生。");
        }
        return Result.ok(data);
    }

    /** 知识库自检：条目数、分类分布、最近复核时间 */
    @GetMapping("/api/knowledge/stats")
    public Result<Map<String, Object>> stats() {
        return Result.ok(knowledgeService.stats());
    }

    /** 平台运营：按频次排序的高频知识缺口 */
    @GetMapping("/api/admin/knowledge/gaps")
    public Result<Map<String, Object>> gaps(@RequestParam(value = "days", defaultValue = "30") int days,
                                            @RequestParam(value = "limit", defaultValue = "20") int limit) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("total", gapService.count(days));
        data.put("items", gapService.top(days, limit));
        data.put("hint", "「hits」是该类问题被问到的次数，优先补 hits 最高的那一类；"
                + "bestScore 越低说明越没有相关知识。");
        return Result.ok(data);
    }

    /** 缺口中心统计：总量、状态分布、类目分布、待处理数 */
    @GetMapping("/api/admin/knowledge/gaps/stats")
    public Result<Map<String, Object>> gapStats(@RequestParam(value = "days", defaultValue = "30") int days) {
        return Result.ok(gapService.stats(days));
    }

    /** 缺口明细：按状态/类目筛选，按时间倒序 */
    @GetMapping("/api/admin/knowledge/gaps/items")
    public Result<Map<String, Object>> gapItems(@RequestParam(value = "days", defaultValue = "30") int days,
                                                @RequestParam(value = "status", required = false) String status,
                                                @RequestParam(value = "category", required = false) String category,
                                                @RequestParam(value = "limit", defaultValue = "50") int limit) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("days", days);
        data.put("total", gapService.count(days));
        data.put("items", gapService.list(days, status, category, limit));
        return Result.ok(data);
    }

    /** 单条缺口状态流转 */
    @PostMapping("/api/admin/knowledge/gaps/{id}/status")
    public Result<Void> changeStatus(@PathVariable Long id, @RequestBody GapStatusRequest request) {
        gapService.updateStatus(id, request.getStatus(), UserContext.getUserId(), request.getNote());
        return Result.ok();
    }

    /** 按归一化问法批量闭环：聚合视图里一类缺口对应多行，一次性流转 */
    @PostMapping("/api/admin/knowledge/gaps/batch-status")
    public Result<Map<String, Object>> batchStatus(@RequestBody GapBatchStatusRequest request) {
        int rows = gapService.batchStatus(request.getNormalized(), request.getStatus(),
                UserContext.getUserId(), request.getNote());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("normalized", request.getNormalized());
        data.put("status", request.getStatus());
        data.put("updated", rows);
        return Result.ok(data);
    }

    @lombok.Data
    public static class GapStatusRequest {
        /** OPEN / IN_PROGRESS / RESOLVED / IGNORED */
        private String status;
        /** 处理说明 */
        private String note;
    }

    @lombok.Data
    public static class GapBatchStatusRequest {
        /** 归一化问法，命中聚合视图的一整类 */
        private String normalized;
        /** OPEN / IN_PROGRESS / RESOLVED / IGNORED */
        private String status;
        /** 处理说明 */
        private String note;
    }
}
