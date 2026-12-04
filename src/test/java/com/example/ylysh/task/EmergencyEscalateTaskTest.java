package com.example.ylysh.task;

import com.example.ylysh.entity.EmergencyEvent;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.EventStreamService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.NotificationService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 呼救升级链测试：超时未处理的事件升级为二级通知并实时推送。
 */
@ExtendWith(MockitoExtension.class)
class EmergencyEscalateTaskTest {

    @Mock
    private EmergencyEventService emergencyEventService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private EventStreamService eventStreamService;
    @Mock
    private NotificationService notificationService;

    @InjectMocks
    private EmergencyEscalateTask task;

    @BeforeEach
    void initTableInfo() {
        // 纯单元测试没有 MyBatis 启动流程，手动注册实体元数据以支持 Lambda 条件构造器
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), EmergencyEvent.class);
    }

    @Test
    void upgradesTimeoutEventAndPushesToBoundFamily() {
        EmergencyEvent event = new EmergencyEvent();
        event.setId(1L);
        event.setElderId(3L);
        event.setElderlyName("王秀兰");
        event.setStatus(0);
        event.setNotifyLevel(1);
        event.setCreateTime(LocalDateTime.now().minusMinutes(10));

        when(emergencyEventService.list(any(Wrapper.class))).thenReturn(List.of(event));
        when(emergencyEventService.update(any())).thenReturn(true);
        when(familyElderService.userIdsOfElder(3L)).thenReturn(List.of(9L));
        when(familyElderService.memberViews(3L)).thenReturn(List.of());

        task.escalateUnhandled();

        verify(emergencyEventService).update(any());
        verify(eventStreamService).publishToUsers(eq(List.of(9L)), eq("sos"), any());
        // 升级轮必须通过通知通道再次触达紧急联系人，避免前端弹窗被忽略
        verify(notificationService).notifyElderContacts(eq(3L), eq(2),
                eq(NotificationService.SEVERITY_CRITICAL), any(), any(), any());
    }

    @Test
    void doesNothingWhenNoTimeoutEvent() {
        when(emergencyEventService.list(any(Wrapper.class))).thenReturn(List.of());

        task.escalateUnhandled();

        verify(emergencyEventService, never()).update(any());
        verify(eventStreamService, never()).publishToUsers(any(), any(), any());
    }
}
