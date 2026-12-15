package com.example.ylysh.service;

import com.example.ylysh.entity.AgentTrajectory;
import com.example.ylysh.mapper.AgentTrajectoryMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话轨迹查询测试：空会话不去查库、字段与时间格式固定。
 * 这个接口给 AgentArts 侧核对「某次会话调了哪些工具」，字段名不能随手改。
 */
@DisplayName("智能体会话轨迹查询")
class AgentTrajectoryServiceTest {

    private final AgentTrajectoryMapper mapper = mock(AgentTrajectoryMapper.class);
    private final AgentTrajectoryService service = new AgentTrajectoryService(mapper);

    @Test
    @DisplayName("空会话ID：直接返回空，避免全表扫描")
    void blankSessionSkipsQuery() {
        assertThat(service.bySession("  ", 7L)).isEmpty();
        assertThat(service.bySession(null, null)).isEmpty();
        verify(mapper, never()).selectList(any());
    }

    @Test
    @DisplayName("正常：按时间顺序返回工具轨迹与耗时")
    void mapsTrajectoryRows() {
        AgentTrajectory row = new AgentTrajectory();
        row.setId(1L);
        row.setQuestion("李建国今天有什么风险？");
        row.setRole("safety");
        row.setChannel("agentarts");
        row.setPlannedTools("risk.score,record.adherence");
        row.setExecutedTools("risk.score");
        row.setFailedTools("record.adherence");
        row.setGrounded(1);
        row.setLatencyMs(128);
        row.setCreatedAt(LocalDateTime.of(2026, 12, 15, 10, 30, 5));
        when(mapper.selectList(any())).thenReturn(List.of(row));

        List<Map<String, Object>> items = service.bySession("s-1", 7L);

        assertThat(items).hasSize(1);
        Map<String, Object> item = items.get(0);
        assertThat(item.get("question")).isEqualTo("李建国今天有什么风险？");
        assertThat(item.get("channel")).isEqualTo("agentarts");
        assertThat(item.get("executedTools")).isEqualTo(List.of("risk.score"));
        assertThat(item.get("failedTools")).isEqualTo(List.of("record.adherence"));
        assertThat(item.get("grounded")).isEqualTo(true);
        assertThat(item.get("latencyMs")).isEqualTo(128);
        assertThat(item.get("createdAt")).isEqualTo("2026-12-15 10:30:05");
    }
}
