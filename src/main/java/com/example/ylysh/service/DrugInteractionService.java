package com.example.ylysh.service;

import com.example.ylysh.entity.MedicationPlan;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private static final int PLAN_STATUS_ENABLED = 1;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 一条相互作用规则：两侧关键词任一侧命中新药、另一侧命中已有药品即判定冲突。
     */
    private record Rule(String level, String category, String effect, String advice,
                        String[] sideA, String[] sideB) {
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

    /**
     * 检测「拟新增药品」与老人已启用用药计划之间的冲突。
     *
     * @param elderId      老人ID
     * @param medicineName 拟新增的药品名称
     * @return conflicts 冲突列表；无冲突时为空数组
     */
    public Map<String, Object> check(Long elderId, String medicineName) {
        String input = normalize(medicineName);
        List<Map<String, Object>> conflicts = new ArrayList<>();

        List<MedicationPlan> plans = medicationPlanService.listByElderId(elderId).stream()
                .filter(plan -> Integer.valueOf(PLAN_STATUS_ENABLED).equals(plan.getStatus()))
                .filter(plan -> plan.getMedicineName() != null && !plan.getMedicineName().isBlank())
                .toList();

        if (!input.isEmpty()) {
            for (MedicationPlan plan : plans) {
                String existing = normalize(plan.getMedicineName());
                if (existing.isEmpty()) {
                    continue;
                }
                // 1. 同一成分重复开药
                if (existing.equals(input)) {
                    conflicts.add(conflict("high", "重复用药",
                            plan.getMedicineName() + " 已在用药计划中，重复服用可能造成药物过量。",
                            "请先核对现有计划剂量与提醒时间，避免同一种药重复添加。",
                            medicineName, plan));
                    continue;
                }
                // 2. 规则库匹配
                for (Rule rule : RULES) {
                    if (matches(input, rule.sideA(), existing, rule.sideB())
                            || matches(input, rule.sideB(), existing, rule.sideA())) {
                        conflicts.add(conflict(rule.level(), rule.category(), rule.effect(),
                                rule.advice(), medicineName, plan));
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
                    .filter(plan -> Integer.valueOf(PLAN_STATUS_ENABLED).equals(plan.getStatus()))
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

    private void collectPairConflicts(MedicationPlan planA, MedicationPlan planB,
                                      Map<String, Map<String, Object>> unique) {
        String a = normalize(planA.getMedicineName());
        String b = normalize(planB.getMedicineName());
        if (a.isEmpty() || b.isEmpty()) {
            return;
        }
        String pairKey = a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
        if (a.equals(b)) {
            unique.putIfAbsent(pairKey + "|重复用药", conflict("high", "重复用药",
                    planA.getMedicineName() + " 与 " + planB.getMedicineName()
                            + " 成分相同，同时服用可能造成药物过量。",
                    "核对两条计划的剂量与提醒时间，确认为同一种药时保留一条即可。",
                    planA.getMedicineName(), planB));
            return;
        }
        Set<String> seenCategory = new HashSet<>();
        for (Rule rule : RULES) {
            boolean hit = matches(a, rule.sideA(), b, rule.sideB())
                    || matches(a, rule.sideB(), b, rule.sideA());
            if (hit && seenCategory.add(rule.category())) {
                unique.putIfAbsent(pairKey + "|" + rule.category(),
                        conflict(rule.level(), rule.category(), rule.effect(), rule.advice(),
                                planA.getMedicineName(), planB));
            }
        }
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
