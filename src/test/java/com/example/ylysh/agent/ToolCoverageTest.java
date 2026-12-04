package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("工具覆盖度：简报必须成套，普通问答碰到一个即可")
class ToolCoverageTest {

    private static final List<String> BRIEF = List.of(
            "record.alerts", "plan.list", "record.adherence", "risk.score");

    @Test
    @DisplayName("漏查任一项都能指出来，顺序按要求顺序")
    void missingReportsGapInOrder() {
        List<String> gap = ToolCoverage.missing(BRIEF,
                List.of("plan.list", "record.adherence", "record.alerts"));

        assertEquals(List.of("risk.score"), gap);
        assertFalse(ToolCoverage.coversAll(BRIEF,
                List.of("plan.list", "record.adherence", "record.alerts")));
    }

    @Test
    @DisplayName("四项都查了才算覆盖，多查别的工具不影响判定")
    void coversAllWithExtraTools() {
        assertTrue(ToolCoverage.coversAll(BRIEF,
                List.of("location.track", "risk.score", "record.alerts", "plan.list", "record.adherence")));
    }

    @Test
    @DisplayName("要求为空时不构成约束：普通角色不该被覆盖度卡住")
    void emptyRequirementIsNotAConstraint() {
        assertTrue(ToolCoverage.coversAll(List.of(), List.of()));
        assertTrue(ToolCoverage.missing(null, List.of("plan.list")).isEmpty());
    }

    @Test
    @DisplayName("普通问答只要碰到一个就算查过")
    void meetsAnyAllowsToolSubstitution() {
        assertTrue(ToolCoverage.meetsAny(List.of("plan.list", "dose.check"),
                List.of("dose.check")));
        assertFalse(ToolCoverage.meetsAny(List.of("plan.list", "dose.check"),
                List.of("location.track")));
        assertFalse(ToolCoverage.meetsAny(List.of("plan.list"), List.of()));
    }
}
