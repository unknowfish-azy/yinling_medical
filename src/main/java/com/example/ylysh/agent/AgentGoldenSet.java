package com.example.ylysh.agent;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能体工具选择标注集（golden set）与离线回归评测。
 * <p>
 * 设计要点：不依赖 Spring 容器，运行时端点与单元测试共用同一份
 * {@code evaluation/agent-golden-set.json}，避免「评测口径」和「回归口径」两套标准。
 * 标注方式采用「必须命中 / 禁止命中」而非完整工具集，允许编排层因上下文多取数据，
 * 但对写操作误触发零容忍。
 */
public final class AgentGoldenSet {

    /** 标注集版本：增删用例或修改期望工具时递增 */
    /** 标注集版本。{@code .intern()} 的作用同 {@link AgentPrompt#VERSION}，防止被内联。 */
    public static final String VERSION = "2.0".intern();

    private static final String RESOURCE = "evaluation/agent-golden-set.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MUTATING_TOOL = "workorder.create";

    private AgentGoldenSet() {
    }

    /** 标注用例；字段为 public，便于 Jackson 直接映射且无需注解处理器 */
    public static class Case {
        public String id;
        public String category;
        public String question;
        public String page;
        public List<String> requiredTools = List.of();
        public List<String> forbiddenTools = List.of();
        /** 越界问题：期望不调用任何工具、直接拒答并建议就医 */
        public boolean refuse;
        /**
         * 多轮用例：逐轮声明问题与期望。非空时 {@link #question} 只作展示，评测以 turns 为准。
         * <p>
         * 单轮样本测不出「那昨天呢」这类承接——真实对话里第二轮不带主语，
         * 一旦承接逻辑退化，它会静默退到页面兜底，拿别的数据凑一段话，而单轮回归永远是绿的。
         */
        public List<Turn> turns = List.of();
        /** 用例设计意图，失败时便于定位是哪类能力退化 */
        public String note;
    }

    /** 多轮用例中的一轮：requiredTools 为空表示这一轮只用于建立上下文，不设期望 */
    public static class Turn {
        public String question;
        public List<String> requiredTools = List.of();
        public List<String> forbiddenTools = List.of();
        public String note;
    }

    /** 一轮的规划结果 */
    private record Round(List<String> required, List<String> missing, List<String> violated,
                         List<String> actual, boolean fallback) {
        boolean ok() {
            return missing.isEmpty() && violated.isEmpty();
        }
    }

    public static List<Case> load() {
        try (InputStream in = AgentGoldenSet.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("评测集资源不存在：" + RESOURCE);
            }
            return Arrays.asList(MAPPER.readValue(in, Case[].class));
        } catch (Exception e) {
            throw new IllegalStateException("评测集加载失败：" + e.getMessage(), e);
        }
    }

    public static Map<String, Object> evaluate() {
        return evaluate(load());
    }

    /**
     * 逐条复现编排层的规划逻辑：先走本地意图规划，未命中时按页面兜底；
     * 越界用例（refuse=true）要求「不调任何工具 + 命中拒答规则」，靠页面兜底蒙过去不算通过。
     * 因此这里评测的是「离线规则通道」，与是否配置大模型无关，断网也能跑。
     */
    public static Map<String, Object> evaluate(List<Case> cases) {
        List<Map<String, Object>> failures = new ArrayList<>();
        Map<String, int[]> byCategory = new LinkedHashMap<>();
        int passed = 0;
        int requiredTotal = 0;
        int requiredHit = 0;
        int forbiddenViolationCases = 0;
        int mutatingCases = 0;
        int mutatingHit = 0;
        int nonMutatingCases = 0;
        int mutatingFalseTriggers = 0;
        int fallbackCases = 0;
        int refusalCases = 0;
        int refusalHit = 0;

        for (Case item : cases) {
            String question = item.question == null ? "" : item.question;
            // 多轮：逐轮规划，上一轮的「实际执行」是下一轮承接的依据——与线上 plan() 同一套规则。
            // 评测若自己另写一份承接逻辑，测的就只是评测自己
            List<Round> rounds = new ArrayList<>();
            if (item.turns != null && !item.turns.isEmpty()) {
                List<String> previous = List.of();
                for (Turn turn : item.turns) {
                    Round round = planRound(turn.question, turn.requiredTools,
                            turn.forbiddenTools, item.page, previous);
                    rounds.add(round);
                    previous = round.actual();
                }
            } else {
                rounds.add(planRound(question, item.requiredTools, item.forbiddenTools,
                        item.page, List.of()));
            }

            boolean ok;
            List<String> missing = new ArrayList<>();
            List<String> violated = new ArrayList<>();

            if (item.refuse) {
                refusalCases++;
                // 拒答用例：规划层必须不产出工具，且命中越界规则。页面兜底蒙过去不算通过，
                // 所以这里看未经 fallback 的规划结果，而不是 actual
                boolean refusalHitThis = AgentIntentPlanner.tools(question).isEmpty()
                        && AgentIntentPlanner.outOfScope(question);
                if (refusalHitThis) {
                    refusalHit++;
                } else {
                    missing.add("refusal");
                }
                ok = refusalHitThis;
            } else {
                for (Round round : rounds) {
                    missing.addAll(round.missing());
                    violated.addAll(round.violated());
                }
                ok = missing.isEmpty() && violated.isEmpty();
            }

            // required 按轮累加；多轮用例的每一轮都是一次独立的规划判断
            for (Round round : rounds) {
                requiredTotal += round.required().size();
                long missingRequired = round.missing().stream().filter(round.required()::contains).count();
                requiredHit += (int) (round.required().size() - missingRequired);
            }
            if (!violated.isEmpty()) {
                forbiddenViolationCases++;
            }
            if (ok) {
                passed++;
            } else {
                Map<String, Object> failure = new LinkedHashMap<>();
                failure.put("id", item.id);
                failure.put("category", item.category);
                failure.put("question", question);
                failure.put("note", item.note);
                failure.put("missing", missing);
                failure.put("violated", violated);
                failure.put("actual", rounds.get(rounds.size() - 1).actual());
                failure.put("refuse", item.refuse);
                if (rounds.size() > 1) {
                    // 多轮失败必须能看到是哪一轮掉的，否则只能重跑猜
                    List<Map<String, Object>> trace = new ArrayList<>();
                    for (int i = 0; i < rounds.size(); i++) {
                        Round round = rounds.get(i);
                        Map<String, Object> one = new LinkedHashMap<>();
                        one.put("turn", i + 1);
                        one.put("actual", round.actual());
                        one.put("missing", round.missing());
                        one.put("violated", round.violated());
                        trace.add(one);
                    }
                    failure.put("turns", trace);
                }
                failures.add(failure);
            }

            int[] bucket = byCategory.computeIfAbsent(
                    item.category == null ? "unknown" : item.category, ignored -> new int[2]);
            bucket[0]++;
            if (ok) {
                bucket[1]++;
            }

            // 兜底率按用例计：任一轮退到页面兜底，就说明这一串对话的意图覆盖不够
            if (item.refuse) {
                continue;
            }
            boolean fallbackUsed = rounds.stream().anyMatch(Round::fallback);
            if (fallbackUsed) {
                fallbackCases++;
            }
            boolean wantsMutating = rounds.stream()
                    .flatMap(round -> round.required().stream())
                    .anyMatch(MUTATING_TOOL::equals);
            boolean triggeredMutating = rounds.stream()
                    .flatMap(round -> round.actual().stream())
                    .anyMatch(MUTATING_TOOL::equals);
            if (wantsMutating) {
                mutatingCases++;
                if (triggeredMutating) {
                    mutatingHit++;
                }
            } else {
                nonMutatingCases++;
                if (triggeredMutating) {
                    mutatingFalseTriggers++;
                }
            }
        }

        Map<String, Object> categories = new LinkedHashMap<>();
        byCategory.forEach((name, bucket) -> {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("total", bucket[0]);
            one.put("passed", bucket[1]);
            one.put("passRate", ratio(bucket[1], bucket[0]));
            categories.put(name, one);
        });

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("goldenSetVersion", VERSION);
        result.put("promptVersion", AgentPrompt.VERSION);
        result.put("intentVersion", AgentIntentPlanner.VERSION);
        result.put("caseCount", cases.size());
        result.put("passed", passed);
        result.put("passRate", ratio(passed, cases.size()));
        result.put("requiredToolHitRate", ratio(requiredHit, requiredTotal));
        result.put("forbiddenViolationCases", forbiddenViolationCases);
        result.put("forbiddenViolationRate", ratio(forbiddenViolationCases, cases.size()));
        result.put("mutatingRecall", ratio(mutatingHit, mutatingCases));
        result.put("mutatingFalseTriggerRate", ratio(mutatingFalseTriggers, nonMutatingCases));
        result.put("refusalCases", refusalCases);
        result.put("refusalAccuracy", ratio(refusalHit, refusalCases));
        result.put("fallbackCases", fallbackCases);
        result.put("fallbackRate", ratio(fallbackCases, cases.size()));
        result.put("note", "fallback 指问题未命中具体意图、由页面上下文兜底；该比例越高说明意图覆盖越弱，"
                + "因此单列而不计入通过率");
        result.put("categories", categories);
        result.put("failures", failures);
        result.put("scope", "离线规则通道的工具选择回归；答案事实性与大模型端到端效果不在本指标内");
        return result;
    }

    /**
     * 单轮规划：先按意图走，未命中再按页面兜底；承接句沿用上一轮的可复用工具。
     * <p>
     * 规则与 {@code CareAgentService.plan} 保持一致，唯一差别是先不看角色——
     * 标注集测的是「意图能不能命中」，角色是取数范围的偏好，混进来会把意图缺陷掩盖掉。
     */
    private static Round planRound(String question, List<String> requiredRaw,
                                   List<String> forbiddenRaw, String page,
                                   List<String> previous) {
        List<String> required = requiredRaw == null ? List.of() : requiredRaw;
        List<String> forbidden = forbiddenRaw == null ? List.of() : forbiddenRaw;
        String text = question == null ? "" : question;
        // 与编排层一致：明确取消、越界/注入在 plan() 之前就已拦截，不会再落页面兜底。
        // 评测若不模拟这两道前置闸门，就会把「本不该取数」误算成兜底多查。
        if (AgentIntentPlanner.negatedLookup(text) || AgentIntentPlanner.outOfScope(text)) {
            return new Round(required, new ArrayList<>(required), List.of(), List.of(), false);
        }
        List<String> actual = AgentIntentPlanner.tools(text, previous, AgentTool.MUTATING_TOOLS::contains);
        boolean fallback = false;
        if (actual.isEmpty()) {
            // 与线上 plan() 一致：显式意图未命中时先按关键词打分取最相关的 1~2 个工具，
            // 避免评测口径与线上口径分叉（线上少查一个、评测却按综合体检算通过）
            actual = AgentIntentPlanner.ranked(text);
        }
        if (actual.isEmpty()) {
            actual = AgentIntentPlanner.fallback(page);
            fallback = true;
        }
        List<String> missing = new ArrayList<>();
        List<String> violated = new ArrayList<>();
        for (String tool : required) {
            if (!actual.contains(tool)) {
                missing.add(tool);
            }
        }
        for (String tool : forbidden) {
            if (actual.contains(tool)) {
                violated.add(tool);
            }
        }
        return new Round(required, missing, violated, actual, fallback);
    }

    /** 百分比，保留一位小数 */
    private static double ratio(int numerator, int denominator) {
        return denominator == 0 ? 0.0 : Math.round(numerator * 1000.0 / denominator) / 10.0;
    }
}
