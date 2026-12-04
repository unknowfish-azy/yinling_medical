package com.example.ylysh.service;

import java.util.ArrayList;
import java.util.List;

/**
 * 照护者负担评分（Zarit 简版 12 题）。
 * <p>
 * 每题 0–4 分，总分 0–48。评分只用于提示「照护者自己也需要被照护」，
 * 不是临床诊断，页面必须同时给出这一说明。
 */
public final class CaregiverScoring {

    public static final int QUESTION_COUNT = 12;
    public static final int MAX_PER_QUESTION = 4;

    /** 题目顺序固定，前端展示与后端建议按下标对应 */
    private static final String[] QUESTIONS = {
        "您是否觉得因为照顾老人，自己的时间不够用？",
        "您是否因为照顾老人而感到疲惫？",
        "您是否因为照顾老人而减少与朋友、亲戚的来往？",
        "您是否因为照顾老人而感到有压力？",
        "您是否因为照顾老人而影响了自己的健康？",
        "您是否因为照顾老人而感到孤立无援？",
        "您是否因为照顾老人而影响了工作或收入？",
        "您是否因为照顾老人而承受经济压力？",
        "您是否因为照顾老人而睡眠不足？",
        "您是否因为照顾老人而情绪低落？",
        "您是否因为照顾老人而没有属于自己的时间？",
        "您是否因为照顾老人而与家人关系紧张？"
    };

    /** 题目顺序固定，前端展示与后端建议按下标对应 */
    private static final String[] SUGGESTIONS = {
        "把照护拆成可委派的小任务，用家庭协作值班表把非核心事项交给其他成员。",
        "每天给自己留 30 分钟固定休息，必要时向社区申请喘息服务。",
        "每周安排一次与朋友或同事的联系，轮班时由其他家属接手。",
        "先处理用药与安全两类必须做的事，其余事项允许延后。",
        "先预约自己的体检或复诊，避免照护者带病照护。",
        "联系社区医生或网格员，加入照护者互助群，减少独自硬扛。",
        "与家人协商工作日值班，用远程提醒和告警替代全程陪护。",
        "了解长护险、社区补贴与慢病门诊报销政策，减少自费压力。",
        "夜间告警交给值班成员轮换，开启免打扰与早间摘要，保证连续睡眠。",
        "与家人或社区医生聊聊；情绪持续两周低落时建议寻求专业心理支持。",
        "每周固定半天由他人照护，提前在家庭协作里排班。",
        "用家庭协作明确分工与紧急联系人优先级，减少临时推诿与相互指责。"
    };

    public record Result(int score, String level, String levelText, List<String> suggestions) {
    }

    private CaregiverScoring() {
    }

    /** 量表题目，供前端渲染，避免前后端题目顺序不一致导致分数错位 */
    public static List<String> questions() {
        return List.of(QUESTIONS);
    }

    /** 校验答案是否为 12 个 0–4 的整数 */
    public static boolean valid(List<Integer> answers) {
        if (answers == null || answers.size() != QUESTION_COUNT) {
            return false;
        }
        return answers.stream().allMatch(item ->
                item != null && item >= 0 && item <= MAX_PER_QUESTION);
    }

    public static Result score(List<Integer> answers) {
        if (!valid(answers)) {
            throw new IllegalArgumentException("请完整回答 12 道题，每题 0–4 分");
        }
        int total = answers.stream().mapToInt(Integer::intValue).sum();
        String level;
        String levelText;
        if (total <= 10) {
            level = "low";
            levelText = "负担较低";
        } else if (total <= 20) {
            level = "mild";
            levelText = "轻度负担";
        } else if (total <= 30) {
            level = "moderate";
            levelText = "中度负担";
        } else {
            level = "high";
            levelText = "重度负担";
        }

        List<String> suggestions = new ArrayList<>();
        for (int i = 0; i < answers.size(); i += 1) {
            // 3 分及以上表示这一项已经明显影响生活，单独给出可执行建议
            if (answers.get(i) >= 3) {
                suggestions.add(SUGGESTIONS[i]);
            }
        }
        if (suggestions.isEmpty()) {
            suggestions.add("当前负担可控，保持现有分工；每周复盘一次，避免压力累积。");
        }
        if (total >= 21) {
            suggestions.add(0, "建议本周内与家人开一次分工短会，并联系社区医生了解可用的照护支持。");
        }
        return new Result(total, level, levelText, suggestions);
    }
}
