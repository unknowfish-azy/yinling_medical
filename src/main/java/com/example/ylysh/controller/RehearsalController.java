package com.example.ylysh.controller;

import com.example.ylysh.agent.RehearsalScorer;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.RehearsalCoachService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 照护沟通演练：单人评分 + 数字人语音陪练。
 * <p>
 * 数字人由大模型扮演场景里的老人，多轮对话；每轮同时返回本地话术评分，
 * 让练习者既面对真实反应，也能看到具体哪句话该怎么说。
 */
@RestController
@RequestMapping("/api/rehearsal")
@RequiredArgsConstructor
public class RehearsalController {

    private final RehearsalCoachService coachService;
    private final RateLimitService rateLimitService;

    @GetMapping("/scenes")
    public Result<Map<String, Object>> scenes() {
        List<RehearsalScorer.Scene> scenes = RehearsalScorer.scenes();
        List<Map<String, Object>> items = scenes.stream().map(scene -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", scene.id());
            row.put("category", scene.category());
            row.put("title", scene.title());
            row.put("situation", scene.situation());
            row.put("elderLine", scene.elderLine());
            row.put("tips", scene.tips());
            return row;
        }).toList();
        return Result.ok(Map.of("items", items, "total", items.size()));
    }

    @PostMapping("/grade")
    public Result<Map<String, Object>> grade(@RequestBody GradeRequest request) {
        String sceneId = request == null ? null : request.sceneId();
        String answer = request == null ? null : request.answer();
        Map<String, Object> graded = RehearsalScorer.grade(sceneId, answer);
        if (!Boolean.TRUE.equals(graded.get("valid"))) {
            return Result.fail(String.valueOf(graded.get("reason")));
        }
        return Result.ok(graded);
    }

    /**
     * 数字人对话一轮：返回老人台词 + 本轮话术点评。
     * body: { sceneId, message, history: [{role: user|assistant, content}] }
     */
    @PostMapping("/coach/chat")
    public Result<Map<String, Object>> chatWithCoach(@RequestBody(required = false) CoachChatRequest request) {
        try {
            RehearsalCoachService.requireFamily();
            Long userId = UserContext.getUserId();
            if (!rateLimitService.tryAcquire("rehearsal:coach:" + userId, 60, 3_600_000L)) {
                return Result.fail("本轮练习调用过于频繁，休息一下再继续");
            }
            return Result.ok(coachService.chat(
                    request == null ? null : request.sceneId(),
                    request == null ? null : request.message(),
                    request == null ? null : request.history()));
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    public record GradeRequest(String sceneId, String answer) {
    }

    public record CoachChatRequest(String sceneId, String message, List<Map<String, Object>> history) {
    }
}
