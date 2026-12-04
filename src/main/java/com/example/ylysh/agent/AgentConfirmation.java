package com.example.ylysh.agent;

import java.util.regex.Pattern;

/**
 * 会话内二次确认：用户用一句话回复「确认 / 好的 / 取消」，不需要前端新按钮。
 * <p>
 * 只在当前用户存在未过期的待确认动作时才会被编排层使用，所以「好的」这类日常词
 * 不会误触发——没有待办时它仍按普通对话处理。
 */
public final class AgentConfirmation {

    public enum Action {
        CONFIRM, CANCEL, NONE
    }

    /** 取消优先判定：「先不要」里含「不要」，不能再被确认词抢走 */
    private static final Pattern CANCEL = Pattern.compile(
            "取消|算了|先不|不要了|别执行|别派|不转了|不转|暂不|不用了|停止");

    /** 确认词只认整句，避免「她好不好」因为含「好」被当成纯确认 */
    private static final Pattern CONFIRM = Pattern.compile(
            "确认|确定|同意|执行|派单|转吧|就这样|可以|行|好的|好|嗯|是的|对|ok");

    private static final int MAX_CONFIRM_LENGTH = 10;

    private AgentConfirmation() {
    }

    public static Action detect(String message) {
        if (message == null) {
            return Action.NONE;
        }
        String text = message.replaceAll("[\\s\\p{Punct}，。？！、；：]","").trim();
        if (text.isEmpty() || text.length() > MAX_CONFIRM_LENGTH) {
            return Action.NONE;
        }
        if (CANCEL.matcher(text).find()) {
            return Action.CANCEL;
        }
        // 整句匹配：单独回「好」「确认」「可以」才算；「她好不好」不会被误判
        if (CONFIRM.matcher(text).matches()) {
            return Action.CONFIRM;
        }
        // 略长一点的明确指令：「确认执行」「同意这么办」
        if (text.length() <= 6 && (text.contains("确认") || text.contains("执行吧")
                || text.contains("同意"))) {
            return Action.CONFIRM;
        }
        return Action.NONE;
    }
}
