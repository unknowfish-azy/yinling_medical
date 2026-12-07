package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.VoiceConfirmTextRequest;
import com.example.ylysh.dto.request.VoiceUndoRequest;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.DoseTaskService;
import com.example.ylysh.service.DoseUndoService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.HuaweiCloudService;
import com.example.ylysh.service.IdempotencyService;
import com.example.ylysh.service.VoiceRecordService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 确认接口幂等回放与撤销入口的角色边界。
 */
@ExtendWith(MockitoExtension.class)
class VoiceRecordControllerIdempotencyTest {

    @Mock
    private VoiceRecordService voiceRecordService;
    @Mock
    private HuaweiCloudService huaweiCloudService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private EventStreamService eventStreamService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private DoseTaskService doseTaskService;
    @Mock
    private DoseUndoService doseUndoService;
    @Mock
    private IdempotencyService idempotencyService;

    private VoiceRecordController controller;

    @BeforeEach
    void setUp() {
        controller = new VoiceRecordController(voiceRecordService, huaweiCloudService,
                familyElderService, eventStreamService, auditLogService, doseTaskService,
                doseUndoService, idempotencyService, new ObjectMapper());
        UserContext.setUserId(1L);
        UserContext.setRole(UserContext.ROLE_ELDER);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @DisplayName("已确认记录重复提交返回成功且标记幂等")
    void repeatedConfirmTextReturnsConsistentSuccess() {
        VoiceRecord record = new VoiceRecord();
        record.setId(10L);
        record.setElderId(1L);
        record.setStatus(VoiceRecord.STATUS_CONFIRMED);
        record.setAsrText("我吃药了");
        record.setEvidenceType("voice");
        when(voiceRecordService.getById(10L)).thenReturn(record);

        Result<Map<String, Object>> result = controller.confirmText(
                new VoiceConfirmTextRequest(10L, "我吃药了", null));

        assertEquals(0, result.getCode());
        assertEquals(VoiceRecord.STATUS_CONFIRMED, result.getData().get("status"));
        assertEquals(true, result.getData().get("idempotent"));
    }

    @Test
    @DisplayName("家属角色不能撤销老人确认")
    void familyCannotUndo() {
        UserContext.setRole(UserContext.ROLE_FAMILY);

        Result<Map<String, Object>> result = controller.undo(new VoiceUndoRequest(10L));

        assertEquals(1, result.getCode());
        assertTrue(result.getMessage().contains("老人本人"));
    }

    @Test
    @DisplayName("老人撤销成功返回待确认状态")
    void elderUndoReturnsPending() {
        when(doseUndoService.undo(1L, 10L, UserContext.ROLE_ELDER))
                .thenReturn(Map.of("voiceRecordId", 10L, "status", 0, "revoked", true));

        Result<Map<String, Object>> result = controller.undo(new VoiceUndoRequest(10L));

        assertEquals(0, result.getCode());
        assertEquals(0, result.getData().get("status"));
        assertEquals(true, result.getData().get("revoked"));
    }
}