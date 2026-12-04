package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.kg.CareKnowledgeGraphService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 用药知识：图谱、测评、画像。
 * <p>
 * 面向家属与社区工作者（照顾者侧的用药素养），不进老人端——
 * 老人端只做「确认吃了没有」，再让他答用药知识题只会增加负担。
 */
@RestController
@RequestMapping("/api/kg")
@RequiredArgsConstructor
public class KnowledgeGraphController {

    private final CareKnowledgeGraphService service;

    /** 用药知识图谱（节点自带本人掌握度着色） */
    @GetMapping("/graph")
    public Result<Map<String, Object>> graph(
            @RequestParam(required = false) Integer drugLimit) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        return Result.ok(service.graph(userId, drugLimit));
    }

    /** 取一轮测评题（不下发答案）；dimension 专项补弱，exclude 避免与上一轮重复 */
    @GetMapping("/quiz")
    public Result<Map<String, Object>> quiz(
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String dimension,
            @RequestParam(required = false) String exclude) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        return Result.ok(service.quiz(userId, size, dimension, exclude));
    }

    /** 测评配置：各维度可出题量、近期正确率、待重练错题数 */
    @GetMapping("/quiz/meta")
    public Result<Map<String, Object>> quizMeta() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        return Result.ok(service.quizMeta(userId));
    }

    /** 提交答案：服务端重算标准答案判分并更新掌握度 */
    @PostMapping("/quiz/submit")
    public Result<Map<String, Object>> submit(@RequestBody SubmitRequest request) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        try {
            return Result.ok(service.submit(userId, request == null ? null : request.answers()));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 掌握度画像：维度雷达 + 14 天趋势 + 薄弱药品 + 覆盖率 */
    @GetMapping("/portrait")
    public Result<Map<String, Object>> portrait() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        return Result.ok(service.portrait(userId));
    }

    /** 错题本：答题流水按题目键现算解析，不维护第二份题库 */
    @GetMapping("/mistakes")
    public Result<Map<String, Object>> mistakes() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        return Result.ok(service.mistakes(userId));
    }

    /** 药品知识库列表：关键词 / 类别 / 掌握度筛选 + 排序分页 */
    @GetMapping("/drugs")
    public Result<Map<String, Object>> drugs(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String level,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        return Result.ok(service.drugList(userId, keyword, category, level, sort, page, size));
    }

    /** 单药知识卡：基础信息 + 掌握度 + 相互作用 + 慎用提示 + 同类药 */
    @GetMapping("/drugs/detail")
    public Result<Map<String, Object>> drugDetail(@RequestParam String name) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Result.fail("未登录");
        }
        try {
            return Result.ok(service.drugDetail(userId, name));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    public record SubmitRequest(List<CareKnowledgeGraphService.Answer> answers) {
    }
}
