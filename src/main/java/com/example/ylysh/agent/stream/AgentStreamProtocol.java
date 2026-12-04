package com.example.ylysh.agent.stream;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 智能体流式事件协议 v1（迭代4 I4-001 冻结）。
 * <p>
 * 事件顺序：{@code meta → (reset → delta* | step*) → evidence? → done}，异常时为 {@code error}。
 * 后端只允许发送本类登记的事件名，禁止各服务自行拼写自由文本；
 * 新增事件必须先在本类登记，再同步 {@code ylysh-web/src/constants/agentStream.js}。
 * <p>
 * 终态语义：
 * <ul>
 *   <li>{@code done}：正常结束，{@code finishReason=completed}，可携带完整结果；</li>
 *   <li>{@code error}：异常结束，{@code finishReason=failed}，携带 {@code message}；</li>
 *   <li>客户端主动中断（abort）或 60 秒超时视为 {@code cancelled}，服务端不再保证补发终态事件，
 *       前端以连接关闭作为结束信号。</li>
 * </ul>
 */
public final class AgentStreamProtocol {

    /** 协议版本，随 meta/done/error 下发，前端据此判断契约是否匹配 */
    public static final String VERSION = "v1";

    /** 会话元信息：sessionId、resumed、protocol 等 */
    public static final String EVENT_META = "meta";
    /** 增量文本片段：{@code {text}} */
    public static final String EVENT_DELTA = "delta";
    /** 清空已渲染内容，通常出现在 meta 之后或非增量答复前 */
    public static final String EVENT_RESET = "reset";
    /** 单次工具调用记录：见 {@link #STEP_SUCCESS} / {@link #STEP_FAILED} */
    public static final String EVENT_STEP = "step";
    /**
     * 证据链：工具步骤、知识引用、事实校验结果。
     * <p>
     * 只下发可核验依据，不下发模型原始思维链（reasoning_content），
     * 避免泄露提示词、诱导过度信任或产生合规风险。
     */
    public static final String EVENT_EVIDENCE = "evidence";
    /** 终态：完整答复、工具轨迹与元信息 */
    public static final String EVENT_DONE = "done";
    /** 终态：错误提示 {@code {message}} */
    public static final String EVENT_ERROR = "error";

    public static final Set<String> EVENTS = Set.of(
            EVENT_META, EVENT_DELTA, EVENT_RESET, EVENT_STEP, EVENT_EVIDENCE,
            EVENT_DONE, EVENT_ERROR);

    /** 协议版本字段名 */
    public static final String FIELD_PROTOCOL = "protocol";
    /** 终态原因字段名，仅 done/error 携带 */
    public static final String FIELD_FINISH_REASON = "finishReason";

    public static final String FINISH_COMPLETED = "completed";
    public static final String FINISH_FAILED = "failed";
    public static final String FINISH_CANCELLED = "cancelled";

    /** 步骤成功 */
    public static final String STEP_SUCCESS = "success";
    /** 步骤失败，答复必须显式降级，不得当作正常结果 */
    public static final String STEP_FAILED = "failed";

    private AgentStreamProtocol() {
    }

    /** 事件名是否已登记，未登记的事件不允许下发 */
    public static boolean isEvent(String event) {
        return event != null && EVENTS.contains(event);
    }

    /** 是否为终态事件 */
    public static boolean isTerminal(String event) {
        return EVENT_DONE.equals(event) || EVENT_ERROR.equals(event);
    }

    /**
     * 为 meta/done/error 补充协议版本与终态原因；已有显式值时不覆盖。
     * 其他事件原样返回，避免给 delta 增加无意义字段。
     */
    public static Object decorate(String event, Object data) {
        if (!(data instanceof Map<?, ?> source)) {
            return data;
        }
        // 只有 meta 与终态事件带协议信封，delta/step/reset 保持原样，避免冗余字段
        if (!EVENT_META.equals(event) && !isTerminal(event)) {
            return data;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        source.forEach((key, value) -> payload.put(String.valueOf(key), value));
        payload.putIfAbsent(FIELD_PROTOCOL, VERSION);
        if (EVENT_DONE.equals(event)) {
            payload.putIfAbsent(FIELD_FINISH_REASON, FINISH_COMPLETED);
        } else if (EVENT_ERROR.equals(event)) {
            payload.putIfAbsent(FIELD_FINISH_REASON, FINISH_FAILED);
        }
        return payload;
    }
}