package com.example.ylysh.agent;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数字人形象配置：默认值兜底、唤醒词清洗、欢迎语占位替换。
 */
class AgentPersonaTest {

    @Test
    void blankValuesFallBackToDefaults() {
        AgentPersona persona = new AgentPersona("  ", "", null, null, "");
        assertEquals(AgentPersona.DEFAULT_NAME, persona.name());
        assertEquals(AgentPersona.DEFAULT_AVATAR, persona.avatar());
        assertEquals(AgentPersona.DEFAULT_VOICE, persona.voice());
        assertEquals(AgentPersona.DEFAULT_WAKE_WORDS, persona.wakeWords());
    }

    @Test
    void wakeWordsAreTrimmedDedupedAndFiltered() {
        AgentPersona persona = new AgentPersona("小犀", "形象", "音色", "",
                "阿福，小美、阿福; 一 阿福 ");
        // 「一」只有一个字被过滤，重复的「阿福」只留一次
        assertEquals(List.of("阿福", "小美"), persona.wakeWords());
    }

    @Test
    void allInvalidWakeWordsFallBackToDefaults() {
        AgentPersona persona = new AgentPersona("小犀", "", "", "", "甲,乙");
        assertEquals(AgentPersona.DEFAULT_WAKE_WORDS, persona.wakeWords());
    }

    @Test
    void greetingUsesPlaceholders() {
        AgentPersona persona = new AgentPersona("阿福", "", "", "我是{name}，正在照看{elder}。", "阿福");
        assertEquals("我是阿福，正在照看王奶奶。", persona.greeting("王奶奶"));
    }

    @Test
    void defaultGreetingContainsNameAndElder() {
        AgentPersona persona = new AgentPersona("阿福", "", "", "", "阿福");
        String greeting = persona.greeting(null);
        assertTrue(greeting.contains("阿福"));
        assertTrue(greeting.contains("当前老人"));
    }

    @Test
    void describeExposesTemplateNotRenderedText() {
        AgentPersona persona = new AgentPersona("阿福", "数字护士", "小琪", "我是{name}", "阿福,小福");
        Map<String, Object> data = persona.describe();
        assertEquals("阿福", data.get("name"));
        assertEquals("我是{name}", data.get("greeting"));
        assertEquals(List.of("阿福", "小福"), data.get("wakeWords"));
    }

    @Test
    void configuredWakeWordIsDetectedByBackend() {
        AgentPersona persona = new AgentPersona("阿福", "", "", "", "阿福");
        WakeWordDetector.Result result = WakeWordDetector.detect("阿福，今天吃药了吗",
                WakeWordDetector.DEFAULT_MIN_COMMAND, persona.wakeWords());
        assertTrue(result.woke());
        assertEquals("今天吃药了吗", result.command());
        assertEquals("阿福", result.matched());
    }

    @Test
    void customOnlyConfigDoesNotMatchBuiltInAliases() {
        // 只配了「阿福」时，内置词的同音变体不应再命中，否则等于没换唤醒词
        AgentPersona persona = new AgentPersona("阿福", "", "", "", "阿福");
        assertFalse(WakeWordDetector.detect("小西今天吃药了吗",
                WakeWordDetector.DEFAULT_MIN_COMMAND, persona.wakeWords()).woke());
    }

    @Test
    void builtInAliasStillWorksWhenBaseWordConfigured() {
        AgentPersona persona = new AgentPersona("小犀", "", "", "", "小犀,灵犀");
        WakeWordDetector.Result result = WakeWordDetector.detect("小西 我妈最近依从率怎么样",
                WakeWordDetector.DEFAULT_MIN_COMMAND, persona.wakeWords());
        assertTrue(result.woke());
        assertEquals("我妈最近依从率怎么样", result.command());
    }
}
