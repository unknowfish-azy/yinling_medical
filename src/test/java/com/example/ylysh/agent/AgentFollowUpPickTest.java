package com.example.ylysh.agent;

import com.example.ylysh.entity.ElderFollowUp;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 未指定复诊 id 时的选取口径：优先最近一次未来复诊，避免取消到很久以前那条。
 */
class AgentFollowUpPickTest {

    private static ElderFollowUp item(long id, String visitDate) {
        ElderFollowUp followUp = new ElderFollowUp();
        followUp.setId(id);
        followUp.setVisitDate(visitDate == null ? null : LocalDate.parse(visitDate));
        return followUp;
    }

    @Test
    @DisplayName("同时有逾期和未来复诊时，取最近的未来复诊")
    void prefersUpcoming() {
        LocalDate today = LocalDate.now();
        List<ElderFollowUp> planned = List.of(
                item(1, today.minusDays(30).toString()),
                item(2, today.plusDays(3).toString()),
                item(3, today.plusDays(10).toString()));
        assertEquals(2L, AgentFamilyToolCatalog.pickNearestPlanned(planned).getId());
    }

    @Test
    @DisplayName("全部逾期时退回最近一条逾期项")
    void fallsBackToLatestOverdue() {
        LocalDate today = LocalDate.now();
        List<ElderFollowUp> planned = List.of(
                item(1, today.minusDays(30).toString()),
                item(2, today.minusDays(5).toString()));
        assertEquals(2L, AgentFamilyToolCatalog.pickNearestPlanned(planned).getId());
    }

    @Test
    @DisplayName("没有待复诊时返回 null")
    void emptyReturnsNull() {
        assertNull(AgentFamilyToolCatalog.pickNearestPlanned(List.of()));
        assertNull(AgentFamilyToolCatalog.pickNearestPlanned(null));
    }
}
