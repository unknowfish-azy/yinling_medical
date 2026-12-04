package com.example.ylysh.service;

import com.example.ylysh.entity.ElderClinical;
import com.example.ylysh.mapper.ElderClinicalMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 老人病历读取的统一入口。
 * <p>
 * 病历数据只来自 {@code elder_clinical}：体重、身高、eGFR、ALT、肝功能分级、过敏史、诊断。
 * 这张表是按最小必要原则建的，不存完整病历，这里也不扩张它的职责——
 * 需要条目化的起病时间、手术史、检查化验时，另建表而不是往逗号串里塞。
 * <p>
 * 两条口径必须守住：
 * <ul>
 *   <li>未建档返回 {@code recorded=false}，上层据此说「没有记录」，而不是当成「没有问题」；</li>
 *   <li>「未记录过敏史」不等于「无过敏史」，输出时必须区分，否则会误导家属停药。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class MedicalRecordService {

    public static final String CATEGORY_ALL = "all";
    public static final String CATEGORY_DIAGNOSIS = "diagnosis";
    public static final String CATEGORY_ALLERGY = "allergy";
    public static final String CATEGORY_VITALS = "vitals";

    /** 家属录入时中英文标点混用很常见，统一按标点与空白切分 */
    private static final String SEPARATORS = "[,，、;；/|\\s]+";

    private final ElderClinicalMapper elderClinicalMapper;

    /** 读取病历；未建档返回 {@link ClinicalRecord#empty()}，不返回 null，避免上层各自判空 */
    public ClinicalRecord recordOf(Long elderId) {
        if (elderId == null) {
            return ClinicalRecord.empty();
        }
        ElderClinical clinical = elderClinicalMapper.selectById(elderId);
        if (clinical == null) {
            return ClinicalRecord.empty();
        }
        return new ClinicalRecord(true,
                tokens(clinical.getDiagnoses()),
                tokens(clinical.getAllergies()),
                clinical.getWeightKg(),
                clinical.getHeightCm(),
                clinical.getEgfr(),
                clinical.getAlt(),
                clinical.getChildPugh(),
                clinical.getUpdatedAt());
    }

    /** 逗号分隔字段切分：去空、去重、保序 */
    public static List<String> tokens(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(SEPARATORS))
                .map(String::trim)
                .filter(token -> !token.isEmpty())
                .distinct()
                .toList();
    }

    /**
     * 病名匹配。记录里常写「2型糖尿病」，家属只会问「糖尿病」，
     * 所以按包含关系匹配而不是等值匹配。
     */
    public static List<String> matching(List<String> entries, String keyword) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        if (keyword == null || keyword.isBlank()) {
            return entries;
        }
        String kw = keyword.trim().toLowerCase(Locale.ROOT);
        return entries.stream()
                .filter(entry -> entry.toLowerCase(Locale.ROOT).contains(kw))
                .toList();
    }

    /**
     * 病历快照。{@code recorded} 为 false 时其余字段一律为空，
     * 上层不得用空值推断「没有这个病」。
     */
    public record ClinicalRecord(boolean recorded,
                                 List<String> diagnoses,
                                 List<String> allergies,
                                 BigDecimal weightKg,
                                 BigDecimal heightCm,
                                 BigDecimal egfr,
                                 BigDecimal alt,
                                 String childPugh,
                                 LocalDateTime updatedAt) {

        public static ClinicalRecord empty() {
            return new ClinicalRecord(false, List.of(), List.of(),
                    null, null, null, null, null, null);
        }

        /** 是否录入了任何可用的体征（体重、eGFR、肝功能、ALT） */
        public boolean hasVitals() {
            return weightKg != null || heightCm != null || egfr != null
                    || alt != null || (childPugh != null && !childPugh.isBlank());
        }
    }
}
