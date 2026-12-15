package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.agent.AgentTrajectoryScorer;
import com.example.ylysh.entity.AgentTrajectory;
import com.example.ylysh.mapper.AgentTrajectoryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能体轨迹的留档与复盘。
 * <p>
 * 写入必须是"绝不添乱"的：问答已经在用户面前完成了，轨迹落库失败只记日志，
 * 不能因为审计表写不进去而把答复变成错误页。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentTrajectoryService {

    /** 单次复盘最多读这么多条，避免管理端点把整张表扫出来 */
    private static final int MAX_SAMPLES = 2000;

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AgentTrajectoryMapper mapper;

    /**
     * 记一条轨迹。字段只做截断，不做加工——原始信息丢了就没法复盘。
     */
    public void record(Long elderId, Long userId, String sessionId, String question, String role,
                       String channel, List<String> plannedTools, List<String> executedTools,
                       List<String> failedTools, boolean grounded, List<String> misattributed,
                       String reply, long latencyMs) {
        try {
            AgentTrajectory trajectory = new AgentTrajectory();
            trajectory.setElderId(elderId);
            trajectory.setUserId(userId);
            trajectory.setSessionId(cut(sessionId, 64));
            trajectory.setQuestion(cut(question, 500));
            trajectory.setRole(cut(role, 32));
            trajectory.setChannel(cut(channel, 64));
            trajectory.setPlannedTools(join(plannedTools, 500));
            trajectory.setExecutedTools(join(executedTools, 500));
            trajectory.setFailedTools(join(failedTools, 300));
            trajectory.setGrounded(grounded ? 1 : 0);
            trajectory.setMisattributed(cut(String.join("、", orEmpty(misattributed)), 300));
            trajectory.setReplyText(cut(reply, 1200));
            trajectory.setReplyLength(reply == null ? 0 : reply.codePointCount(0, reply.length()));
            trajectory.setLatencyMs((int) Math.min(Integer.MAX_VALUE, Math.max(0, latencyMs)));
            trajectory.setCreatedAt(LocalDateTime.now());
            mapper.insert(trajectory);
        } catch (Exception e) {
            log.warn("智能体轨迹落库失败，不影响本次答复：{}", e.getMessage());
        }
    }

    /**
     * 近 N 天的轨迹评分。
     *
     * @param days 1~90
     */
    public Map<String, Object> report(int days) {
        return report(days, null);
    }

    /**
     * @param userId 非空时只统计该账号自己的轨迹：轨迹里带原始问句与答复，
     *               家属端不能看到别人家的老人问了什么
     */
    public Map<String, Object> report(int days, Long userId) {
        int window = Math.min(Math.max(days, 1), 90);
        List<AgentTrajectory> rows = mapper.selectList(Wrappers.<AgentTrajectory>lambdaQuery()
                .ge(AgentTrajectory::getCreatedAt, LocalDateTime.now().minusDays(window))
                .eq(userId != null, AgentTrajectory::getUserId, userId)
                .orderByDesc(AgentTrajectory::getCreatedAt)
                .last("LIMIT " + MAX_SAMPLES));
        AgentTrajectoryScorer.Report report = AgentTrajectoryScorer.score(samples(rows));
        Map<String, Object> data = new LinkedHashMap<>(report.toMap());
        data.put("windowDays", window);
        data.put("generatedAt", LocalDateTime.now().format(TIME_FORMATTER));
        return data;
    }

    /** 最近若干条明细，供人工抽检 */
    public List<Map<String, Object>> recent(int limit) {
        return recent(limit, null);
    }

    /** @param userId 非空时只返回该账号自己的轨迹 */
    public List<Map<String, Object>> recent(int limit, Long userId) {
        int size = Math.min(Math.max(limit, 1), 200);
        List<AgentTrajectory> rows = mapper.selectList(Wrappers.<AgentTrajectory>lambdaQuery()
                .eq(userId != null, AgentTrajectory::getUserId, userId)
                .orderByDesc(AgentTrajectory::getCreatedAt)
                .last("LIMIT " + size));
        List<Map<String, Object>> items = new ArrayList<>();
        for (AgentTrajectory row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("question", row.getQuestion());
            item.put("role", row.getRole());
            item.put("channel", row.getChannel());
            item.put("plannedTools", split(row.getPlannedTools()));
            item.put("executedTools", split(row.getExecutedTools()));
            item.put("failedTools", split(row.getFailedTools()));
            item.put("grounded", row.getGrounded() != null && row.getGrounded() == 1);
            item.put("misattributed", row.getMisattributed());
            item.put("reply", row.getReplyText());
            item.put("replyLength", row.getReplyLength());
            item.put("latencyMs", row.getLatencyMs());
            // 视图里的时间必须自己格式化：Jackson 默认会带一个 T，前端表格里很难看
            item.put("createdAt", row.getCreatedAt() == null ? null
                    : row.getCreatedAt().format(TIME_FORMATTER));
            items.add(item);
        }
        return items;
    }

    /**
     * 按会话ID取调用轨迹，供 AgentArts 侧的 {@code trace/{sessionId}} 查询。
     * <p>
     * 平台调用没有家属登录态，会话ID由运行时传入；这里只做查询，
     * 是否限制账号由调用方决定（管理端可看全部，家属只能看自己的）。
     *
     * @param userId 非空时只返回该账号的轨迹
     */
    public List<Map<String, Object>> bySession(String sessionId, Long userId) {
        if (sessionId == null || sessionId.isBlank()) {
            return List.of();
        }
        List<AgentTrajectory> rows = mapper.selectList(Wrappers.<AgentTrajectory>lambdaQuery()
                .eq(AgentTrajectory::getSessionId, sessionId.trim())
                .eq(userId != null, AgentTrajectory::getUserId, userId)
                .orderByAsc(AgentTrajectory::getCreatedAt)
                .last("LIMIT 200"));
        List<Map<String, Object>> items = new ArrayList<>();
        for (AgentTrajectory row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("question", row.getQuestion());
            item.put("role", row.getRole());
            item.put("channel", row.getChannel());
            item.put("plannedTools", split(row.getPlannedTools()));
            item.put("executedTools", split(row.getExecutedTools()));
            item.put("failedTools", split(row.getFailedTools()));
            item.put("grounded", row.getGrounded() != null && row.getGrounded() == 1);
            item.put("latencyMs", row.getLatencyMs());
            item.put("createdAt", row.getCreatedAt() == null ? null
                    : row.getCreatedAt().format(TIME_FORMATTER));
            items.add(item);
        }
        return items;
    }

    private List<AgentTrajectoryScorer.Sample> samples(List<AgentTrajectory> rows) {        List<AgentTrajectoryScorer.Sample> samples = new ArrayList<>();
        for (AgentTrajectory row : rows) {
            samples.add(new AgentTrajectoryScorer.Sample(
                    row.getQuestion(),
                    row.getRole(),
                    split(row.getPlannedTools()),
                    split(row.getExecutedTools()),
                    split(row.getFailedTools()),
                    row.getReplyText(),
                    row.getGrounded() == null || row.getGrounded() == 1,
                    split(row.getMisattributed(), "、"),
                    row.getLatencyMs() == null ? 0 : row.getLatencyMs()));
        }
        return samples;
    }

    private static List<String> split(String value) {
        return split(value, ",");
    }

    private static List<String> split(String value, String separator) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(separator))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }

    private static String join(List<String> values, int maxLength) {
        String joined = String.join(",", orEmpty(values));
        return cut(joined, maxLength);
    }

    private static String cut(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    private static List<String> orEmpty(List<String> values) {
        return values == null ? List.of() : values;
    }
}
