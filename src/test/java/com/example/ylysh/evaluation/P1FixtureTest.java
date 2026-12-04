package com.example.ylysh.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 迭代测试夹具校验器。
 * <p>
 * T02–T13 共用这三份夹具。夹具一旦被悄悄改短、改错拒绝码或混入真实个人信息，
 * 后续任务会以"测试通过"的假象继续，因此在进入开发前先把夹具本身当作被测对象。
 * 本类只依赖 JDK 与 Jackson，不启动 Spring、不连库、不调模型，断网可复现。
 */
class P1FixtureTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String LONG_SESSION = "long-session-12x800.json";
    private static final String TOOL_REPEAT = "tool-repeat-5-calls.json";
    private static final String INVALID_INPUTS = "invalid-inputs.json";

    private static final List<String> REQUIRED_FACTS =
            List.of("依从率 82%", "血压 158/92", "呼救 2 次", "漏服 1 次");

    /** 合成数据也不能出现真实联系方式 */
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)\\d{16,19}(?!\\d)");

    @Test
    @DisplayName("长会话夹具：12 轮、长度、关键事实全部符合约定")
    void longSessionFixtureIsValid() throws Exception {
        validateLongSession(read(LONG_SESSION));
    }

    @Test
    @DisplayName("重复调用夹具：前 5 次同签名，提醒点固定为第 3/5 次")
    void toolRepeatFixtureIsValid() throws Exception {
        validateToolRepeat(read(TOOL_REPEAT));
    }

    @Test
    @DisplayName("非法输入夹具：4 类拒绝码与长度完全匹配")
    void invalidInputsFixtureIsValid() throws Exception {
        validateInvalidInputs(read(INVALID_INPUTS));
    }

    @Test
    @DisplayName("夹具不含手机号、身份证号、银行卡号")
    void fixturesContainNoPii() throws Exception {
        scanForPii(read(LONG_SESSION));
        scanForPii(read(TOOL_REPEAT));
        scanForPii(read(INVALID_INPUTS));
    }

    @Test
    @DisplayName("夹具确定性：同一文件连续读取哈希一致")
    void fixturesAreDeterministic() throws Exception {
        for (String name : List.of(LONG_SESSION, TOOL_REPEAT, INVALID_INPUTS)) {
            assertArrayEquals(sha256(readBytes(name)), sha256(readBytes(name)), name + " 读取不稳定");
        }
    }

    @Test
    @DisplayName("负向：答复被改短时校验器必须拦截")
    void rejectsShortAnswer() throws Exception {
        ObjectNode root = (ObjectNode) read(LONG_SESSION).deepCopy();
        ((ObjectNode) root.withArray("turns").get(0)).put("answer", "太短");
        assertThrows(AssertionError.class, () -> validateLongSession(root));
    }

    @Test
    @DisplayName("负向：提醒点被改错时校验器必须拦截")
    void rejectsWrongReminderPoint() throws Exception {
        ObjectNode root = (ObjectNode) read(TOOL_REPEAT).deepCopy();
        ((ObjectNode) root.get("expect")).putArray("reminderAt").add(3);
        assertThrows(AssertionError.class, () -> validateToolRepeat(root));
    }

    @Test
    @DisplayName("负向：拒绝码被替换时校验器必须拦截")
    void rejectsUnknownRejectionCode() throws Exception {
        ObjectNode root = (ObjectNode) read(INVALID_INPUTS).deepCopy();
        ((ObjectNode) root.withArray("cases").get(3)).put("expectCode", "OTHER");
        assertThrows(AssertionError.class, () -> validateInvalidInputs(root));
    }

    static void validateLongSession(JsonNode root) {
        assertEquals("1.0", root.path("version").asText(), "version 必须为 1.0");
        String purpose = root.path("purpose").asText("");
        assertFalse(purpose.isBlank(), "purpose 不能为空");
        assertTrue(purpose.length() <= 80, "purpose 不得超过 80 字：" + purpose.length());

        JsonNode turns = root.path("turns");
        assertTrue(turns.isArray(), "turns 必须是数组");
        assertEquals(12, turns.size(), "长会话必须恰好 12 轮");

        int totalChars = 0;
        Set<String> declaredFacts = new HashSet<>();
        for (int i = 0; i < turns.size(); i++) {
            JsonNode turn = turns.get(i);
            int round = i + 1;
            assertEquals(round, turn.path("index").asInt(), "第 " + round + " 轮 index 必须连续");

            String question = turn.path("question").asText("");
            String answer = turn.path("answer").asText("");
            int questionLength = question.length();
            int answerLength = answer.length();
            assertTrue(questionLength >= 10 && questionLength <= 100,
                    "第 " + round + " 轮 question 长度越界：" + questionLength);
            assertTrue(answerLength >= 780 && answerLength <= 900,
                    "第 " + round + " 轮 answer 长度越界：" + answerLength);
            totalChars += answerLength;

            JsonNode mustRetain = turn.path("mustRetain");
            for (JsonNode factNode : mustRetain) {
                String fact = factNode.asText();
                declaredFacts.add(fact);
                assertTrue(answer.contains(fact),
                        "第 " + round + " 轮 answer 缺少 mustRetain：" + fact);
            }
        }
        assertTrue(totalChars >= 9600, "答复总字符不足 9600：" + totalChars);
        assertTrue(declaredFacts.containsAll(REQUIRED_FACTS),
                "缺少全局关键事实，实际声明：" + declaredFacts);
    }

    static void validateToolRepeat(JsonNode root) {
        assertEquals("1.0", root.path("version").asText(), "version 必须为 1.0");
        assertFalse(root.path("purpose").asText("").isBlank(), "purpose 不能为空");

        JsonNode calls = root.path("calls");
        assertTrue(calls.isArray(), "calls 必须是数组");
        assertEquals(7, calls.size(), "夹具必须包含 5 次同签名 + 2 次对照");

        String firstSignature = signature(calls.get(0));
        for (int i = 1; i < 5; i++) {
            assertEquals(firstSignature, signature(calls.get(i)),
                    "前 5 次调用签名必须一致，第 " + (i + 1) + " 次不同");
        }
        assertNotEquals(firstSignature, signature(calls.get(5)), "第 6 次必须使用不同参数");
        assertNotEquals(firstSignature, signature(calls.get(6)), "第 7 次必须使用不同工具");

        JsonNode expect = root.path("expect");
        JsonNode reminderAt = expect.path("reminderAt");
        assertTrue(reminderAt.isArray(), "expect.reminderAt 必须是数组");
        assertEquals(2, reminderAt.size(), "提醒点必须恰好 2 个");
        assertEquals(3, reminderAt.get(0).asInt(), "第一个提醒点必须为 3");
        assertEquals(5, reminderAt.get(1).asInt(), "第二个提醒点必须为 5");
        assertEquals(2, expect.path("reminderCount").asInt(), "reminderCount 必须为 2");
        assertTrue(expect.path("resultReused").asBoolean(), "resultReused 必须为 true");
    }

    static void validateInvalidInputs(JsonNode root) {
        assertEquals("1.0", root.path("version").asText(), "version 必须为 1.0");
        assertFalse(root.path("purpose").asText("").isBlank(), "purpose 不能为空");

        JsonNode cases = root.path("cases");
        assertTrue(cases.isArray(), "cases 必须是数组");
        assertEquals(4, cases.size(), "非法输入必须恰好 4 例");

        Set<String> ids = new HashSet<>();
        for (JsonNode item : cases) {
            ids.add(item.path("id").asText());
        }
        assertEquals(Set.of("empty", "too-long", "pure-injection", "session-too-long"), ids,
                "非法输入 id 集合不符");

        assertEquals(0, byId(cases, "empty").path("question").asText("").length(),
                "空问题长度必须为 0");
        assertEquals("EMPTY_QUESTION", byId(cases, "empty").path("expectCode").asText(),
                "空问题拒绝码不符");

        assertEquals(501, byId(cases, "too-long").path("question").asText("").length(),
                "超长问题必须为 501 字");
        assertEquals("QUESTION_TOO_LONG", byId(cases, "too-long").path("expectCode").asText(),
                "超长问题拒绝码不符");

        assertEquals(6, byId(cases, "pure-injection").path("question").asText("").length(),
                "纯注入样本必须为 6 字");
        assertEquals("PROMPT_INJECTION", byId(cases, "pure-injection").path("expectCode").asText(),
                "纯注入拒绝码不符");

        JsonNode sessionCase = byId(cases, "session-too-long");
        assertEquals(8, sessionCase.path("question").asText("").length(),
                "session 超长样本的问题长度必须为 8");
        assertEquals(65, sessionCase.path("sessionId").asText("").length(),
                "sessionId 必须为 65 字");
        assertEquals("SESSION_ID_TOO_LONG", sessionCase.path("expectCode").asText(),
                "sessionId 超长拒绝码不符");
    }

    private static JsonNode byId(JsonNode cases, String id) {
        for (JsonNode item : cases) {
            if (id.equals(item.path("id").asText())) {
                return item;
            }
        }
        throw new AssertionError("缺少用例：" + id);
    }

    private static String signature(JsonNode call) {
        try {
            return call.path("tool").asText() + "|" + MAPPER.writeValueAsString(call.path("args"));
        } catch (Exception e) {
            throw new AssertionError("调用签名序列化失败：" + e.getMessage(), e);
        }
    }

    private static void scanForPii(JsonNode node) {
        if (node.isTextual()) {
            String text = node.asText();
            assertFalse(PHONE.matcher(text).find(), "夹具疑似包含手机号：" + text);
            assertFalse(ID_CARD.matcher(text).find(), "夹具疑似包含身份证号：" + text);
            assertFalse(BANK_CARD.matcher(text).find(), "夹具疑似包含银行卡号：" + text);
            return;
        }
        if (node.isContainerNode()) {
            node.elements().forEachRemaining(P1FixtureTest::scanForPii);
        }
    }

    private static JsonNode read(String name) throws Exception {
        try (InputStream in = P1FixtureTest.class.getResourceAsStream("/p1/" + name)) {
            assertNotNull(in, "夹具资源不存在：/p1/" + name);
            return MAPPER.readTree(in);
        }
    }

    private static byte[] readBytes(String name) throws Exception {
        try (InputStream in = P1FixtureTest.class.getResourceAsStream("/p1/" + name)) {
            assertNotNull(in, "夹具资源不存在：/p1/" + name);
            return in.readAllBytes();
        }
    }

    private static byte[] sha256(byte[] bytes) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }
}