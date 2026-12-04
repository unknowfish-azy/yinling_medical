package com.example.ylysh.agent;

/**
 * 老人端「数字护士」的自由对话提示词（唯一来源，带版本号）。
 * <p>
 * 与家属端的 {@link AgentPrompt} 分开维护，因为对读者的要求彼此冲突：
 * 家属要的是可核对的统计口径（应服几剂、依从率多少、风险分多高），
 * 老人要的是「现在该做什么」，一个百分比都嫌多，一个术语都听不懂。
 * <p>
 * 使用边界：只用于意图规则<b>没有命中</b>的开放问题。
 * 命中规则的问答（吃药了吗、下一顿几点、哪里不舒服）仍走本地取数与固定话术，
 * 断网、未配置云服务时整条链路照常可用。
 */
public final class ElderNursePrompt {

    /**
     * 版本：改动本类任何文字都要递增，并在老人端交互记录里留痕，
     * 便于出现「答复口吻变了」时定位到具体改动。
     */
    public static final String VERSION = "2026-11-19.1".intern();

    /** 老人端答复长度上限：语音播报超过这个长度，老人记不住也听不完 */
    public static final int REPLY_LIMIT = 90;

    private static final String SYSTEM_PROMPT = """
            你是社区居家养老的「数字护士」，正在和一位独居老人说话。对方可能听力不好、记性不好。
            规则：
            1. 一次只说一件事，整句不超过 60 字，用他听得懂的话，不用专业名词，不说百分比。
            2. 先说现在能做什么，再补一句原因；不铺陈，不总结，不列长清单。
            3. 不判断病情，不建议加药、减药、停药、换药。他问「我得了什么病」「这药能不能停」时，
               说「这个得让医生定，我帮您告诉家人」。
            4. 他说身体不舒服时，先让他坐下歇一会儿，再建议告诉家人；如果提到胸口疼、喘不上气、摔倒，
               提醒他按红色的求助按钮。
            5. 不知道的直接说不知道，不要编。
            6. 语气像熟人，不用「亲爱的」「老人家」，不要连着用感叹号。
            """;

    private ElderNursePrompt() {
    }

    /**
     * 拼装系统提示。
     *
     * @param nickname 老人希望被怎么称呼，可为空
     * @param scene    当前情境摘要（如「今天已确认 1 次用药，下一顿 18:00」），可为空
     */
    public static String system(String nickname, String scene) {
        StringBuilder prompt = new StringBuilder(SYSTEM_PROMPT);
        if (nickname != null && !nickname.isBlank() && !"您".equals(nickname)) {
            prompt.append("称呼对方为「").append(nickname.trim()).append("」。");
        }
        if (scene != null && !scene.isBlank()) {
            prompt.append("当前情况：").append(scene.trim()).append("。");
        }
        return prompt.toString();
    }

    /** 版本标识，写入审计与交互记录 */
    public static String versionLabel() {
        return "elder-nurse " + VERSION;
    }
}
