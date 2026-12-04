package com.example.ylysh.agent;

import java.util.List;

/**
 * 上下文 token 估算：不依赖模型分词器，给出稳定、可测试的近似值。
 * <p>
 * 公式：{@code ceil(中文字数 / 1.5) + ceil(其他字符 / 4) + 12}。
 * 12 是每条消息的角色、分隔符等结构开销。估算只用于触发压缩，不用于计费。
 */
public final class AgentTokenEstimator {

    /** 每条消息的固定结构开销 */
    public static final int MESSAGE_OVERHEAD = 12;
    private static final double CJK_PER_TOKEN = 1.5;
    private static final double OTHER_PER_TOKEN = 4.0;

    private AgentTokenEstimator() {
    }

    /** 估算一段文本的 token 数；空文本返回固定结构开销 */
    public static int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return MESSAGE_OVERHEAD;
        }
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < text.length(); i++) {
            if (isCjk(text.charAt(i))) {
                cjk++;
            } else {
                other++;
            }
        }
        return (int) Math.ceil(cjk / CJK_PER_TOKEN)
                + (int) Math.ceil(other / OTHER_PER_TOKEN)
                + MESSAGE_OVERHEAD;
    }

    /** 一轮问答的估算：问题与答复各算一条消息 */
    public static int estimateTurn(AgentMemoryStore.Turn turn) {
        if (turn == null) {
            return MESSAGE_OVERHEAD * 2;
        }
        return estimate(turn.question()) + estimate(turn.answer());
    }

    /** 历史 + 摘要的总估算；摘要为空时按一条空消息计 */
    public static int estimateHistory(List<AgentMemoryStore.Turn> turns, String summary) {
        int total = estimate(summary);
        if (turns != null) {
            for (AgentMemoryStore.Turn turn : turns) {
                total += estimateTurn(turn);
            }
        }
        return total;
    }

    private static boolean isCjk(char ch) {
        return (ch >= '\u4e00' && ch <= '\u9fff')
                || (ch >= '\u3400' && ch <= '\u4dbf');
    }
}