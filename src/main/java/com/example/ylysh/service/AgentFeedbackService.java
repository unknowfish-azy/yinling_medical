package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.AgentFeedback;
import com.example.ylysh.mapper.AgentFeedbackMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 智能体反馈的落库、统计与答案有据率校验。
 * <p>
 * 反馈不再只写审计日志：差评样本会带着当时的工具轨迹留存，可直接用于
 * 补充 golden set、复盘意图关键词与提示词，形成「反馈 → 评测 → 策略」回路。
 * 落库失败只告警，绝不影响正常问答。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentFeedbackService {

    private static final int QUESTION_MAX = 500;
    private static final int ANSWER_MAX = 1000;
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");

    private final AgentFeedbackMapper mapper;
    private final ObjectMapper objectMapper;

    public boolean record(Long userId, Long elderId, String sessionId, String question, String answer,
                          String rating, String provider, Object steps, String traceId) {
        try {
            AgentFeedback entity = new AgentFeedback();
            entity.setUserId(userId);
            entity.setElderId(elderId);
            entity.setSessionId(abbreviate(sessionId, 64));
            entity.setQuestion(abbreviate(question, QUESTION_MAX));
            entity.setAnswer(abbreviate(answer, ANSWER_MAX));
            entity.setRating(rating);
            entity.setProvider(abbreviate(provider, 128));
            entity.setToolNames(toolNames(steps));
            entity.setToolTrace(writeJson(steps));
            entity.setTraceId(abbreviate(traceId, 64));
            entity.setCreatedAt(LocalDateTime.now());
            mapper.insert(entity);
            return true;
        } catch (Exception e) {
            log.warn("智能体反馈落库失败，不影响本次问答：{}", e.getMessage());
            return false;
        }
    }

    /** 反馈总览：赞/踩分布、差评率、回答通道分布与降级率 */
    public Map<String, Object> stats(int days) {
        List<AgentFeedback> rows = recent(days, 1000);
        int up = 0;
        int down = 0;
        int degraded = 0;
        Map<String, Integer> providers = new LinkedHashMap<>();
        for (AgentFeedback row : rows) {
            if ("up".equals(row.getRating())) {
                up++;
            } else if ("down".equals(row.getRating())) {
                down++;
            }
            String provider = row.getProvider() == null || row.getProvider().isBlank()
                    ? "未知" : row.getProvider();
            providers.merge(provider, 1, Integer::sum);
            if (provider.contains("本地规则") || provider.contains("规则引擎")) {
                degraded++;
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowDays", days);
        data.put("sampleLimit", 1000);
        data.put("total", rows.size());
        data.put("up", up);
        data.put("down", down);
        data.put("downRate", percent(down, rows.size()));
        data.put("degradedCount", degraded);
        data.put("degradedRate", percent(degraded, rows.size()));
        data.put("providers", providers);
        return data;
    }

    /** 差评样本（全量口径）：仅供管理员与离线复盘使用 */
    public List<Map<String, Object>> badCases(int limit) {
        return badCases(limit, null);
    }

    /**
     * 差评样本：把用户明确不满意的问答捞出来，供补充标注集与复盘。
     * <p>
     * {@code ownerUserId} 非空时只返回该账号自己提交的差评——差评里带的是原始问句与回答，
     * 里面必然夹着老人姓名、病情与用药，全量返回等于让任一家属读到别人家的健康信息。
     * 管理端与离线评测传 null 才拿全量。
     */
    public List<Map<String, Object>> badCases(int limit, Long ownerUserId) {
        int size = Math.min(Math.max(limit, 1), 50);
        List<AgentFeedback> rows = mapper.selectList(Wrappers.<AgentFeedback>lambdaQuery()
                .eq(AgentFeedback::getRating, "down")
                .eq(ownerUserId != null, AgentFeedback::getUserId, ownerUserId)
                .orderByDesc(AgentFeedback::getCreatedAt)
                .last("LIMIT " + size));
        List<Map<String, Object>> result = new ArrayList<>();
        for (AgentFeedback row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("question", row.getQuestion());
            item.put("answer", row.getAnswer());
            item.put("provider", row.getProvider());
            item.put("toolNames", row.getToolNames());
            item.put("traceId", row.getTraceId());
            item.put("createdAt", row.getCreatedAt());
            result.add(item);
        }
        return result;
    }

    /**
     * 答案有据率（近似口径）：回答中出现的数字，是否都能在同一次工具返回的摘要里找到。
     * <p>
     * 这是数字级字符串匹配，用于快速发现「凭空报数」，不等同于事实一致性或临床正确性；
     * 样本不足时返回 null，不编造分数。
     */
    public Map<String, Object> groundedness(int days) {
        List<AgentFeedback> rows = mapper.selectList(Wrappers.<AgentFeedback>lambdaQuery()
                .ge(AgentFeedback::getCreatedAt, LocalDateTime.now().minusDays(days))
                .isNotNull(AgentFeedback::getToolTrace)
                .orderByDesc(AgentFeedback::getCreatedAt)
                .last("LIMIT 200"));
        int samples = 0;
        int traceable = 0;
        for (AgentFeedback row : rows) {
            Set<String> claimed = numbers(row.getAnswer());
            if (claimed.isEmpty()) {
                continue;
            }
            samples++;
            Set<String> evidence = numbers(traceSummaries(row.getToolTrace()));
            if (evidence.containsAll(claimed)) {
                traceable++;
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("samples", samples);
        data.put("traceable", traceable);
        data.put("traceableRate", samples == 0 ? null : percent(traceable, samples));
        data.put("scope", "回答数字与同轮工具摘要数字的字符串匹配；非事实一致性判定，样本不足时为空");
        return data;
    }

    private List<AgentFeedback> recent(int days, int limit) {
        return mapper.selectList(Wrappers.<AgentFeedback>lambdaQuery()
                .ge(AgentFeedback::getCreatedAt, LocalDateTime.now().minusDays(Math.max(days, 1)))
                .orderByDesc(AgentFeedback::getCreatedAt)
                .last("LIMIT " + limit));
    }

    private String traceSummaries(String trace) {
        try {
            List<Map<String, Object>> steps = objectMapper.readValue(trace,
                    new TypeReference<List<Map<String, Object>>>() {
                    });
            StringBuilder builder = new StringBuilder();
            for (Map<String, Object> step : steps) {
                Object summary = step.get("summary");
                if (summary != null) {
                    builder.append(summary).append(' ');
                }
            }
            return builder.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static Set<String> numbers(String text) {
        Set<String> result = new HashSet<>();
        if (text == null) {
            return result;
        }
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) {
            result.add(matcher.group());
        }
        return result;
    }

    private String toolNames(Object steps) {
        if (!(steps instanceof List<?> list)) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map && map.get("tool") != null) {
                names.add(String.valueOf(map.get("tool")));
            }
        }
        return names.isEmpty() ? null : String.join(",", names);
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private static String abbreviate(String text, int max) {
        if (text == null) {
            return null;
        }
        String value = text.trim();
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static Double percent(int numerator, int denominator) {
        // 没有评价时是「无从判断」，不是「零差评」——前端用 == null 显示「暂无数据」
        return denominator == 0 ? null : Math.round(numerator * 1000.0 / denominator) / 10.0;
    }
}
