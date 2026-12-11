package com.example.ylysh.service.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 决策理由留痕：轨迹落库必须携带 decision_reason / reason_code，
 * 且管理端 recent 能查回来，否则「为什么拒答」无法复盘。
 */
class RagTraceStoreDecisionReasonTest {

    @Test
    @DisplayName("落库：轨迹写入携带 decision_reason / reason_code")
    void recordWritesDecisionReasonAndCode() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RagTraceStore store = new RagTraceStore(jdbc, new ObjectMapper());
        RagTraceStore.Trace trace = new RagTraceStore.Trace("req-1", "knowledge_ask", null, null,
                "华法林出血怎么办", "华法林出血怎么办", "INSUFFICIENT", "证据不足", "rule", 1,
                List.of("华法林出血怎么办"), List.of(), List.of(), Map.of(), 12L, List.of(),
                "召回证据不足以覆盖问题关键实体，安全拒答", "LOW_COVERAGE", true, 0.2);

        store.record(trace);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(sql.capture(), args.capture());
        assertTrue(sql.getValue().contains("decision_reason"), "INSERT 必须包含 decision_reason");
        assertTrue(sql.getValue().contains("reason_code"), "INSERT 必须包含 reason_code");
        Object[] values = args.getValue();
        assertEquals("召回证据不足以覆盖问题关键实体，安全拒答", values[values.length - 2]);
        assertEquals("LOW_COVERAGE", values[values.length - 1]);
    }

    @Test
    @DisplayName("查询：recent 返回 decisionReason / reasonCode，便于复盘")
    void recentReturnsDecisionReasonAndCode() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        RagTraceStore store = new RagTraceStore(jdbc, new ObjectMapper());
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("request_id", "req-1");
        row.put("scene", "knowledge_ask");
        row.put("question", "华法林出血怎么办");
        row.put("decision", "INSUFFICIENT");
        row.put("reason", "证据不足");
        row.put("source", "rule");
        row.put("attempt", 1);
        row.put("hit_details_json", null);
        row.put("validation_json", null);
        row.put("latency_ms", 12L);
        row.put("created_at", null);
        row.put("decision_reason", "召回证据不足以覆盖问题关键实体，安全拒答");
        row.put("reason_code", "LOW_COVERAGE");
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(row));

        List<Map<String, Object>> recent = store.recent(10);

        assertEquals(1, recent.size());
        assertEquals("召回证据不足以覆盖问题关键实体，安全拒答", recent.get(0).get("decisionReason"));
        assertEquals("LOW_COVERAGE", recent.get(0).get("reasonCode"));
    }
}
