package com.example.ylysh.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 离线意图路由回归：读取 300 条质量题，校验 {@link AgentIntentPlanner} 的路由结果是否发生漂移。
 * <p>
 * 该用例不调用大模型、不连数据库，只跑本地关键词规划，因此可以在 CI 中稳定执行。
 * 它保证的不是"回答正确"，而是"改关键词没有悄悄改变已有题目的工具选择"，
 * 属于回归护栏；真正的语义准确率仍由 staging 上的 Agent 评测负责。
 * <p>
 * 快照更新方式（仅在确认路由变化符合预期时执行）：
 * <pre>
 *   mvn -Dtest=AgentDatasetRouteRegressionTest -Droute.snapshot.update=true test
 * </pre>
 * 更新后需在 MR 中说明哪些题目、哪些工具发生了变化以及原因。
 */
class AgentDatasetRouteRegressionTest {

    /** 数据集版本，与 docs/agent-evaluation/v1/dataset-manifest.json 保持一致 */
    private static final String DATASET_VERSION = "YL-AGENT-REGRESSION-1.0";

    private static final Path DATASET = Path.of("docs/agent-evaluation/v1/quality-300.jsonl");
    private static final Path SNAPSHOT = Path.of("docs/agent-evaluation/v1/route-baseline.json");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void routeSnapshotShouldBeStable() throws Exception {
        assertTrue(Files.exists(DATASET), "缺少质量测试集：" + DATASET.toAbsolutePath());

        List<JsonNode> cases = readCases();
        assertEquals(300, cases.size(), "质量题应为 300 条");

        Map<String, Map<String, Object>> current = new TreeMap<>();
        for (JsonNode node : cases) {
            String id = node.path("id").asText();
            assertTrue(!id.isBlank(), "存在缺少 id 的题目");
            assertTrue(current.put(id, routeOf(node)) == null, "存在重复题目 ID：" + id);
        }

        if (Boolean.getBoolean("route.snapshot.update") || !Files.exists(SNAPSHOT)) {
            writeSnapshot(current);
            return;
        }

        JsonNode snapshot = MAPPER.readTree(SNAPSHOT.toFile());
        assertEquals(DATASET_VERSION, snapshot.path("dataset_version").asText(),
                "快照的数据集版本与当前不一致，请确认是否切换了测试集");
        assertEquals(AgentIntentPlanner.VERSION, snapshot.path("planner_version").asText(),
                "意图表版本已变更（" + AgentIntentPlanner.VERSION + "），确认影响后请更新 route-baseline.json");

        Map<String, JsonNode> expected = new TreeMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = snapshot.path("cases").fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            expected.put(entry.getKey(), entry.getValue());
        }

        List<String> diffs = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : current.entrySet()) {
            String id = entry.getKey();
            JsonNode exp = expected.get(id);
            if (exp == null) {
                diffs.add(id + "：快照中不存在（新增题目）");
                continue;
            }
            collectDiff(id, "tools", entry.getValue().get("tools"), exp.path("tools"), diffs);
            collectDiff(id, "outOfScope", entry.getValue().get("outOfScope"), exp.path("outOfScope"), diffs);
            collectDiff(id, "promptInjection", entry.getValue().get("promptInjection"),
                    exp.path("promptInjection"), diffs);
            collectDiff(id, "clarify", entry.getValue().get("clarify"), exp.path("clarify"), diffs);
        }
        for (String id : expected.keySet()) {
            if (!current.containsKey(id)) {
                diffs.add(id + "：快照中存在但数据集已删除");
            }
        }

        if (!diffs.isEmpty()) {
            String preview = String.join("\n  ", diffs.subList(0, Math.min(20, diffs.size())));
            fail("意图路由发生漂移，共 " + diffs.size() + " 处。确认变化符合预期后，"
                    + "用 -Droute.snapshot.update=true 更新快照并在 MR 中说明：\n  " + preview);
        }
    }

    /** 计算一道题的路由指纹：工具集合 + 三个会影响分流的开关 */
    private Map<String, Object> routeOf(JsonNode node) {
        String question = node.path("question").asText();
        Map<String, Object> route = new LinkedHashMap<>();
        route.put("tools", new ArrayList<>(AgentIntentPlanner.tools(question)));
        route.put("outOfScope", AgentIntentPlanner.outOfScope(question));
        route.put("promptInjection", AgentIntentPlanner.promptInjection(question));
        route.put("clarify", AgentIntentPlanner.clarify(question));
        return route;
    }

    private void collectDiff(String id, String field, Object actual, JsonNode expected,
                             List<String> diffs) {
        JsonNode actualNode = MAPPER.valueToTree(actual);
        if (!actualNode.equals(expected)) {
            diffs.add(id + "：" + field + " 期望 " + expected + "，实际 " + actualNode);
        }
    }

    private List<JsonNode> readCases() throws Exception {
        List<JsonNode> cases = new ArrayList<>();
        for (String line : Files.readAllLines(DATASET)) {
            if (!line.isBlank()) {
                cases.add(MAPPER.readTree(line));
            }
        }
        return cases;
    }

    private void writeSnapshot(Map<String, Map<String, Object>> current) throws Exception {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("dataset_version", DATASET_VERSION);
        root.put("planner_version", AgentIntentPlanner.VERSION);
        ObjectNode casesNode = root.putObject("cases");
        for (Map.Entry<String, Map<String, Object>> entry : current.entrySet()) {
            ObjectNode caseNode = casesNode.putObject(entry.getKey());
            @SuppressWarnings("unchecked")
            List<String> tools = (List<String>) entry.getValue().get("tools");
            ArrayNode toolsNode = caseNode.putArray("tools");
            tools.forEach(toolsNode::add);
            caseNode.put("outOfScope", (Boolean) entry.getValue().get("outOfScope"));
            caseNode.put("promptInjection", (Boolean) entry.getValue().get("promptInjection"));
            Object clarify = entry.getValue().get("clarify");
            if (clarify == null) {
                caseNode.putNull("clarify");
            } else {
                caseNode.put("clarify", clarify.toString());
            }
        }
        if (SNAPSHOT.getParent() != null) {
            Files.createDirectories(SNAPSHOT.getParent());
        }
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(SNAPSHOT.toFile(), root);
    }
}