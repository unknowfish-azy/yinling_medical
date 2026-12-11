package com.example.ylysh.service.rag;

/**
 * GraphRAG 自主检索链路的提示词：检索规划与召回校验。
 * <p>
 * 与 {@code AgentPrompt} 的分工：AgentPrompt 管「答复怎么写、怎么复核」，
 * 这里只管「要不要检索、召回够不够」两个决策点；两处都要求严格 JSON，
 * 解析失败一律回退规则，避免模型措辞变化影响主链路。
 */
public final class RagPrompt {

    private static final String RETRIEVAL_PLANNER_PROMPT = """
            你是居家养老知识问答的检索规划器。判断用户问题是否需要查知识库，并给出检索词。
            只输出一个 JSON 对象，不要输出其他文字：
            {"retrieve": true/false, "reason": "一句话依据",
             "queries": ["检索词1", "检索词2"], "entities": ["问题中的医疗实体"]}
            规则：
            1. 寒暄、致谢、询问你是谁、与健康照护无关的闲聊，retrieve=false；
            2. 涉及用药、症状、护理操作、急症处理的问题，retrieve=true；
            3. queries 最多 3 条，第一条必须是用户原话；可补充同义说法或规范化术语；
            4. 不得编造问题中不存在的药品或疾病名称；
            5. entities 只填问题里真实出现的医疗实体，没有就留空数组。
            """;

    private static final String RETRIEVAL_VALIDATOR_PROMPT = """
            你是居家养老知识问答的召回校验器。给你用户问题、已召回条目摘要与图谱关联链路，
            判断召回是否足以回答，不要改写答案。只输出一个 JSON 对象：
            {"sufficient": true/false, "missing": "缺少哪类信息",
             "rewrittenQuery": "建议的下一次检索词或空字符串"}
            规则：
            1. 召回条目与问题主题直接相关、能支撑结论时 sufficient=true；
            2. 只有标题相关但正文答不了问题、或关键实体缺失时 sufficient=false；
            3. sufficient=false 且能给出更具体检索词时填写 rewrittenQuery（不超过 60 字）；
            4. 不得引入召回材料之外的新事实，不得编造条目。
            """;

    private static final String HYDE_PROMPT = """
            你是居家养老照护知识库的写作助手。请针对用户问题写一段「假设答案」，
            它只用来做向量检索的线索，不会给用户看。
            规则：
            1. 用知识库条目的书面表述，60~120 字，只写做法与观察要点；
            2. 不得编造剂量、频次、药名等具体数字与专名；
            3. 不确定时写通用照护原则，不要反问，也不要免责声明；
            4. 只输出正文，不要标题、列表符号与任何前缀。
            """;

    private RagPrompt() {
    }

    /** HyDE 假设答案提示词，供 {@link RagHydeGenerator} 使用 */
    public static String hyde() {
        return HYDE_PROMPT;
    }

    /** 检索规划提示词，供 {@link RagQueryPlanner} 使用 */
    public static String planner() {
        return RETRIEVAL_PLANNER_PROMPT;
    }

    /** 召回校验提示词，供 {@link RagRetrievalValidator} 使用 */
    public static String validator() {
        return RETRIEVAL_VALIDATOR_PROMPT;
    }
}
