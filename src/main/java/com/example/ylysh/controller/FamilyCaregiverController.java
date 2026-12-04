package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CaregiverAssessment;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CaregiverAssessmentService;
import com.example.ylysh.service.CaregiverScoring;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 照护者负担评估：照护者自己也需要被照护。
 * <p>
 * 量表答案按当前登录家属账号归属，不向其他家庭成员公开；
 * 结果只用于生成分工与喘息建议，不做诊断。
 */
@RestController
@RequestMapping("/api/family/caregiver-assessments")
@RequiredArgsConstructor
public class FamilyCaregiverController {

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final CaregiverAssessmentService assessmentService;
    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;

    /** 量表题目与选项说明 */
    @GetMapping("/questions")
    public Result<Map<String, Object>> questions() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("questions", CaregiverScoring.questions());
        data.put("options", List.of(
                Map.of("value", 0, "label", "从不"),
                Map.of("value", 1, "label", "偶尔"),
                Map.of("value", 2, "label", "有时"),
                Map.of("value", 3, "label", "经常"),
                Map.of("value", 4, "label", "几乎总是")));
        data.put("disclaimer", "本评估用于提示照护压力与分工建议，不是临床诊断。");
        return Result.ok(data);
    }

    /** 提交评估：body: { elderId?, answers: [0-4 x 12] } */
    @PostMapping
    public Result<Map<String, Object>> submit(@RequestBody Map<String, Object> body) {
        Long elderId = toLong(body.get("elderId"));
        if (elderId != null
                && !familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId)) {
            return Result.fail("只能针对已绑定的老人填写评估");
        }
        List<Integer> answers = toAnswers(body.get("answers"));
        if (!CaregiverScoring.valid(answers)) {
            return Result.fail("请完整回答 12 道题，每题 0–4 分");
        }

        CaregiverScoring.Result result = CaregiverScoring.score(answers);
        CaregiverAssessment assessment = new CaregiverAssessment();
        assessment.setFamilyUserId(UserContext.getUserId());
        assessment.setElderId(elderId);
        assessment.setAnswers(answers.stream().map(String::valueOf)
                .reduce((a, b) -> a + "," + b).orElse(""));
        assessment.setScore(result.score());
        assessment.setLevel(result.level());
        assessment.setSuggestions(String.join("\n", result.suggestions()));
        assessment.setCreatedAt(LocalDateTime.now());
        assessmentService.save(assessment);

        auditLogService.record("family.caregiver.assess", "caregiver_assessment",
                assessment.getId(), "照护者负担评估得分：" + result.score(), elderId);
        return Result.ok(toView(assessment, result.levelText(), result.suggestions()));
    }

    /** 历史评估：仅返回当前账号填写的记录 */
    @GetMapping
    public Result<List<Map<String, Object>>> history(@RequestParam(required = false) Long elderId,
                                                     @RequestParam(defaultValue = "10") int limit) {
        int size = Math.min(30, Math.max(1, limit));
        List<CaregiverAssessment> list = assessmentService.list(
                Wrappers.<CaregiverAssessment>lambdaQuery()
                        .eq(CaregiverAssessment::getFamilyUserId, UserContext.getUserId())
                        .eq(elderId != null, CaregiverAssessment::getElderId, elderId)
                        .orderByDesc(CaregiverAssessment::getCreatedAt)
                        .last("LIMIT " + size));
        List<Map<String, Object>> data = new ArrayList<>();
        for (CaregiverAssessment item : list) {
            data.add(toView(item, levelText(item.getLevel()), splitLines(item.getSuggestions())));
        }
        return Result.ok(data);
    }

    private Map<String, Object> toView(CaregiverAssessment assessment, String levelText,
                                       List<String> suggestions) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", assessment.getId());
        item.put("elderId", assessment.getElderId());
        item.put("elderName", elderName(assessment.getElderId()));
        item.put("answers", splitInts(assessment.getAnswers()));
        item.put("score", assessment.getScore());
        item.put("level", assessment.getLevel());
        item.put("levelText", levelText);
        item.put("suggestions", suggestions);
        item.put("createdAt", assessment.getCreatedAt() == null ? null
                : assessment.getCreatedAt().format(FORMATTER));
        return item;
    }

    private String elderName(Long elderId) {
        if (elderId == null) {
            return null;
        }
        Elder elder = elderService.getById(elderId);
        return elder == null ? null : elder.getName();
    }

    private String levelText(String level) {
        return switch (level == null ? "" : level) {
            case "mild" -> "轻度负担";
            case "moderate" -> "中度负担";
            case "high" -> "重度负担";
            default -> "负担较低";
        };
    }

    private List<Integer> splitInts(String value) {
        List<Integer> list = new ArrayList<>();
        if (value == null || value.isBlank()) {
            return list;
        }
        for (String part : value.split(",")) {
            try {
                list.add(Integer.valueOf(part.trim()));
            } catch (NumberFormatException ignored) {
                // 跳过脏数据，不影响历史列表展示
            }
        }
        return list;
    }

    private List<String> splitLines(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.split("\\n"));
    }

    private List<Integer> toAnswers(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Integer> answers = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Number number) {
                answers.add(number.intValue());
            } else if (item instanceof String text && !text.isBlank()) {
                try {
                    answers.add(Integer.valueOf(text.trim()));
                } catch (NumberFormatException ignored) {
                    answers.add(-1);
                }
            } else {
                answers.add(-1);
            }
        }
        return answers;
    }

    private static Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
