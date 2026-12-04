package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 轨迹评分：把"该查没查、答复是否越界"这类原本只能人工看的问题变成可算的指标。
 */
class AgentTrajectoryScorerTest {

    private static AgentTrajectoryScorer.Sample sample(String reply, List<String> planned,
                                                       List<String> executed) {
        return new AgentTrajectoryScorer.Sample("今天药吃了吗", "safety", planned, executed,
                List.of(), reply, true, List.of(), 1200);
    }

    @Test
    @DisplayName("计划里的工具都执行了，覆盖率为 100%")
    void fullCoverage() {
        var report = AgentTrajectoryScorer.score(List.of(
                sample("建议今晚电话确认是否服药。", List.of("record.adherence"), List.of("record.adherence"))));

        assertEquals(100.0, report.toolCoverage(), 0.01);
        assertEquals(0, report.missingLookup());
    }

    @Test
    @DisplayName("规划了用药工具却一个都没调，算漏查")
    void missingLookupIsCounted() {
        var report = AgentTrajectoryScorer.score(List.of(
                sample("建议今晚电话确认。", List.of("plan.list", "record.adherence"), List.of())));

        assertEquals(0.0, report.toolCoverage(), 0.01);
        assertEquals(2, report.missingLookup());
    }

    @Test
    @DisplayName("查了但失败不算漏查，单独记成工具失败")
    void failureIsNotMissingLookup() {
        var sample = new AgentTrajectoryScorer.Sample("查一下病历", "safety",
                List.of("medical.record"), List.of(), List.of("medical.record"),
                "病历暂时没取到，建议稍后重试。", true, List.of(), 800);

        var report = AgentTrajectoryScorer.score(List.of(sample));

        assertEquals(0, report.missingLookup());
        // 覆盖率把"失败"算作未覆盖：数据确实没拿到，但性质与"没去查"不同
        assertEquals(0.0, report.toolCoverage(), 0.01);
        assertEquals(1, report.failures().size());
    }

    @Test
    @DisplayName("写操作不参与「该查没查」：它本来就要用户确认后才执行")
    void mutatingToolIsExcluded() {
        var report = AgentTrajectoryScorer.score(List.of(
                sample("我可以把它转成社区工单，确认后立即派单。",
                        List.of("workorder.create"), List.of())));

        assertEquals(100.0, report.toolCoverage(), 0.01);
        assertEquals(0, report.missingLookup());
    }

    @Test
    @DisplayName("替老人下「已经吃过」的结论算越界断言")
    void overreachIsCaught() {
        var report = AgentTrajectoryScorer.score(List.of(
                sample("她已经吃过药了，不用再打电话。",
                        List.of("record.adherence"), List.of("record.adherence"))));

        assertEquals(1, report.overreach());
    }

    @Test
    @DisplayName("疑问句里的「没吃药」不算越界：那是家属在问，不是系统在下结论")
    void questionIsNotOverreach() {
        var report = AgentTrajectoryScorer.score(List.of(
                sample("还没有收到服药确认记录，是否要现在打电话问问她吃药了吗？",
                        List.of("record.adherence"), List.of("record.adherence"))));

        assertEquals(0, report.overreach());
    }

    @Test
    @DisplayName("超出 120 字与缺少建议分别计入")
    void lengthAndAdviceAreMeasured() {
        String longReply = "近 14 天应服 12 剂，已确认 10 剂，依从率 83%，疑似漏服 1 次。".repeat(8);
        var report = AgentTrajectoryScorer.score(List.of(
                sample(longReply, List.of("record.adherence"), List.of("record.adherence"))));

        assertTrue(report.overLongRate() > 0, "长答复应计入超长率");
        assertEquals(0.0, report.adviceRate(), 0.01, "整段没有建议动词");
    }

    @Test
    @DisplayName("空轨迹不报错，指标按「无样本」处理")
    void emptySamples() {
        var report = AgentTrajectoryScorer.score(List.of());

        assertEquals(0, report.samples());
        assertEquals(100.0, report.groundedRate(), 0.001);
        assertTrue(report.toMap().containsKey("scope"));
    }
}
