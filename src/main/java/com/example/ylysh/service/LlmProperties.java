package com.example.ylysh.service;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 大模型配置：主端点 + 备用端点链。
 * <p>
 * 为什么要有备用端点：云上大模型是外部依赖，限流、欠费、地域故障都会让主端点整体不可用。
 * 之前只有一个端点，一失败整条问答链路就退回规则引擎；有了备用端点，
 * 主端点失败时可以先换一家继续答，规则引擎变成最后一道兜底而不是第一反应。
 * <p>
 * 备用端点用 YAML 列表声明（环境变量不方便表达列表），格式见 {@code application.yml} 的
 * {@code agent.llm.fallbacks}；endpoint 或 model 留空的条目会被自动忽略，便于用 Profile 覆盖。
 */
@Data
@Component
@ConfigurationProperties(prefix = "agent.llm")
public class LlmProperties {

    /** 总开关：关闭时所有调用直接抛错，由上层降级 */
    private boolean enabled = false;

    /** 主端点（OpenAI 兼容），如 https://api.modelarts-maas.com/v1 */
    private String endpoint = "";

    private String apiKey = "";

    private String model = "";

    /**
     * 轻量模型（可选）：短问题、结果润色等低复杂度调用走这里，降低时延与成本。
     * 留空则全部走 {@link #model}，不影响现有部署。
     */
    private String lightModel = "";

    /** 展示用的提供方标签，如 modelarts / pangu / openai */
    private String provider = "auto";

    /**
     * 推理强度：low / medium / high，仅对支持 {@code reasoning_effort} 的推理模型发送。
     * <p>
     * 留空表示请求体不带该字段，普通对话模型（deepseek-chat、pangu-chat 等）不受影响；
     * 配置后推理模型会在回答前投入更多思考预算，适合复杂取数与多约束问答。
     */
    private String reasoningEffort = "";

    private int timeoutSeconds = 20;

    /**
     * 轻量模型专用超时（秒），留空或小于等于 0 时继承 {@link #timeoutSeconds}。
     * <p>
     * 短问、润色、结构化抽取这类调用期望快速返回，用同一个 20 秒上限会让一次卡顿
     * 把会话拖满；单独收紧后，轻量调用更快失败并回退主模型/规则通道。
     */
    private Integer lightTimeoutSeconds;

    /** 输入单价：每百万 token 费用，用于成本归集；0 表示不计价（成本列留空） */
    private double costPerMillionInput = 0;

    /** 输出单价：每百万 token 费用，口径同 {@link #costPerMillionInput} */
    private double costPerMillionOutput = 0;

    private int maxTokens = 500;

    /**
     * 核采样阈值 top_p：只保留累计概率前 topP 的候选词，收紧长尾、减少「跑题式」补全。
     * <p>
     * 0 表示请求体不带该字段（沿用服务端默认），避免个别网关不识别导致 400。
     * 温度为 0 时该参数不生效，因此不影响结构化抽取类调用。
     */
    private double topP = 0;

    /**
     * 重复惩罚：大于 1 抑制复读，缓解长回复绕圈、同一句话换着说。
     * <p>
     * 0 表示不发送。该字段不是 OpenAI 标准参数，只有 llama.cpp / vLLM 等兼容层支持，
     * 云端网关不识别时请保持 0，否则可能整次调用被拒。
     */
    private double repetitionPenalty = 0;

    /** 存在惩罚：大于 0 鼓励覆盖新话题；0 表示不发送（OpenAI 标准参数） */
    private double presencePenalty = 0;

    /** 向量模型，留空则知识库只用关键词检索 */
    private String embeddingModel = "";

    /** 路由策略：priority=按配置顺序；least-inflight=同优先级内按当前并发最少优先 */
    private String routing = "priority";

    /** 轻量模型调用失败时，是否在同一端点回退主模型再试一次 */
    private boolean lightFallbackToPrimary = true;

    /** 备用端点，按声明顺序尝试 */
    private List<Fallback> fallbacks = new ArrayList<>();

    private Circuit circuit = new Circuit();

    private Retry retry = new Retry();

    /** 一个备用端点 */
    @Data
    public static class Fallback {

        /** 展示名，如 deepseek / spark；留空则用 model 代替 */
        private String name;

        private String endpoint;

        private String apiKey;

        private String model;

        /** 留空继承主端点配置 */
        private Integer timeoutSeconds;

        private Integer maxTokens;

        private String embeddingModel;
    }

    /** 熔断参数：连续失败几次开始冷却、冷却多久 */
    @Data
    public static class Circuit {

        private int failureThreshold = 2;

        private int cooldownSeconds = 60;
    }

    /**
     * 传输层瞬断重试参数（P0）：连接被重置、连接/读取超时、429 与 5xx 时先在原端点重试。
     * <p>
     * 退避按指数增长：第 n 次重试等待 {@code baseDelayMs * 2^(n-1)}，并以 {@code maxDelayMs} 封顶。
     * 401/403/404 这类配置或权限错误不重试，重试只会放大错误与费用。
     */
    @Data
    public static class Retry {

        /** 单端点最多尝试次数（含首次），小于 1 时按 1 处理 */
        private int maxAttempts = 3;

        /** 首次重试等待毫秒 */
        private long baseDelayMs = 300;

        /** 单次重试等待上限毫秒，避免退避过长拖垮会话 */
        private long maxDelayMs = 2000;
    }
}
