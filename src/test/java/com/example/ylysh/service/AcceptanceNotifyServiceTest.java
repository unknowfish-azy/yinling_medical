package com.example.ylysh.service;

import com.example.ylysh.config.FeishuAcceptanceProperties;
import com.example.ylysh.entity.AcceptanceNotify;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.mapper.AcceptanceNotifyMapper;
import com.example.ylysh.mapper.AdminUserMapper;
import com.example.ylysh.service.feishu.FeishuAcceptanceMessage;
import com.example.ylysh.service.feishu.FeishuAcceptanceSender;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 验收通知触发规则：新建、状态变更、逾期扫描。
 */
@ExtendWith(MockitoExtension.class)
class AcceptanceNotifyServiceTest {

    @Mock
    private AcceptanceNotifyMapper mapper;
    @Mock
    private FeishuAcceptanceSender sender;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private AdminUserMapper adminUserMapper;
    @Spy
    private FeishuAcceptanceProperties properties = new FeishuAcceptanceProperties();
    @InjectMocks
    private AcceptanceNotifyService service;

    private AcceptanceNotify pending(Long id, LocalDateTime lastOverdue) {
        AcceptanceNotify entity = new AcceptanceNotify();
        entity.setId(id);
        entity.setItemName("任务12-14 提醒响应预测基线");
        entity.setSubmitter("AI 技术负责人");
        entity.setSubmitTime(LocalDateTime.of(2026, 12, 8, 18, 0));
        entity.setStatus(AcceptanceNotify.STATUS_PENDING);
        entity.setEventType(AcceptanceNotify.EVENT_CREATED);
        entity.setDueAt(LocalDateTime.of(2026, 12, 7, 18, 0));
        entity.setDeliveryStatus(AcceptanceNotify.DELIVERY_PENDING);
        entity.setRetryCount(0);
        entity.setAttachments("");
        entity.setLastError("");
        entity.setSubmitterId(0L);
        entity.setLastOverdueNotifyAt(lastOverdue);
        return entity;
    }

    @Test
    @DisplayName("新建待验收任务：触发 CREATED 通知，入口链接带任务ID")
    void shouldNotifyOnCreate() {
        when(mapper.selectCount(any())).thenReturn(0L);
        AdminUser submitter = new AdminUser();
        submitter.setId(7L);
        submitter.setRealName("AI 技术负责人");
        when(adminUserMapper.selectOne(any())).thenReturn(submitter);
        when(mapper.insert(any(AcceptanceNotify.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, AcceptanceNotify.class).setId(1L);
            return 1;
        });
        when(mapper.updateById(any(AcceptanceNotify.class))).thenReturn(1);
        when(sender.send(any(FeishuAcceptanceMessage.class)))
                .thenReturn(FeishuAcceptanceSender.SendResult.sent(1));

        AcceptanceNotify result = service.create("任务12-14 提醒响应预测基线", "AI 技术负责人",
                LocalDateTime.of(2026, 12, 8, 18, 0), "验收申请单", LocalDateTime.of(2026, 12, 10, 18, 0),
                "张三");

        ArgumentCaptor<FeishuAcceptanceMessage> captor = ArgumentCaptor.forClass(FeishuAcceptanceMessage.class);
        verify(sender, times(1)).send(captor.capture());
        assertEquals(AcceptanceNotify.EVENT_CREATED, captor.getValue().eventType());
        assertEquals("http://localhost:8080/acceptance/1", result.getEntryUrl());
        assertEquals(AcceptanceNotify.DELIVERY_SENT, result.getDeliveryStatus());
        assertEquals(7L, result.getSubmitterId());
        assertEquals("张三", result.getCreateBy());
        assertEquals("张三", result.getUpdateBy());
        assertNotNull(result.getCreateTime());
        assertNotNull(result.getUpdateTime());
    }

    @Test
    @DisplayName("重复待验收项：同一提交人同名任务直接拒绝，避免唯一键冲突")
    void shouldRejectDuplicateItem() {
        when(mapper.selectCount(any())).thenReturn(1L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create("任务12-14 提醒响应预测基线", "AI 技术负责人",
                        LocalDateTime.of(2026, 12, 8, 18, 0), "验收申请单",
                        LocalDateTime.of(2026, 12, 10, 18, 0), "张三"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("同名待验收项"));
        verify(mapper, never()).insert(any(AcceptanceNotify.class));
    }

    @Test
    @DisplayName("状态变更：触发 STATUS_CHANGED 通知")
    void shouldNotifyOnStatusChange() {
        when(mapper.selectById(1L)).thenReturn(pending(1L, null));
        when(mapper.updateById(any(AcceptanceNotify.class))).thenReturn(1);
        when(sender.send(any(FeishuAcceptanceMessage.class)))
                .thenReturn(FeishuAcceptanceSender.SendResult.sent(1));

        service.changeStatus(1L, AcceptanceNotify.STATUS_APPROVED, "AI 技术负责人");

        ArgumentCaptor<FeishuAcceptanceMessage> captor = ArgumentCaptor.forClass(FeishuAcceptanceMessage.class);
        verify(sender, times(1)).send(captor.capture());
        assertEquals(AcceptanceNotify.EVENT_STATUS_CHANGED, captor.getValue().eventType());
        assertEquals(AcceptanceNotify.STATUS_APPROVED, captor.getValue().status());
    }

    @Test
    @DisplayName("逾期扫描：仅提醒一次，24 小时内不重复")
    void shouldNotifyOverdueOncePerDay() {
        LocalDateTime now = LocalDateTime.now();
        List<AcceptanceNotify> pending = List.of(
                pending(1L, null),                          // 首次逾期：提醒
                pending(2L, now.minusHours(23)),            // 23 小时前已提醒：跳过
                pending(3L, now.minusHours(25)));           // 25 小时前已提醒：再次提醒
        when(mapper.selectList(any())).thenReturn(pending);
        when(mapper.updateById(any(AcceptanceNotify.class))).thenReturn(1);
        when(sender.send(any(FeishuAcceptanceMessage.class)))
                .thenReturn(FeishuAcceptanceSender.SendResult.sent(1));

        int triggered = service.scanOverdue();

        assertEquals(2, triggered);
        ArgumentCaptor<FeishuAcceptanceMessage> captor = ArgumentCaptor.forClass(FeishuAcceptanceMessage.class);
        verify(sender, times(2)).send(captor.capture());
        assertTrue(captor.getAllValues().stream()
                .allMatch(message -> AcceptanceNotify.EVENT_OVERDUE.equals(message.eventType())));

        // 逾期事件与提醒时间必须显式持久化，而不仅依赖投递回写
        ArgumentCaptor<AcceptanceNotify> entityCaptor = ArgumentCaptor.forClass(AcceptanceNotify.class);
        verify(mapper, atLeast(2)).updateById(entityCaptor.capture());
        assertTrue(entityCaptor.getAllValues().stream().allMatch(entity ->
                AcceptanceNotify.EVENT_OVERDUE.equals(entity.getEventType())
                        && entity.getLastOverdueNotifyAt() != null));
    }

    @Test
    @DisplayName("并发撞唯一键：预检通过后 insert 冲突，转为友好提示而非 500")
    void shouldTranslateDuplicateKeyOnRace() {
        when(mapper.selectCount(any())).thenReturn(0L);
        when(adminUserMapper.selectOne(any())).thenReturn(null);
        when(mapper.insert(any(AcceptanceNotify.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry 'uk_item_submitter'"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create("任务12-14 提醒响应预测基线", "AI 技术负责人",
                        LocalDateTime.of(2026, 12, 8, 18, 0), "验收申请单",
                        LocalDateTime.of(2026, 12, 10, 18, 0), "张三"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("请勿重复提交"));
        verify(mapper, never()).updateById(any(AcceptanceNotify.class));
    }

    @Test
    @DisplayName("状态变更：非法状态在服务层即被拒绝，不触达数据库")
    void shouldRejectIllegalStatusAtService() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.changeStatus(1L, "DONE", "张三"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("非法的验收状态"));
        verify(mapper, never()).selectById(any());
    }

    @Test
    @DisplayName("渠道未启用：落库为跳过，不误判为已发送")
    void shouldMarkSkippedWhenChannelDisabled() {
        when(mapper.selectCount(any())).thenReturn(0L);
        when(adminUserMapper.selectOne(any())).thenReturn(null);
        when(mapper.insert(any(AcceptanceNotify.class))).thenAnswer(invocation -> {
            invocation.getArgument(0, AcceptanceNotify.class).setId(1L);
            return 1;
        });
        when(mapper.updateById(any(AcceptanceNotify.class))).thenReturn(1);
        when(sender.send(any(FeishuAcceptanceMessage.class)))
                .thenReturn(FeishuAcceptanceSender.SendResult.skipped("feishu disabled"));

        AcceptanceNotify result = service.create("任务12-14 提醒响应预测基线", "AI 技术负责人",
                LocalDateTime.of(2026, 12, 8, 18, 0), "验收申请单", LocalDateTime.of(2026, 12, 10, 18, 0),
                "张三");

        assertEquals(AcceptanceNotify.DELIVERY_SKIPPED, result.getDeliveryStatus());
        assertEquals("feishu disabled", result.getLastError());
        assertEquals(0L, result.getSubmitterId());
    }
}
