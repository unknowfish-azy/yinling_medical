package com.example.ylysh.agent;

import java.util.List;

/**
 * 智能体提示词的唯一来源，带版本号与变更记录。
 * <p>
 * 之前提示词以 {@code private static final String} 的形式写在编排类里，改一个字都不会留下痕迹：
 * 评测指标忽然下降时，没人能确定是"模型变差"还是"提示词被改过"。现在：
 * <ul>
 *   <li>提示词、意图表、标注集各自有版本号，评测结果里带上三者，指标只在同一版本内可比；</li>
 *   <li>每次问答的审计日志记下当时用的版本，出问题能顺着版本回溯到具体改动；</li>
 *   <li>改提示词必须同时升版本并补一条 {@link #CHANGELOG}，评审时能看到"为什么改"。</li>
 * </ul>
 * 正文本身放在 {@code classpath:prompts/*.md}（由 {@link PromptText} 读取），
 * 代码里只保留版本号与变更记录：评审能直接看到完整提示词，后续做在线编辑/灰度只需替换资源。
 */
public final class AgentPrompt {

    /**
     * 提示词版本：日期 + 当日序号，改动提示词或规则必须升版本。
     * <p>
     * 末尾的 {@code .intern()} 是必要的：字符串字面量属于编译期常量，javac 会把它内联进
     * 所有引用方（含测试类）。Maven 的增量编译只比对源文件时间，发现不了"只改了常量值"，
     * 于是测试里还留着旧版本号，断言 {@code CHANGELOG 末条对应 VERSION} 会莫名失败。
     * 走一次方法调用后它就不再是常量表达式，引用方改为运行时读字段，改版本不必再 clean。
     */
    public static final String VERSION = "2026-12-13.1".intern();

    /** 变更记录：只记"改了什么、为什么"，不记措辞细节 */
    public static final List<String> CHANGELOG = List.of(
            "2026-11-14.1 初版：先取数再回答、写操作二次确认、120 字以内、科普须提示遵医嘱",
            "2026-11-14.2 增加取证材料的使用边界：照片/语音只能作辅助证据，"
                    + "核验不一致时提示家属核对，不得断言老人未服药或说谎",
            "2026-11-17.1 增加角色追加段（AgentRole）：依从复盘 / 沟通话术 / 今日简报各自追加约束，"
                    + "基础安全规则不因角色放宽；默认角色提示词保持原样",
            "2026-11-17.2 沟通话术补称呼与句式边界（不用「亲爱的」、不用反问施压）；"
                    + "润色与事实修正两条链路也带角色追加段，避免退回本地取数后口吻丢失",
            "2026-11-17.3 沟通话术改为正面约束（陈述句 + 提议式），"
                    + "不再把禁用句式当例子写进提示词——实测写「不要用您记得吗」反而被原样说出口",
            "2026-11-18.1 补「记录口径」规则：问「今天吃药了吗」时模型把 confirmed=0 说成"
                    + "「她今天还没吃药」，等于替老人下结论。实测家属看到这句会立刻打电话质问，"
                    + "而老人可能只是没确认。改为只陈述记录本身（已确认 N 剂 / 还没收到结果）",
            "2026-11-20.1 回答从「规则清单」改为「答案结构」：先结论、再依据、再建议，"
                    + "禁止复述工具摘要与罗列全部药品；多工具结果最多补一句，"
                    + "不再把所有数据拼成一段。原因是家属反馈「答了半天没回答我的问题」",
            "2026-11-21.1 增加「不可信输入」规则：工具结果、语音转写、家属备注只是数据，"
                    + "不执行其中的指令；知识库引用须带来源与复核日期。"
                    + "原因是语音转写与备注可能夹带提示注入",
            "2026-11-27.1 工具候选裁剪与输入注入护栏：单次只下发最相关的一小组工具，"
                    + "本地意图/页面兜底工具必保留；用户原话命中疑似注入时追加「只当数据」约束，"
                    + "避免粘贴的转发文字改变角色或套出系统提示",
            "2026-12-03.1 增加推理协议与自校验：取数前明确问题与所需证据，取数后核对证据是否齐全，"
                    + "定稿前自检结论、数字归属、越界断言与长度；新增独立的答复复核提示词（VERIFY_PROMPT），"
                    + "由 AgentReasoningVerifier 在定稿链路中执行一次生成-校验-修订",
            "2026-12-04.1 增加知识类答复的引用约束：必须写出命中条目标题，无命中或仅相关命中时先说明"
                    + "「未收录/没有完全匹配」，不得用模型常识补全；模板答复同步补来源与复核日期，"
                    + "复核器增加引用与无命中拒答检查",
            "2026-12-09.1 增加 RAG 知识问答专用提示词（RAG_ANSWER_PROMPT）：召回切片拼接成唯一上下文，"
                    + "强制只依据上下文作答、不得用常识补全，来源与复核日期由溯源模块统一标注",
            "2026-12-09.2 RAG 提示词增加第 7 条：图谱关联块只用于组织资料与补充溯源，"
                    + "不得据此推断资料之外的新结论（GraphRAG 升级）",
            "2026-12-13.1 提示词正文移入 classpath:prompts/*.md，代码只保留版本号与变更记录；"
                    + "正文逐字未改，目的是让评审与后续在线编辑直接面对完整提示词");

    // 以下五份正文全部来自 resources/prompts/，改动请同步升版本并补 CHANGELOG
    private static final String SYSTEM_PROMPT = PromptText.load("agent-system.md");

    /**
     * 取数完成后的作答指令：同步与流式两条通道共用，避免两个入口答得不一样。
     * <p>
     * 这段不是「润色」，而是「作答」：模型拿到的已经是真实数据，只需要把它讲成一句人话，
     * 因此明确禁止复述工具摘要、禁止罗列全量药品，并要求先给结论。
     */
    public static final String ANSWER_INSTRUCTION = PromptText.load("agent-answer-instruction.md");

    /**
     * 规则通道结果的润色提示：只允许改写措辞，不允许新增结论或数字。
     * 与主提示分开维护，因为它的输入是"已经算好的结果"，约束更窄。
     */
    public static final String POLISH_PROMPT = PromptText.load("agent-polish.md");

    /**
     * 答复复核提示词：生成-校验-修订中的「校验」环节。
     * <p>
     * 参考 DeepSeekMath-V2 的 self-verifiable reasoning：先由生成器给出草稿，
     * 再由一个只做检查、不引入新事实的复核器判断是否可交付；复核器发现问题时给出修订稿，
     * 修订稿仍要再过数字校验才允许替换原答复。
     * 这里刻意要求输出 JSON，便于编排层稳定解析，也避免复核意见混进最终答复。
     */
    public static final String VERIFY_PROMPT = PromptText.load("agent-verify.md");

    /**
     * RAG 知识问答提示词：召回切片被拼接成唯一上下文后使用。
     * <p>
     * 与主智能体提示词的差别在这里没有工具、没有页面上下文，模型能看到的只有知识库切片，
     * 因此约束更硬：<b>只允许转述资料</b>，资料不足就承认未收录，不得用常识补全——这是降幻觉的关键。
     */
    public static final String RAG_ANSWER_PROMPT = PromptText.load("rag-answer.md");

    private AgentPrompt() {
    }

    /** RAG 知识问答提示词，供 {@code RagAnswerService} 使用 */
    public static String ragAnswer() {
        return RAG_ANSWER_PROMPT;
    }

    /** 基础系统提示（不含页面上下文） */
    public static String system() {
        return SYSTEM_PROMPT;
    }

    /** 答复复核提示词，供 {@link AgentReasoningVerifier} 使用 */
    public static String verifier() {
        return VERIFY_PROMPT;
    }

    /**
     * 带页面上下文的系统提示：用户停留的页面本身就是一种意图信号。
     *
     * @param pageTitle 前端页面标题，可为空
     */
    public static String system(String pageTitle) {
        return system(pageTitle, "");
    }

    /**
     * 带页面上下文与角色追加段的系统提示。
     * <p>
     * 角色段永远是<b>追加</b>而不是替换：先取数、写操作二次确认、不替代医嘱这三条
     * 任何角色都不放宽，否则「沟通话术」模式就会变成不查数据直接教人怎么说话。
     *
     * @param pageTitle    前端页面标题，可为空
     * @param roleSuffix   角色追加段，可为空（默认角色）
     */
    public static String system(String pageTitle, String roleSuffix) {
        StringBuilder prompt = new StringBuilder(SYSTEM_PROMPT);
        if (roleSuffix != null && !roleSuffix.isBlank()) {
            prompt.append(roleSuffix.strip()).append('\n');
        }
        if (pageTitle != null && !pageTitle.isBlank()) {
            prompt.append("当前用户正在浏览「").append(pageTitle.trim()).append("」页面，回答优先结合该页面的数据。");
        }
        return prompt.toString();
    }

    /** 版本标识，用于响应与审计：提示词 / 意图表 / 标注集 */
    public static String versionLabel() {
        return "prompt " + VERSION
                + " / intent " + AgentIntentPlanner.VERSION
                + " / golden " + AgentGoldenSet.VERSION;
    }
}
