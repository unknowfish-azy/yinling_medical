package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("语音指令预处理：唤醒词、口水话、中文数字与导航判定")
class VoiceCommandParserTest {

    /** 覆盖全部前端页面路由，新增页面时必须同步补语音目录 */
    private static final List<String> ROUTE_PATHS = List.of(
            "/home", "/dashboard", "/agent", "/tasks", "/weekly", "/medical-report", "/cases",
            "/care", "/plan", "/plan/safety", "/records", "/remind", "/health-track",
            "/travel-pack", "/caregiver", "/location", "/alerts", "/emergency", "/elders",
            "/notify-settings", "/effect", "/depth", "/kg", "/kg/library", "/kg/quiz",
            "/kg/review", "/rehearsal", "/community-care", "/model", "/cloud", "/audit",
            "/device", "/elderly");

    @Test
    @DisplayName("ASR 同音唤醒词与口水话在进入意图识别前被剥掉")
    void stripsWakeWordAndFillers() {
        assertEquals("看看她今天吃药了吗",
                VoiceCommandParser.normalize("小玲，那个，帮我看看她今天吃药了吗"));
        assertEquals("提醒她吃药",
                VoiceCommandParser.normalize("小铃 麻烦你 提醒她吃药 谢谢"));
        assertEquals("打开预警页面",
                VoiceCommandParser.normalize("晓铃，请帮我打开预警页面"));
        // 口水话在唤醒词前面时，也要先剥掉再找名字
        assertEquals("看看她今天吃药了吗",
                VoiceCommandParser.normalize("那个，小铃，帮我看看她今天吃药了吗"));
        // 「请问」整体剥掉，不能只去掉「请」留下「问」
        assertEquals("她今天吃药了吗",
                VoiceCommandParser.normalize("请问她今天吃药了吗"));
    }

    @Test
    @DisplayName("中文数字只在带单位时转阿拉伯数字，日常词不被误改")
    void convertsChineseNumbersWithUnits() {
        assertEquals("早上8点1次2片",
                VoiceCommandParser.normalizeNumbers("早上八点一次两片"));
        assertEquals("8点30分提醒",
                VoiceCommandParser.normalizeNumbers("八点半提醒"));
        assertEquals("12点",
                VoiceCommandParser.normalizeNumbers("十二点"));
        // 「一下」「一起」没有计量单位，保持原样
        assertEquals("看一下一起走", VoiceCommandParser.normalizeNumbers("看一下一起走"));
    }

    @Test
    @DisplayName("控制类指令必须整句匹配，业务句里的「确认预警」不能被当成二次确认")
    void classifiesControlCommands() {
        assertEquals(VoiceCommandParser.Kind.CONFIRM, VoiceCommandParser.classify("确认"));
        assertEquals(VoiceCommandParser.Kind.CONFIRM, VoiceCommandParser.classify("就这样吧"));
        assertEquals(VoiceCommandParser.Kind.CANCEL, VoiceCommandParser.classify("算了"));
        assertEquals(VoiceCommandParser.Kind.CANCEL, VoiceCommandParser.classify("不用了"));
        assertEquals(VoiceCommandParser.Kind.REPEAT, VoiceCommandParser.classify("没听清，再说一遍"));
        assertEquals(VoiceCommandParser.Kind.HELP, VoiceCommandParser.classify("你都能做什么"));
        assertEquals(VoiceCommandParser.Kind.EXIT, VoiceCommandParser.classify("退出"));
        assertEquals(VoiceCommandParser.Kind.COMMAND, VoiceCommandParser.classify("确认这条预警"));
        assertEquals(VoiceCommandParser.Kind.COMMAND, VoiceCommandParser.classify("取消复诊"));
        assertEquals(VoiceCommandParser.Kind.EMPTY, VoiceCommandParser.classify("  "));
    }

    @Test
    @DisplayName("页面导航必须同时有导航动词和页面名，业务提问仍然走问答")
    void navigationRequiresCueAndModule() {
        VoiceCommandCatalog.Module alerts = VoiceCommandCatalog.matchModule("我要打开预警页面");
        assertNotNull(alerts);
        assertEquals("/alerts", alerts.path());

        VoiceCommandCatalog.Module plan = VoiceCommandCatalog.matchModule("帮我打开用药计划");
        assertNotNull(plan);
        assertEquals("/plan", plan.path());

        assertNull(VoiceCommandCatalog.matchModule("用药计划是什么"));
        assertNull(VoiceCommandCatalog.matchModule("看看她今天吃药了吗"));
        assertTrue(VoiceCommandCatalog.isBack("返回上一页"));
        assertTrue(VoiceCommandCatalog.isBack("返回"));
        assertNull(VoiceCommandCatalog.matchModule("返回结果怎么样"));
    }

    @Test
    @DisplayName("能力短语用于「已听懂」提示：长词优先，控制类短句不误命中")
    void matchesCapabilityPhrase() {
        VoiceCommandCatalog.Command remind = VoiceCommandCatalog.matchCommand("提醒她吃药");
        assertNotNull(remind);
        assertEquals("reminder.send", remind.tool());

        VoiceCommandCatalog.Command update = VoiceCommandCatalog.matchCommand("把阿司匹林改到晚上八点");
        assertNotNull(update);
        assertEquals("plan.updateRemind", update.tool());

        VoiceCommandCatalog.Command adherence = VoiceCommandCatalog.matchCommand("她今天吃药了吗");
        assertNotNull(adherence);
        assertEquals("record.adherence", adherence.tool());

        assertNull(VoiceCommandCatalog.matchCommand("确认"));
    }

    @Test
    @DisplayName("语音目录覆盖前端全部路由，模块 id 与路径唯一")
    void catalogCoversEveryRoute() {
        List<String> paths = VoiceCommandCatalog.modules().stream()
                .map(VoiceCommandCatalog.Module::path)
                .toList();
        assertTrue(paths.containsAll(ROUTE_PATHS),
                "缺少页面语音入口：" + ROUTE_PATHS.stream().filter(path -> !paths.contains(path)).toList());
        assertEquals(paths.size(), paths.stream().distinct().count());
        assertEquals(VoiceCommandCatalog.modules().size(),
                VoiceCommandCatalog.modules().stream().map(VoiceCommandCatalog.Module::id).distinct().count());
    }

    @Test
    @DisplayName("未手工收录的工具由注册表补齐，保证每个工具都有语音说法")
    void mergedCommandsCoverEveryRegisteredTool() {
        List<Map<String, Object>> tools = List.of(
                Map.of("name", "plan.list", "title", "用药计划"),
                Map.of("name", "experimental.tool", "title", "新能力"),
                Map.of("name", "another.tool", "title", "另一项能力"));
        List<VoiceCommandCatalog.Command> merged = VoiceCommandCatalog.mergedCommands(tools);

        assertEquals(VoiceCommandCatalog.commands().size() + 2, merged.size());
        assertTrue(merged.stream().anyMatch(command -> "experimental.tool".equals(command.tool())));
        assertTrue(merged.stream().anyMatch(command ->
                "another.tool".equals(command.tool())
                        && command.examples().contains("帮我查一下另一项能力")));
        // 手工短语不被通用文案覆盖
        assertEquals(1, merged.stream().filter(command -> "plan.list".equals(command.tool())).count());
    }

    @Test
    @DisplayName("朗读文本去掉 Markdown 表格与链接，并截断到两三句")
    void spokenTextIsReadable() {
        String spoken = VoiceCommandParser.spoken(
                "**结论**：今天已服药 2 次。\n\n| 指标 | 值 |\n| --- | --- |\n| 依从率 | 82% |\n"
                        + "[查看详情](https://example.com) 后面还有很多内容。");
        assertTrue(spoken.contains("今天已服药 2 次"));
        assertTrue(spoken.contains("查看详情"));
        assertTrue(!spoken.contains("**"));
        assertTrue(!spoken.contains("https://"));
        assertTrue(spoken.length() <= 171);
    }
}