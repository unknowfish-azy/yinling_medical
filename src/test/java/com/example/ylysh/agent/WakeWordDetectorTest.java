package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文本层唤醒词检测。
 * <p>
 * 关注点是"别乱唤醒"和"别漏唤醒"这两件相反的事：
 * 口音导致的同音字要放过，正文里提到产品名不能唤醒，只叫名字要能追问。
 */
class WakeWordDetectorTest {

    @Test
    @DisplayName("精确唤醒：去掉唤醒词后只剩指令")
    void shouldStripExactWakeWord() {
        WakeWordDetector.Result result = WakeWordDetector.detect("小铃，今天吃药了吗");
        assertTrue(result.woke());
        assertEquals(100, result.confidence());
        assertEquals("小铃", result.matched());
        assertEquals("今天吃药了吗", result.command());
        assertTrue(result.note().isEmpty());
    }

    @Test
    @DisplayName("同音字容错：小玲/晓铃也能唤醒，但置信度降到 80")
    void shouldTolerateHomophone() {
        WakeWordDetector.Result result = WakeWordDetector.detect("小玲 我妈最近依从率怎么样");
        assertTrue(result.woke(), "同音字应能唤醒");
        assertEquals(80, result.confidence());
        assertEquals("我妈最近依从率怎么样", result.command());
    }

    @Test
    @DisplayName("没说唤醒词就不唤醒，正文照原样返回")
    void shouldNotWakeWithoutWakeWord() {
        String text = "今天吃药了吗";
        WakeWordDetector.Result result = WakeWordDetector.detect(text);
        assertFalse(result.woke());
        assertEquals(text, result.command());
        assertEquals(text, WakeWordDetector.stripWakeWord(text));
    }

    @Test
    @DisplayName("正文后段提到产品名不唤醒：只看开头窗口")
    void shouldOnlyLookAtPrefix() {
        WakeWordDetector.Result result = WakeWordDetector.detect("今天我想问一下药守这个系统怎么用");
        assertFalse(result.woke(), "唤醒词出现在第 8 个字以后，不应唤醒");
    }

    @Test
    @DisplayName("只叫名字：woke=true 但没有指令，note 提示再说一句")
    void shouldAskForCommandWhenOnlyWakeWord() {
        WakeWordDetector.Result result = WakeWordDetector.detect("小铃。");
        assertTrue(result.woke());
        assertEquals("", result.command());
        assertTrue(result.note().contains("请再说一句"), "应提示补充指令，实际 " + result.note());
    }

    @Test
    @DisplayName("空白文本不唤醒，也不抛异常")
    void shouldHandleBlank() {
        assertFalse(WakeWordDetector.detect("   ").woke());
        assertFalse(WakeWordDetector.detect(null).woke());
        assertEquals("", WakeWordDetector.detect(null).command());
    }

    @Test
    @DisplayName("唤醒词表与归一化对外可用，便于设备端复用同一套规则")
    void shouldExposeWordsAndNormalize() {
        assertTrue(WakeWordDetector.words().contains("小铃"));
        assertEquals("小铃今天吃药了吗", WakeWordDetector.normalize("小铃，今天吃药了吗？"));
    }
}
