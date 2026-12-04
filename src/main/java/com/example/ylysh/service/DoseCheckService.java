package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.catalog.DrugCatalog;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderClinical;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.mapper.ElderClinicalMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 剂量校验的门面：把「老人 + 临床档案 + 当前用药 + 药品主数据」拼成规则引擎的输入。
 * <p>
 * 规则本身在 {@link DoseRules}（纯函数、可单测），这里只负责查数与结果整形，
 * 查不到就显式标注缺失项，不猜、不默认正常。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DoseCheckService {

    private final ElderService elderService;
    private final ElderClinicalMapper elderClinicalMapper;
    private final MedicationPlanService medicationPlanService;
    private final DrugKnowledgeService drugKnowledgeService;


    /**
     * 校验某位老人服用某药某剂量的合理性。
     *
     * @param dosesPerDay 每日次数，为空时按该药现有计划次数推断，推断不出按 1
     */
    public Map<String, Object> check(Long elderId, String medicineName, String dosage, Integer dosesPerDay) {
        Elder elder = elderId == null ? null : elderService.getById(elderId);
        ElderClinical clinical = elderId == null ? null : elderClinicalMapper.selectById(elderId);
        List<MedicationPlan> plans = elderId == null ? List.of() : medicationPlanService.listByElderId(elderId);

        int times = dosesPerDay == null ? inferTimes(plans, medicineName) : Math.max(dosesPerDay, 1);
        DoseRules.Clinical input = new DoseRules.Clinical(
                elder == null ? null : elder.getAge(),
                clinical == null ? null : clinical.getWeightKg(),
                clinical == null ? null : clinical.getEgfr(),
                clinical == null ? null : clinical.getAlt(),
                clinical == null ? null : clinical.getChildPugh(),
                clinical == null ? null : clinical.getAllergies());

        List<String> currentMedicines = plans.stream()
                .filter(plan -> Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus()))
                .map(MedicationPlan::getMedicineName)
                .filter(name -> name != null && !name.isBlank())
                .toList();

        DoseRules.DrugInfo drug = drugKnowledgeService.infoOf(medicineName);
        DoseRules.Verdict verdict = DoseRules.check(drug, input, dosage, times, currentMedicines);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderId", elderId);
        data.put("elderName", elder == null ? null : elder.getName());
        data.put("medicine", medicineName);
        data.put("dosage", dosage);
        data.put("dosesPerDay", times);
        data.put("level", verdict.level());
        data.put("levelText", levelText(verdict.level()));
        data.put("summary", verdict.summary());
        data.put("profileMissing", verdict.profileMissing());
        data.put("findings", verdict.findings().stream().map(this::finding).toList());
        data.put("drug", drug == null ? null : drugMap(drug));
        data.put("clinical", clinicalMap(clinical));
        data.put("disclaimer", "剂量提示基于说明书级规则与已录入的临床信息，仅供参考，不替代医生或药师的处方判断");
        return data;
    }

    /** 供智能体工具使用的精简版本：只要一句话结论 + 关键发现 */
    public Map<String, Object> brief(Long elderId, String medicineName, String dosage, Integer dosesPerDay) {
        Map<String, Object> detail = check(elderId, medicineName, dosage, dosesPerDay);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> findings = (List<Map<String, Object>>) detail.get("findings");
        List<Map<String, Object>> actionable = findings.stream()
                .filter(finding -> !"info".equals(finding.get("level")))
                .toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("level", detail.get("level"));
        data.put("summary", detail.get("summary"));
        data.put("findings", actionable);
        data.put("profileMissing", detail.get("profileMissing"));
        data.put("disclaimer", detail.get("disclaimer"));
        return data;
    }

    /** 保存临床档案（幂等 upsert），返回是否新建 */
    public boolean saveClinical(Long elderId, ElderClinical clinical, Long operatorId) {
        ElderClinical exists = elderClinicalMapper.selectById(elderId);
        clinical.setElderId(elderId);
        clinical.setUpdatedBy(operatorId);
        clinical.setUpdatedAt(LocalDateTime.now());
        if (exists == null) {
            elderClinicalMapper.insert(clinical);
            return true;
        }
        elderClinicalMapper.updateById(clinical);
        return false;
    }

    public ElderClinical clinicalOf(Long elderId) {
        return elderId == null ? null : elderClinicalMapper.selectById(elderId);
    }

    /** 该药已有的启用计划条数，用作每日次数推断 */
    private int inferTimes(List<MedicationPlan> plans, String medicineName) {
        long count = plans.stream()
                .filter(plan -> Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus()))
                .filter(plan -> DrugCatalog.normalize(plan.getMedicineName()).equals(DrugCatalog.normalize(medicineName)))
                .count();
        return count == 0 ? 1 : (int) count;
    }

    private Map<String, Object> finding(DoseRules.Finding finding) {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("level", finding.level());
        one.put("item", finding.item());
        one.put("message", finding.message());
        one.put("basis", finding.basis());
        return one;
    }

    private Map<String, Object> drugMap(DoseRules.DrugInfo drug) {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("name", drug.name());
        one.put("ingredient", drug.ingredient());
        one.put("criticality", drug.criticality());
        one.put("standardDose", drug.standardDose());
        one.put("maxDailyDose", drug.maxDailyDose());
        one.put("doseUnit", drug.doseUnit());
        one.put("mealAdvice", drug.mealAdvice());
        one.put("source", drug.source());
        return one;
    }

    private Map<String, Object> clinicalMap(ElderClinical clinical) {
        Map<String, Object> one = new LinkedHashMap<>();
        if (clinical == null) {
            one.put("recorded", false);
            return one;
        }
        one.put("recorded", true);
        one.put("weightKg", clinical.getWeightKg());
        one.put("egfr", clinical.getEgfr());
        one.put("alt", clinical.getAlt());
        one.put("childPugh", clinical.getChildPugh());
        one.put("allergies", clinical.getAllergies());
        one.put("diagnoses", clinical.getDiagnoses());
        one.put("updatedAt", clinical.getUpdatedAt());
        return one;
    }

    public static String levelText(String level) {
        return switch (level == null ? "" : level) {
            case DoseRules.BLOCK -> "存在明确冲突";
            case DoseRules.WARN -> "需确认后服用";
            case DoseRules.OK -> "未发现冲突";
            case DoseRules.UNKNOWN -> "信息不足";
            default -> "未判断";
        };
    }

    /** 该老人启用计划中的药名，供工具侧做重复成分提示 */
    public List<String> currentMedicines(Long elderId) {
        if (elderId == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (MedicationPlan plan : medicationPlanService.listByElderId(elderId)) {
            if (Integer.valueOf(MedicationPlan.STATUS_ENABLED).equals(plan.getStatus())
                    && plan.getMedicineName() != null && !plan.getMedicineName().isBlank()) {
                names.add(plan.getMedicineName());
            }
        }
        return names;
    }

    /** 顺手把该老人的用药计划查出来，避免调用方重复查 */
    public List<MedicationPlan> plansOf(Long elderId) {
        return elderId == null ? List.of()
                : medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                        .eq(MedicationPlan::getElderId, elderId));
    }
}
