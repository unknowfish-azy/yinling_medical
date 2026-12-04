package com.example.ylysh.service;

import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.entity.MedicationPlan;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用药冲突检测：内置老年慢病常见药物相互作用规则库 v1。
 * <p>
 * 规则以「关键词命中」方式匹配药品名称，因此可兼容「阿司匹林」「阿司匹林肠溶片」
 * 「拜阿司匹灵」等不同写法；同时对比该老人已启用的用药计划，命中后返回
 * 「药品A + 药品B 慎用」的提示、风险原因与处置建议。
 * <p>
 * 规则库为演示用精简版，生产环境应替换为医院药师审核的完整相互作用知识库。
 */
@Service
@RequiredArgsConstructor
public class DrugInteractionService {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 一条相互作用规则：两侧关键词任一侧命中新药、另一侧命中已有药品即判定冲突。
     */
    private record Rule(String level, String category, String effect, String advice,
                        String[] sideA, String[] sideB) {
    }

    /**
     * 规则的只读出口（用药知识图谱用）。
     * <p>
     * 图谱的「药—药」风险边直接来自这份规则，不再单独维护一份，
     * 免得改了规则忘了改图，家属看到的图和真正拦截时用的规则不是一回事。
     */
    public record InteractionRule(String level, String category, String effect, String advice,
                                  List<String> sideA, List<String> sideB) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule("high", "出血风险",
                    "两者均影响凝血功能，联用会显著增加消化道出血甚至颅内出血的风险。",
                    "如必须联用，请遵医嘱定期监测凝血功能（INR）与大便颜色，出现黑便立即就医。",
                    new String[]{"阿司匹林", "拜阿司匹灵", "乙酰水杨酸"},
                    new String[]{"华法林", "华法令"}),
            new Rule("high", "消化道出血",
                    "阿司匹林与布洛芬等非甾体抗炎药联用，会削弱抗血小板效果并加重胃黏膜损伤。",
                    "尽量避免同时服用；确需止痛时与医生确认替代方案，并加用胃黏膜保护剂。",
                    new String[]{"阿司匹林", "拜阿司匹灵"},
                    new String[]{"布洛芬", "双氯芬酸", "吲哚美辛", "洛索洛芬", "萘普生"}),
            new Rule("high", "乳酸酸中毒",
                    "二甲双胍与含碘造影剂同用可能诱发急性肾损伤与乳酸酸中毒。",
                    "做增强 CT / 造影检查前需暂停二甲双胍，检查后 48 小时复查肾功能再恢复。",
                    new String[]{"二甲双胍"},
                    new String[]{"造影剂", "碘佛醇", "碘海醇", "碘克沙醇"}),
            new Rule("high", "横纹肌溶解",
                    "他汀类药物与大环内酯类抗菌药联用会升高他汀血药浓度，可能引起肌肉溶解。",
                    "换用不经该酶代谢的抗菌药，或用药期间监测肌酸激酶与肌痛症状。",
                    new String[]{"阿托伐他汀", "辛伐他汀", "瑞舒伐他汀", "洛伐他汀"},
                    new String[]{"克拉霉素", "红霉素", "阿奇霉素", "伊曲康唑", "酮康唑"}),
            new Rule("medium", "抗凝作用增强",
                    "部分抗菌药会抑制华法林代谢，使 INR 升高、出血风险增加。",
                    "联用期间加密监测 INR，出现牙龈出血、皮下瘀斑及时联系医生。",
                    new String[]{"华法林", "华法令"},
                    new String[]{"阿莫西林", "头孢", "左氧氟沙星", "莫西沙星", "甲硝唑"}),
            new Rule("medium", "血压过低",
                    "西柚（柚子）汁会抑制钙通道阻滞剂代谢，使降压作用过强导致头晕、跌倒。",
                    "服药期间避免饮用西柚汁，起床、起身动作放慢，监测血压。",
                    new String[]{"硝苯地平", "氨氯地平", "非洛地平", "尼莫地平"},
                    new String[]{"西柚", "柚子", "葡萄柚"}),
            new Rule("medium", "洋地黄中毒",
                    "排钾利尿剂会降低血钾，增加地高辛中毒风险（恶心、视物发黄、心律失常）。",
                    "遵医嘱补钾并定期查电解质，出现恶心、心慌立即停药就医。",
                    new String[]{"地高辛"},
                    new String[]{"呋塞米", "氢氯噻嗪", "托拉塞米"}),
            new Rule("medium", "高钾血症",
                    "ACEI/ARB 类降压药与保钾利尿剂或钾剂联用，可能导致血钾过高。",
                    "联用需定期复查血钾与肾功能，避免自行补钾。",
                    new String[]{"卡托普利", "依那普利", "缬沙坦", "氯沙坦", "厄贝沙坦"},
                    new String[]{"螺内酯", "氯化钾", "枸橼酸钾"}),
            new Rule("medium", "吸收下降",
                    "阿仑膦酸钠与钙片同服会相互影响吸收，降低骨质疏松治疗效果。",
                    "两者错开至少 2 小时服用；阿仑膦酸钠晨起空腹用足量温水送服并保持直立 30 分钟。",
                    new String[]{"阿仑膦酸钠", "利塞膦酸钠"},
                    new String[]{"碳酸钙", "钙片", "葡萄糖酸钙"}),
            new Rule("medium", "抗血小板作用下降",
                    "奥美拉唑等质子泵抑制剂会抑制氯吡格雷活化，降低其抗血小板疗效。",
                    "需要护胃时与医生确认换用泮托拉唑或雷贝拉唑。",
                    new String[]{"氯吡格雷"},
                    new String[]{"奥美拉唑", "埃索美拉唑"}),
            new Rule("medium", "低血糖风险",
                    "阿司匹林会增强磺脲类降糖药作用，联用可能出现心慌、出汗、手抖等低血糖表现。",
                    "联用期间随身携带糖果，规律监测血糖，出现低血糖及时进食并告知家属。",
                    new String[]{"格列本脲", "格列美脲", "格列齐特", "胰岛素"},
                    new String[]{"阿司匹林", "拜阿司匹灵"}),
            new Rule("medium", "吸收下降",
                    "左甲状腺素与钙剂、铁剂同服会明显降低甲状腺素吸收。",
                    "左甲状腺素晨起空腹服用，钙剂、铁剂至少间隔 4 小时。",
                    new String[]{"左甲状腺素", "优甲乐"},
                    new String[]{"碳酸钙", "钙片", "硫酸亚铁", "琥珀酸亚铁"})
    );

    private final MedicationPlanService medicationPlanService;

    private final DrugKnowledgeService drugKnowledgeService;

    /** 规则清单只读出口，供用药知识图谱构建风险边 */
    public List<InteractionRule> rules() {
        List<InteractionRule> list = new ArrayList<>();
        for (Rule rule : RULES) {
            list.add(new InteractionRule(rule.level(), rule.category(), rule.effect(), rule.advice(),
                    List.of(rule.sideA()), List.of(rule.sideB())));
        }
        return list;
    }

    /**
     * 检测「拟新增药品」与老人已启用用药计划之间的冲突。
     *
     * @param elderId      老人ID
     * @param medicineName 拟新增的药品名称
     * @return conflicts 冲突列表；无冲突时为空数组
     */
    public Map<String, Object> check(Long elderId, String medicineName) {
        String input = normalize(medicineName);
        // 归一后的成分名：把「拜阿司匹灵」还原成「阿司匹林」，跨品牌才能查重与查相互作用
        String inputIngredient = DrugCatalog.ingredientOf(medicineName);
        List<Map<String, Object>> conflicts = new ArrayList<>();

        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus()))
                .filter(plan -> plan.getMedicineName() != null && !plan.getMedicineName().isBlank())
                .toList();

        if (!input.isEmpty()) {
            for (MedicationPlan plan : plans) {
                String existing = normalize(plan.getMedicineName());
                if (existing.isEmpty()) {
                    continue;
                }
                String existingIngredient = DrugCatalog.ingredientOf(plan.getMedicineName());
                // 1. 同一成分重复开药（含不同商品名，如阿司匹林 vs 拜阿司匹灵）
                if (existing.equals(input) || DrugCatalog.sameIngredient(medicineName, plan.getMedicineName())) {
                    Map<String, Object> conflict = conflict("high", "重复用药",
                            plan.getMedicineName() + " 与 " + medicineName
                                    + " 为同一成分（" + existingIngredient + "），重复服用可能造成药物过量。",
                            "请先核对现有计划剂量与提醒时间，避免同一种药重复添加。",
                            medicineName, plan);
                    conflict.put("ingredient", existingIngredient);
                    conflicts.add(conflict);
                    continue;
                }
                // 2. 规则库匹配：先按成分比对，未收录的药品退回原文关键词比对
                for (Rule rule : RULES) {
                    if (matches(inputIngredient, rule.sideA(), existingIngredient, rule.sideB())
                            || matches(inputIngredient, rule.sideB(), existingIngredient, rule.sideA())) {
                        Map<String, Object> conflict = conflict(rule.level(), rule.category(), rule.effect(),
                                rule.advice(), medicineName, plan);
                        conflict.put("newIngredient", inputIngredient);
                        conflict.put("ingredient", existingIngredient);
                        conflict.put("criticality", DrugCatalog.criticalityOf(plan.getMedicineName()));
                        conflicts.add(conflict);
                    }
                }
            }
        }

        conflicts.sort(Comparator.comparing(item -> "high".equals(item.get("level")) ? 0 : 1));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("medicineName", medicineName);
        data.put("ruleCount", RULES.size());
        data.put("checkedAt", LocalDateTime.now().format(TIME_FORMATTER));
        data.put("conflicts", conflicts);
        data.put("hasHighRisk", conflicts.stream().anyMatch(item -> "high".equals(item.get("level"))));
        return data;
    }

    /**
     * 全量用药安全体检：对每位老人当前启用的用药计划做两两比对，
     * 用于在计划列表页主动提示已存在的重复用药与相互作用。
     */
    public List<Map<String, Object>> overview(List<Long> elderIds) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (elderIds == null || elderIds.isEmpty()) {
            return result;
        }
        for (Long elderId : elderIds) {
            List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                    .filter(plan -> Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus()))
                    .filter(plan -> plan.getMedicineName() != null && !plan.getMedicineName().isBlank())
                    .toList();
            Map<String, Map<String, Object>> unique = new LinkedHashMap<>();
            for (int i = 0; i < plans.size(); i++) {
                for (int j = i + 1; j < plans.size(); j++) {
                    collectPairConflicts(plans.get(i), plans.get(j), unique);
                }
            }
            if (unique.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> conflicts = new ArrayList<>(unique.values());
            conflicts.sort(Comparator.comparing(item -> "high".equals(item.get("level")) ? 0 : 1));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("elderId", elderId);
            item.put("conflicts", conflicts);
            item.put("hasHighRisk", conflicts.stream().anyMatch(conflict -> "high".equals(conflict.get("level"))));
            result.add(item);
        }
        return result;
    }

    /**
     * 在服药物安全视图：在服清单 + 两两冲突 + 可执行的错开建议。
     * <p>
     * 和 {@link #overview} 的分工：overview 只回答「有没有冲突」，用于列表页一行提示；
     * 这里回答「现在都在吃什么、哪两条撞了、按规则要隔多久、提醒时间怎么挪」。
     * 冲突仍由同一份 {@code RULES} 与同一段两两比对得出，不另存一份结论。
     * <p>
     * <b>口径</b>：只在内置规则库范围内比对，没命中表示「规则库未收录这对组合」，
     * 不等于「可以同服」，页面必须按这个说法呈现。
     */
    public Map<String, Object> safetyView(Long elderId) {
        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus()))
                .filter(plan -> plan.getMedicineName() != null && !plan.getMedicineName().isBlank())
                .toList();

        List<Map<String, Object>> active = new ArrayList<>();
        Set<String> ingredients = new HashSet<>();
        for (MedicationPlan plan : plans) {
            String criticality = drugKnowledgeService.criticalityOf(plan.getMedicineName());
            String ingredient = drugKnowledgeService.ingredientOf(plan.getMedicineName());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("planId", plan.getId());
            row.put("medicineName", plan.getMedicineName());
            row.put("dosage", plan.getDosage());
            row.put("remindTime", plan.getRemindTime() == null ? null : plan.getRemindTime().toString());
            row.put("ingredient", ingredient);
            row.put("criticality", criticality);
            row.put("criticalityText", criticalityText(criticality));
            row.put("mealAdvice", drugKnowledgeService.mealAdviceOf(plan.getMedicineName()));
            active.add(row);
            if (ingredient != null && !ingredient.isBlank()) {
                ingredients.add(ingredient);
            }
        }
        active.sort(Comparator.comparing(row -> {
            Object time = row.get("remindTime");
            return time == null ? "99:99" : time.toString();
        }));

        Map<String, Map<String, Object>> unique = new LinkedHashMap<>();
        for (int i = 0; i < plans.size(); i++) {
            for (int j = i + 1; j < plans.size(); j++) {
                collectPairConflicts(plans.get(i), plans.get(j), unique);
            }
        }
        List<Map<String, Object>> conflicts = new ArrayList<>(unique.values());
        for (Map<String, Object> conflict : conflicts) {
            attachGapAdvice(conflict);
        }
        conflicts.sort(Comparator.comparing(item -> "high".equals(item.get("level")) ? 0 : 1));

        long highCount = conflicts.stream().filter(c -> "high".equals(c.get("level"))).count();
        long criticalCount = active.stream().filter(row -> DrugCatalog.L1.equals(row.get("criticality"))).count();

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("planCount", plans.size());
        stats.put("drugCount", ingredients.size());
        stats.put("conflictCount", conflicts.size());
        stats.put("highCount", highCount);
        stats.put("criticalCount", criticalCount);
        stats.put("ruleCount", RULES.size());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("checkedAt", LocalDateTime.now().format(TIME_FORMATTER));
        data.put("activePlans", active);
        data.put("conflicts", conflicts);
        data.put("stats", stats);
        data.put("hasHighRisk", highCount > 0);
        return data;
    }

    private String criticalityText(String criticality) {
        if (DrugCatalog.L1.equals(criticality)) {
            return "L1 关键";
        }
        if (DrugCatalog.L3.equals(criticality)) {
            return "L3 低风险";
        }
        return "L2 常规";
    }

    /**
     * 从规则的处置建议里取「至少间隔几小时」，折算成提醒时间怎么挪。
     * <p>
     * 只认建议文本里的「N 小时」：规则是唯一真相，不再单独维护一张时间表，
     * 否则改了建议忘了改表，页面给的挪法和真正的原因对不上。
     */
    static int suggestGapHours(String advice) {
        if (advice == null || advice.isBlank()) {
            return 0;
        }
        Matcher matcher = Pattern.compile("(\\d+)\\s*小时").matcher(advice);
        if (!matcher.find()) {
            return 0;
        }
        return Math.min(Math.max(Integer.parseInt(matcher.group(1)), 1), 12);
    }

    /** 给冲突补上 gapHours 与 shiftSuggestion；不适用间隔规则的冲突只留 gapHours=0。 */
    private void attachGapAdvice(Map<String, Object> conflict) {
        int gapHours = suggestGapHours((String) conflict.get("advice"));
        conflict.put("gapHours", gapHours);
        if (gapHours <= 0) {
            return;
        }
        LocalTime source = parseTime(conflict.get("sourceRemindTime"));
        LocalTime existing = parseTime(conflict.get("existingRemindTime"));
        if (source == null || existing == null) {
            conflict.put("shiftSuggestion", "两者需间隔至少 " + gapHours + " 小时，请核对目前的提醒时间。");
            return;
        }
        boolean sourceFirst = source.isBefore(existing);
        String laterName = sourceFirst ? (String) conflict.get("existingMedicine")
                : (String) conflict.get("sourceMedicine");
        LocalTime later = sourceFirst ? existing : source;
        LocalTime earlier = sourceFirst ? source : existing;
        LocalTime target = earlier.plusHours(gapHours);
        if (later.isBefore(target)) {
            conflict.put("shiftSuggestion", "两者需间隔至少 " + gapHours + " 小时：「" + laterName
                    + "」当前提醒 " + later + "，建议移到 " + target + " 之后。");
        } else {
            conflict.put("shiftSuggestion", "两者需间隔至少 " + gapHours
                    + " 小时：当前提醒时间已错开（" + earlier + " / " + later + "），按现有时刻即可。");
        }
    }

    private LocalTime parseTime(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return LocalTime.parse(value.toString());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void collectPairConflicts(MedicationPlan planA, MedicationPlan planB,
                                      Map<String, Map<String, Object>> unique) {
        // 用成分而不是商品名做比对：阿司匹林与拜阿司匹灵、络活喜与氨氯地平都能对上
        String a = DrugCatalog.ingredientOf(planA.getMedicineName());
        String b = DrugCatalog.ingredientOf(planB.getMedicineName());
        if (a.isEmpty() || b.isEmpty()) {
            return;
        }
        String pairKey = a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
        if (DrugCatalog.sameIngredient(planA.getMedicineName(), planB.getMedicineName())) {
            unique.putIfAbsent(pairKey + "|重复用药", withSource(conflict("high", "重复用药",
                    planA.getMedicineName() + " 与 " + planB.getMedicineName()
                            + " 为同一成分（" + a + "），同时服用可能造成药物过量。",
                    "核对两条计划的剂量与提醒时间，确认为同一种药时保留一条即可。",
                    planA.getMedicineName(), planB), planA));
            return;
        }
        Set<String> seenCategory = new HashSet<>();
        for (Rule rule : RULES) {
            boolean hit = matches(a, rule.sideA(), b, rule.sideB())
                    || matches(a, rule.sideB(), b, rule.sideA());
            if (hit && seenCategory.add(rule.category())) {
                Map<String, Object> conflict = withSource(conflict(rule.level(), rule.category(), rule.effect(),
                        rule.advice(), planA.getMedicineName(), planB), planA);
                conflict.put("newIngredient", a);
                conflict.put("ingredient", b);
                unique.putIfAbsent(pairKey + "|" + rule.category(), conflict);
            }
        }
    }

    /** 补上冲突前半条（planA）的计划信息，错开建议要同时看两条计划的提醒时间。 */
    private Map<String, Object> withSource(Map<String, Object> conflict, MedicationPlan source) {
        conflict.put("sourcePlanId", source.getId());
        conflict.put("sourceMedicine", source.getMedicineName());
        conflict.put("sourceRemindTime",
                source.getRemindTime() == null ? null : source.getRemindTime().toString());
        return conflict;
    }

    private Map<String, Object> conflict(String level, String category, String effect, String advice,
                                         String newMedicine, MedicationPlan plan) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("level", level);
        item.put("levelText", "high".equals(level) ? "严重冲突" : "需谨慎");
        item.put("category", category);
        item.put("pair", newMedicine + " + " + plan.getMedicineName());
        item.put("effect", effect);
        item.put("advice", advice);
        item.put("existingPlanId", plan.getId());
        item.put("existingMedicine", plan.getMedicineName());
        item.put("existingRemindTime", plan.getRemindTime() == null ? null : plan.getRemindTime().toString());
        return item;
    }

    /**
     * 去除空格与剂型后缀，便于「阿司匹林」与「阿司匹林肠溶片」判定为同一成分。
     */
    private String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\s（）()]", "")
                .replaceAll("(肠溶片|缓释片|控释片|分散片|咀嚼片|胶囊|软胶囊|颗粒|口服液|注射液|片|丸)$", "");
    }

    private boolean matches(String input, String[] inputKeywords, String existing, String[] existingKeywords) {
        return containsAny(input, inputKeywords) && containsAny(existing, existingKeywords);
    }

    private boolean containsAny(String text, String[] keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
