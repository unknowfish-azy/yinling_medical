package com.example.ylysh.agent;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 数字人的形象与唤醒配置。
 * <p>
 * 形象名、音色与唤醒词原来分散写死在控制器文案、静态唤醒词表与前端欢迎语里，
 * 换一个社区或换一位「数字人」就要改三处代码。这里统一从 {@code care.agent.persona.*}
 * 读取，前端通过 {@code /api/agent/persona} 拿到同一份配置，避免两边文案漂移。
 * <p>
 * 约束：唤醒词至少 2 个字（单字误触发率太高），最多 8 个；名称留空时回退默认值，
 * 不让一个空配置把整个数字人变成无名氏。
 */
@Component
public class AgentPersona {

    public static final String DEFAULT_NAME = "小犀";
    public static final String DEFAULT_AVATAR = "数字健康助手·灵犀";
    public static final String DEFAULT_VOICE = "华为云 SIS · 小琪";
    public static final List<String> DEFAULT_WAKE_WORDS = List.of("小犀", "灵犀", "守护", "小灵");

    /** 唤醒词最短长度：1 个字几乎句句命中 */
    private static final int MIN_WAKE_WORD_LENGTH = 2;
    /** 唤醒词数量上限：太多会让设备端匹配变慢，也增加误唤醒 */
    private static final int MAX_WAKE_WORDS = 8;

    private final AgentPersonaProperties properties;

    public AgentPersona(AgentPersonaProperties properties) {
        this.properties = properties;
    }

    /** 测试用：直接给定形象参数，等价于对应配置 */
    AgentPersona(String name, String avatar, String voice, String greeting, String wakeWords) {
        this(propertiesOf(name, avatar, voice, greeting, wakeWords));
    }

    private static AgentPersonaProperties propertiesOf(String name, String avatar, String voice,
                                                       String greeting, String wakeWords) {
        AgentPersonaProperties properties = new AgentPersonaProperties();
        properties.setName(name);
        properties.setAvatar(avatar);
        properties.setVoice(voice);
        properties.setGreeting(greeting);
        properties.setWakeWords(wakeWords);
        return properties;
    }

    public String name() {
        return clean(properties.getName(), DEFAULT_NAME);
    }

    public String avatar() {
        return clean(properties.getAvatar(), DEFAULT_AVATAR);
    }

    public String voice() {
        return clean(properties.getVoice(), DEFAULT_VOICE);
    }

    public List<String> wakeWords() {
        return parseWakeWords(properties.getWakeWords());
    }

    private String greetingTemplate() {
        String greeting = properties.getGreeting();
        return greeting == null ? "" : greeting.trim();
    }

    /**
     * 欢迎语。自定义 greeting 里可以用 {name} 与 {elder} 占位，
     * 未配置时用默认句式，保证换名字后欢迎语仍然通顺。
     */
    public String greeting(String elderName) {
        String elder = clean(elderName, "当前老人");
        String template = greetingTemplate();
        if (!template.isEmpty()) {
            return template.replace("{name}", name()).replace("{elder}", elder);
        }
        return "您好，我是" + name() + "，您的照护决策智能体。当前关注「" + elder
                + "」，用药、风险预警、位置轨迹、社区工单都可以问我，每次回答都会附上依据。";
    }

    /** 给前端与设备端的统一描述，字段名与前端约定一致 */
    public Map<String, Object> describe() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", name());
        data.put("avatar", avatar());
        data.put("voice", voice());
        data.put("wakeWords", wakeWords());
        // 返回模板而不是渲染结果：老人姓名由前端按当前关注对象填入
        data.put("greeting", greetingTemplate());
        data.put("note", "形象名称、音色与唤醒词均可通过 care.agent.persona.* 配置；"
                + "唤醒词为文本层识别，作用在语音识别结果上");
        return data;
    }

    private static String clean(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }

    /**
     * 解析唤醒词：支持中英文逗号、顿号、分号与空白分隔，去重并过滤过短的词。
     * 全部被过滤时回退默认表，避免配置写错后助手完全叫不醒。
     */
    private static List<String> parseWakeWords(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_WAKE_WORDS;
        }
        LinkedHashSet<String> words = new LinkedHashSet<>();
        for (String part : raw.split("[,，、;；\\s]+")) {
            String word = part.trim();
            if (word.length() >= MIN_WAKE_WORD_LENGTH) {
                words.add(word);
            }
            if (words.size() >= MAX_WAKE_WORDS) {
                break;
            }
        }
        return words.isEmpty() ? DEFAULT_WAKE_WORDS : new ArrayList<>(words);
    }
}
