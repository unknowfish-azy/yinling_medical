package com.example.ylysh.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工具裁剪回归：工具从约一百个收窄到十几个之后，
 * 既要真的收窄，又不能把本地意图已经确定要查的工具裁掉。
 */
class AgentToolSelectorTest {

    private static AgentTool tool(String name, String title, String description, boolean mutating) {
        return new AgentTool(name, title, description, mutating, Map.of(),
                context -> Map.of("summary", title), -1);
    }

    private static AgentTool read(String name, String title, String description) {
        return tool(name, title, description, false);
    }

    @Test
    void shouldRankRelevantToolFirst() {
        List<AgentTool> tools = List.of(
                read("device.status", "智能设备状态", "查询智能药盒、手环的在线状态、电量与最后上报时间"),
                read("record.adherence", "依从率统计", "按应服剂次口径统计服药依从率与漏服次数"),
                read("location.track", "位置轨迹", "查询指定日期去过的地方、停留时段与外出时长"));

        List<String> selected = AgentToolSelector.select("她今天服药依从率是多少", tools, List.of(), 2);

        assertEquals("record.adherence", selected.get(0));
    }

    @Test
    void shouldKeepMustIncludeEvenBeyondLimit() {
        List<AgentTool> tools = List.of(
                read("a", "工具A", "查询数据"),
                read("b", "工具B", "查询数据"),
                read("c", "工具C", "查询数据"),
                read("d", "工具D", "查询数据"));

        List<String> selected = AgentToolSelector.select("随便问问", tools, List.of("a", "b", "c"), 2);

        assertEquals(List.of("a", "b", "c"), selected);
    }

    @Test
    void shouldCapExposedTools() {
        List<AgentTool> tools = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            tools.add(read("tool." + i, "健康数据" + i, "查询健康与用药数据"));
        }

        List<String> selected = AgentToolSelector.select("查询健康数据", tools, List.of(), 5);

        assertEquals(5, selected.size());
    }

    @Test
    void zeroLimitShouldDisableTrimming() {
        List<AgentTool> tools = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            tools.add(read("tool." + i, "健康数据" + i, "查询健康与用药数据"));
        }

        assertEquals(30, AgentToolSelector.select("查询健康数据", tools, List.of(), 0).size());
    }

    @Test
    void smallCandidateSetShouldNotBeTrimmed() {
        List<AgentTool> tools = List.of(
                read("a", "工具A", "查询数据"),
                read("b", "工具B", "查询数据"),
                read("c", "工具C", "查询数据"),
                read("d", "工具D", "查询数据"));

        assertEquals(4, AgentToolSelector.select("随便问问", tools, List.of("a"), 12).size());
    }

    @Test
    void shouldFillCoreToolsWhenNoSignal() {
        List<AgentTool> tools = List.of(
                read("plan.list", "用药计划", "查询当前启用的用药计划"),
                read("record.adherence", "依从率统计", "统计服药依从率"),
                read("risk.score", "AI 风险评分", "计算风险分"),
                read("knowledge.search", "用药护理知识库", "检索护理科普"));

        List<String> selected = AgentToolSelector.select("嗨", tools, List.of(), 6);

        assertEquals(4, selected.size());
        assertTrue(selected.containsAll(List.of(
                "plan.list", "record.adherence", "risk.score", "knowledge.search")));
    }

    @Test
    void shouldAlwaysCoverPlannedIntentTools() {
        List<String> questions = List.of(
                "今天还有哪顿没吃",
                "最近有哪些服药记录",
                "复诊安排在哪天",
                "最近血压怎么样",
                "药还够吗");
        for (String question : questions) {
            List<String> planned = AgentIntentPlanner.tools(question);
            assertFalse(planned.isEmpty(), "意图规划不应为空：" + question);

            List<AgentTool> tools = new ArrayList<>();
            for (String name : planned) {
                tools.add(read(name, name, "查询"));
            }
            for (int i = 0; i < 20; i++) {
                tools.add(read("noise." + i, "其他工具" + i, "无关数据"));
            }

            List<String> selected = AgentToolSelector.select(question, tools, planned, 3);

            assertTrue(selected.containsAll(planned),
                    "裁剪不能丢掉意图工具：" + question + " -> " + selected);
        }
    }

    @Test
    void colloquialQuestionsShouldRankTheRightDomainToolFirst() {
        List<AgentTool> tools = List.of(
                read("location.track", "位置轨迹",
                        "查询指定日期去过的地方、停留时段、外出时长、当前位置与是否越界"),
                read("device.status", "智能设备状态",
                        "查询智能药盒、手环的在线状态、电量与最后上报时间"),
                read("vital.summary", "体征汇总",
                        "汇总近 N 天血压、血糖、心率、体重、血氧的最新值、均值与越界次数"),
                read("photo.verify", "服药照片核验",
                        "核对服药照片与用药计划是否一致，汇总近期照片取证结果"),
                read("knowledge.search", "用药护理知识库",
                        "检索服药时间、漏服处理、慢病用药与防跌倒等护理科普"),
                read("plan.list", "用药计划", "查询当前启用的用药计划、频次与服药时间"),
                read("record.adherence", "依从率统计", "按应服剂次口径统计服药依从率与漏服次数"),
                read("risk.score", "AI 风险评分", "预测未来 24 小时漏服风险与趋势"));

        assertFirst(tools, "她昨晚出门了吗", "location.track");
        assertFirst(tools, "药盒还有电吗", "device.status");
        assertFirst(tools, "最近血压怎么样", "vital.summary");
        assertFirst(tools, "照片拍清楚了没", "photo.verify");
        assertFirst(tools, "这药有什么副作用", "knowledge.search");
    }

    private void assertFirst(List<AgentTool> tools, String question, String expected) {
        List<String> selected = AgentToolSelector.select(question, tools, List.of(), 4);
        assertEquals(expected, selected.get(0), "问题「" + question + "」应优先下发 " + expected
                + "，实际为 " + selected);
    }
}
