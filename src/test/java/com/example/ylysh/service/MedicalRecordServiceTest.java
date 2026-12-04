package com.example.ylysh.service;

import com.example.ylysh.entity.ElderClinical;
import com.example.ylysh.mapper.ElderClinicalMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 病历读取口径回归。
 * <p>
 * 这里锁的是两件事：逗号字段怎么切、未建档怎么表达。
 * 两者出错都会让智能体把「没有记录」说成「没有问题」，属于安全口径问题。
 */
class MedicalRecordServiceTest {

    private final ElderClinicalMapper mapper = mock(ElderClinicalMapper.class);
    private final MedicalRecordService service = new MedicalRecordService(mapper);

    @Test
    @DisplayName("逗号字段切分：中英文标点混用、去空、去重")
    void tokensSplit() {
        assertEquals(List.of("高血压", "2型糖尿病", "冠心病"),
                MedicalRecordService.tokens("高血压，2型糖尿病、冠心病;高血压"));
        assertEquals(List.of(), MedicalRecordService.tokens("  "));
        assertEquals(List.of(), MedicalRecordService.tokens(null));
    }

    @Test
    @DisplayName("病名按包含关系匹配：记录 2型糖尿病 能被 糖尿病 命中")
    void matchingByContains() {
        List<String> diagnoses = List.of("2型糖尿病", "高血压");
        assertEquals(List.of("2型糖尿病"), MedicalRecordService.matching(diagnoses, "糖尿病"));
        assertEquals(diagnoses, MedicalRecordService.matching(diagnoses, ""));
        assertEquals(List.of(), MedicalRecordService.matching(diagnoses, "痛风"));
        assertEquals(List.of(), MedicalRecordService.matching(List.of(), "糖尿病"));
    }

    @Test
    @DisplayName("未建档返回 recorded=false 而不是 null")
    void emptyRecord() {
        when(mapper.selectById(9L)).thenReturn(null);
        MedicalRecordService.ClinicalRecord record = service.recordOf(9L);
        assertFalse(record.recorded());
        assertFalse(record.hasVitals());
        assertEquals(List.of(), record.diagnoses());
        assertFalse(service.recordOf(null).recorded(), "elderId 为空同样按未建档处理");
    }

    @Test
    @DisplayName("建档后能解析诊断、过敏与关键体征")
    void recordedProfile() {
        ElderClinical clinical = new ElderClinical();
        clinical.setElderId(9L);
        clinical.setDiagnoses("高血压，2型糖尿病");
        clinical.setAllergies("青霉素");
        clinical.setWeightKg(new BigDecimal("58.00"));
        clinical.setEgfr(new BigDecimal("52"));
        clinical.setChildPugh("B");
        when(mapper.selectById(9L)).thenReturn(clinical);

        MedicalRecordService.ClinicalRecord record = service.recordOf(9L);
        assertTrue(record.recorded());
        assertEquals(List.of("高血压", "2型糖尿病"), record.diagnoses());
        assertEquals(List.of("青霉素"), record.allergies());
        assertEquals("B", record.childPugh());
        assertTrue(record.hasVitals());
    }

    @Test
    @DisplayName("已建档但字段为空：仍算已建档，只是没有病史内容")
    void blankRecordStillRecorded() {
        ElderClinical clinical = new ElderClinical();
        clinical.setElderId(9L);
        clinical.setDiagnoses(" ");
        when(mapper.selectById(9L)).thenReturn(clinical);

        MedicalRecordService.ClinicalRecord record = service.recordOf(9L);
        assertTrue(record.recorded(), "建档与内容为空是两件事，不能混为一谈");
        assertEquals(List.of(), record.diagnoses());
        assertFalse(record.hasVitals());
        assertTrue(record.allergies().isEmpty(), "空过敏史以空集合表达，措辞由工具层区分「未记录」与「无」");
    }
}
