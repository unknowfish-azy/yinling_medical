package com.example.ylysh.service.rag;

import com.example.ylysh.agent.PromptText;

/**
 * RAG 各阶段的提示词集中定义。
 * <p>
 * 这些提示词都要求模型输出 JSON，便于编排层稳定解析；正文随提示词版本一起评估，
 * 改动措辞时需要在评测集上复跑并记录指标变化。
 * <p>
 * 正文放在 {@code classpath:prompts/rag-*.md}，由 {@link PromptText} 统一加载；
 * 这里只保留版本号，改正文时同步升 {@link #VERSION} 并记录变更。
 */
public final class RagPrompt {

    /** 当前提示词版本：改动任一提示词都要升版本，并在评测/审计里带上该版本 */
    public static final String VERSION = "2026-12-13.1";

    /**
     * 检索规划器提示词：判断是否为知识类问题、给出检索词。
     * <p>
     * 强调「不为了查而查」：一次工具调用有延迟和成本，问候与闲聊不应触发知识检索，
     * 否则用户说一句"你好"也要等一次模型往返。指代前文药品的问题按知识查询处理，
     * 因为这类问题实质是在问用药安全。
     */
    public static final String PLANNER = PromptText.load("rag-planner.md");

    /**
     * 召回校验器提示词：判断召回内容是否足以支撑回答。
     * <p>
     * 关键在 {@code ok=false}：没有证据时必须让链路拒答，而不是把"可能相关"的切片
     * 交给生成模型让它自由发挥——后者正是幻觉的来源。
     */
    public static final String VALIDATOR = PromptText.load("rag-validator.md");

    /**
     * HyDE 假设答案生成器提示词：为低召回问题补一路语义检索线索。
     * <p>
     * 只用于"主路命中不足"的场景，属于按需成本；末尾用 NO_RAG 兜住非知识类问题，
     * 避免为一句寒暄生成假设答案。
     */
    public static final String HYDE = PromptText.load("rag-hyde.md");

    private RagPrompt() {
    }

    /** 规划器提示词，供 {@code RagQueryPlanner} 使用 */
    public static String planner() {
        return PLANNER;
    }

    /** 校验器提示词，供 {@code RagRetrievalValidator} 使用 */
    public static String validator() {
        return VALIDATOR;
    }

    /** HyDE 生成器提示词，供 {@code RagHydeGenerator} 使用 */
    public static String hyde() {
        return HYDE;
    }
}
