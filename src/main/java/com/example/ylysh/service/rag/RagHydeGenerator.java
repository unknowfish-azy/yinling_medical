package com.example.ylysh.service.rag;

import com.example.ylysh.service.LlmClientService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * HyDE（Hypothetical Document Embeddings）：让模型先写一段「假设答案」，再用它的向量去检索。
 * <p>
 * 解决的是「问法口语、知识库书面」的错配：用户问「管子松了怎么办」，知识库写的是
 * 「鼻胃管固定」，直接拿问题向量去检索常常差一截；先写出一段像知识库条目的假设答案，
 * 向量就落在同一片语义空间里。
 * <p>
 * 成本与风险控制：
 * <ul>
 *   <li>默认关闭（{@code care.rag.hyde.enabled=false}）：需要额外一次轻量模型调用；</li>
 *   <li>只做检索线索，假设答案<b>绝不进提示词、不进答复</b>，不会把模型编的内容带给用户；</li>
 *   <li>任何失败（未启用/模型不可用/返回过短/超时）都返回 {@code null}，主链路不受影响。</li>
 * </ul>
 */
@Slf4j
@Component
public class RagHydeGenerator {

    private final LlmClientService llmClient;

    @Value("${care.rag.hyde.enabled:true}")
    private boolean enabled = true;

    @Value("${care.rag.hyde.max-chars:120}")
    private int maxChars = 120;

    @Autowired
    public RagHydeGenerator(LlmClientService llmClient) {
        this.llmClient = llmClient;
    }

    /** 测试用：显式指定开关，避免依赖 Spring 注入 */
    RagHydeGenerator(LlmClientService llmClient, boolean enabled) {
        this.llmClient = llmClient;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /**
     * 生成假设答案文本；不可用时返回 {@code null}。
     *
     * @param question 用户原问题（可以是本轮改写后的检索词）
     */
    public String hypothetical(String question) {
        if (!enabled || llmClient == null || question == null || question.isBlank()) {
            return null;
        }
        try {
            if (!llmClient.isAvailable()) {
                return null;
            }
            // 轻量通道 + 低温度：只要一段稳定的书面表述，不需要创造性
            String reply = llmClient.chat(messages(question), List.of(), 0.3, true).content();
            String text = reply == null ? "" : reply.trim();
            if (text.length() < 8) {
                // 模型只回了「好的」这类短句时没有检索价值，当作不可用
                return null;
            }
            return text.length() > maxChars ? text.substring(0, maxChars) : text;
        } catch (Exception e) {
            log.debug("HyDE 假设答案生成失败，本次只用原问题检索：{}", e.getMessage());
            return null;
        }
    }

    private static List<Map<String, Object>> messages(String question) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", RagPrompt.hyde()));
        messages.add(Map.of("role", "user", "content", "用户问题：" + question));
        return messages;
    }
}
