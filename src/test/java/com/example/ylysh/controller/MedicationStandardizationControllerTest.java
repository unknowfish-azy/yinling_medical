package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.dto.request.MedicationNormalizeRequest;
import com.example.ylysh.service.ocr.DrugStandardizationResult;
import com.example.ylysh.service.ocr.DrugStandardizationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 药品标准化接口：空值拒绝与结果透传。 */
@ExtendWith(MockitoExtension.class)
class MedicationStandardizationControllerTest {

    @Mock
    private DrugStandardizationService standardizationService;

    @InjectMocks
    private MedicationStandardizationController controller;

    @Test
    @DisplayName("空药名返回参数错误，不调用标准化")
    void blankNameRejected() {
        Result<DrugStandardizationResult> result = controller.normalize(new MedicationNormalizeRequest("  "));

        assertEquals(1, result.getCode());
        verifyNoInteractions(standardizationService);
    }

    @Test
    @DisplayName("合法药名透传标准化结果")
    void validNameReturnsResult() {
        DrugStandardizationResult expected = new DrugStandardizationResult(
                DrugStandardizationResult.STATUS_UNSTANDARDIZED, "未知药", "NONE",
                null, null, null, null);
        when(standardizationService.standardize("未知药")).thenReturn(expected);

        Result<DrugStandardizationResult> result = controller.normalize(new MedicationNormalizeRequest("未知药"));

        assertEquals(0, result.getCode());
        assertEquals("UNSTANDARDIZED", result.getData().status());
        verify(standardizationService).standardize("未知药");
    }
}