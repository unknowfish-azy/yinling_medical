package com.example.ylysh.agent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 语音指令预处理器。
 * <p>
 * 语音识别结果和键盘输入不一样，常见三类噪声：
 * <ul>
 *   <li><b>唤醒词与口水话</b>：「小犀，那个，帮我看看……」——不剥掉会把意图识别带偏；</li>
 *   <li><b>同音字</b>：「小犀」被识别成「小西 / 小希 / 小熙」；</li>
 *   <li><b>中文数字</b>：浏览器识别常输出「八点」「两片」，而工具参数解析只认阿拉伯数字。</li>
 * </ul>
 * 这里只做「把话整理成模型和规则都能稳定理解的形状」，不改写用户语义，
 * 也不在这里决定调哪个工具——那是 {@link AgentIntentPlanner} 与
 * {@link VoiceCommandCatalog} 的职责。
 */
public final class VoiceCommandParser {

    /** 语音对话的几种控制动作 */
    public enum Kind {
        COMMAND, CONFIRM, CANCEL, REPEAT, HELP, EXIT, EMPTY
    }

    /** 需要保留的常见口语标点；其余标点不影响意图，统一清理 */
    private static final Pattern SPACES = Pattern.compile("[\\s\\u3000]+");
    private static final Pattern EDGE_PUNCT = Pattern.compile("^[，,。.、；;：:！!？?~～\\-—]+|[，,。.、；;：:！!？?~～\\-—]+$");

    /** 开头的礼貌用语/口水话：逐层剥离，直到没有可剥的 */
    private static final List<String> LEADING_FILLERS = List.of(
            "你好呀", "你好啊", "您好呀", "您好啊", "你好", "您好", "喂喂", "喂",
            "那个", "这个", "就是", "然后", "嗯", "呃", "啊", "哦", "唉",
            "麻烦你", "麻烦您", "麻烦", "请帮我", "请帮忙", "请问一下", "请问",
            "想问问", "想问一下", "帮我", "帮忙", "请", "劳驾");

    private static final List<String> TRAILING_FILLERS = List.of(
            "谢谢你", "谢谢您", "谢谢", "辛苦了", "好不好", "行不行");

    /** 短句确认：必须整句匹配，避免「确认预警」被当成二次确认 */
    private static final Set<String> CONFIRM_EXACT = Set.of(
            "确认", "确定", "确认执行", "确定执行", "执行", "执行吧", "就这样", "就这么办",
            "按这个来", "可以", "可以的", "行", "好的", "好", "是", "是的", "嗯", "对", "对的");

    private static final Set<String> CANCEL_EXACT = Set.of(
            "取消", "算了", "不要了", "不用了", "不执行", "别执行", "先不要", "暂停", "撤销",
            "取消吧", "算了吧", "不用做了");

    private static final Set<String> EXIT_EXACT = Set.of(
            "退出", "退出语音", "结束", "结束对话", "关闭语音", "不说了", "先这样", "再见");

    private static final List<String> REPEAT_WORDS = List.of(
            "再说一遍", "再说一次", "重复一遍", "重复一下", "没听清", "没听清楚", "再说下");

    private static final List<String> HELP_WORDS = List.of(
            "能做什么", "会做什么", "有什么功能", "有哪些功能", "能干什么", "会什么",
            "怎么用", "语音能做什么", "帮助", "使用说明");

    /** 中文数字 → 阿拉伯数字的单位：只在数字后紧跟这些词时转换 */
    private static final String NUMBER_UNITS = "点|时|片|粒|颗|袋|支|瓶|毫升|毫克|mg|ml|次|顿|天|周|号|月|米|分钟|小时|岁";

    private static final Pattern CN_NUMBER_WITH_UNIT = Pattern.compile(
            "([零一二三四五六七八九十两]{1,4})(?=(?:" + NUMBER_UNITS + "))");

    private static final Pattern HALF_CLOCK = Pattern.compile("(\\d{1,2})点半");

    private VoiceCommandParser() {
    }

    /**
     * 规范化语音文本。
     *
     * @param raw       ASR 原文
     * @param wakeWords 当前数字人的唤醒词；为空时使用内置词
     */
    public static String normalize(String raw, Collection<String> wakeWords) {
        if (raw == null) {
            return "";
        }
        String text = toHalfWidth(raw).trim();
        if (text.isEmpty()) {
            return "";
        }
        // 先剥口水话再找唤醒词：用户常说「那个，小犀，帮我……」，顺序反过来就找不到名字
        text = stripFillers(text);
        text = stripWakeWord(text, wakeWords);
        text = stripFillers(text);
        text = normalizeNumbers(text);
        text = SPACES.matcher(text).replaceAll(" ");
        text = EDGE_PUNCT.matcher(text).replaceAll("");
        return text.trim();
    }

    public static String normalize(String raw) {
        return normalize(raw, AgentPersona.DEFAULT_WAKE_WORDS);
    }

    /** 分类：控制类指令优先，其次才是业务指令 */
    public static Kind classify(String text) {
        String value = compact(text);
        if (value.isEmpty()) {
            return Kind.EMPTY;
        }
        // 语气词不影响控制语义：「确认吧」「就这样吧」与「确认」「就这样」等价
        String bare = value.replaceAll("[吧啊呀]$", "");
        if (CONFIRM_EXACT.contains(value) || CONFIRM_EXACT.contains(bare)) {
            return Kind.CONFIRM;
        }
        if (CANCEL_EXACT.contains(value) || CANCEL_EXACT.contains(bare)) {
            return Kind.CANCEL;
        }
        if (EXIT_EXACT.contains(value)) {
            return Kind.EXIT;
        }
        if (REPEAT_WORDS.stream().anyMatch(value::contains)) {
            return Kind.REPEAT;
        }
        if (HELP_WORDS.stream().anyMatch(value::contains)) {
            return Kind.HELP;
        }
        return Kind.COMMAND;
    }

    /**
     * 把答复整理成适合朗读的短句。
     * <p>
     * 屏幕上的 Markdown 表格、引用、链接念出来是噪声；老人也记不住三百字。
     * 保留前两三句结论，细节引导看屏幕。
     */
    public static String spoken(String reply, int maxLength) {
        if (reply == null || reply.isBlank()) {
            return "";
        }
        String text = reply
                .replaceAll("```[\\s\\S]*?```", " ")
                .replaceAll("!\\[[^]]*]\\([^)]*\\)", "")
                .replaceAll("\\[([^]]+)]\\([^)]*\\)", "$1")
                .replaceAll("https?://\\S+", "")
                .replaceAll("[|>`*#_~]", "")
                .replaceAll("\\s+", " ")
                .trim();
        if (text.isEmpty()) {
            return "";
        }
        int limit = Math.max(40, maxLength);
        if (text.length() <= limit) {
            return text;
        }
        String head = text.substring(0, limit);
        int cut = Math.max(
                Math.max(head.lastIndexOf('。'), head.lastIndexOf('！')),
                Math.max(head.lastIndexOf('？'), head.lastIndexOf('；')));
        if (cut >= limit / 2) {
            return head.substring(0, cut + 1);
        }
        return head + "…";
    }

    public static String spoken(String reply) {
        return spoken(reply, 170);
    }

    /** 去掉「小犀 / 小西 / 灵犀」等唤醒词；只处理句首，正文提到产品名不算 */
    public static String stripWakeWord(String text, Collection<String> wakeWords) {
        if (text == null || text.isBlank()) {
            return "";
        }
        List<String> words = new ArrayList<>();
        if (wakeWords != null) {
            words.addAll(wakeWords);
        }
        // ASR 高频同音写法：不依赖配置，避免换名字后这些写法就识别不了
        words.addAll(List.of("小犀", "小西", "小希", "小熙", "小溪", "小锡",
                "灵犀", "灵西", "灵希", "灵溪", "凌西", "凌希",
                "守护", "首护", "守户",
                "小灵", "小玲", "晓玲", "小凌", "小龄"));
        WakeWordDetector.Result result = WakeWordDetector.detect(text, 0, new LinkedHashSet<>(words));
        if (result.woke()) {
            return result.command();
        }
        return text;
    }

    /**
     * 中文数字转阿拉伯数字：只在「数字 + 单位」的语境下转换。
     * 「一下」「一样」「一起」没有单位，保持原样。
     */
    static String normalizeNumbers(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        Matcher matcher = CN_NUMBER_WITH_UNIT.matcher(text);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            Integer value = chineseNumber(matcher.group(1));
            if (value == null) {
                continue;
            }
            out.append(text, last, matcher.start()).append(value);
            last = matcher.end();
        }
        out.append(text.substring(last));
        // 「8点半」→「8点30分」，工具的时间解析只认数字
        Matcher half = HALF_CLOCK.matcher(out);
        String result = half.replaceAll("$1点30分");
        // 「8点一刻」保持原样：parseClock 已支持
        return result;
    }

    private static Integer chineseNumber(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String value = raw.replace("两", "二");
        if ("十".equals(value)) {
            return 10;
        }
        int ten = value.indexOf('十');
        if (ten >= 0) {
            int high = ten == 0 ? 1 : digit(value.charAt(0));
            int low = ten == value.length() - 1 ? 0 : digit(value.charAt(value.length() - 1));
            if (high < 0 || low < 0) {
                return null;
            }
            return high * 10 + low;
        }
        if (value.length() == 1) {
            int number = digit(value.charAt(0));
            return number < 0 ? null : number;
        }
        return null;
    }

    private static int digit(char c) {
        return switch (c) {
            case '零' -> 0;
            case '一' -> 1;
            case '二' -> 2;
            case '三' -> 3;
            case '四' -> 4;
            case '五' -> 5;
            case '六' -> 6;
            case '七' -> 7;
            case '八' -> 8;
            case '九' -> 9;
            default -> -1;
        };
    }

    private static String stripFillers(String text) {
        String value = text.trim();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String filler : LEADING_FILLERS) {
                if (value.startsWith(filler)) {
                    value = value.substring(filler.length()).trim();
                    value = EDGE_PUNCT.matcher(value).replaceAll("");
                    changed = true;
                    break;
                }
            }
        }
        for (String filler : TRAILING_FILLERS) {
            while (value.endsWith(filler)) {
                value = value.substring(0, value.length() - filler.length()).trim();
            }
        }
        return value;
    }

    /** 全角转半角：语音识别有时会把数字/冒号输出成全角 */
    private static String toHalfWidth(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u3000') {
                sb.append(' ');
            } else if (c >= '！' && c <= '～') {
                sb.append((char) (c - 0xFEE0));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String compact(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase(Locale.ROOT).replaceAll("[\\s，。！？、,.!?；;：:]", "");
    }
}