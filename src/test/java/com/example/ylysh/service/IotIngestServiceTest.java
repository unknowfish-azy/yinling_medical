package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderLocationPoint;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.entity.VoiceRecord;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * IoT 联动规则测试：开盒自动核销、危险心率自动呼救并派发社区工单。
 */
@ExtendWith(MockitoExtension.class)
class IotIngestServiceTest {

    @Mock
    private IotDeviceService iotDeviceService;
    @Mock
    private IotEventService iotEventService;
    @Mock
    private ElderService elderService;
    @Mock
    private VoiceRecordService voiceRecordService;
    @Mock
    private EmergencyEventService emergencyEventService;
    @Mock
    private FamilyElderService familyElderService;
    @Mock
    private EventStreamService eventStreamService;
    @Mock
    private CommunityWorkOrderService communityWorkOrderService;
    @Mock
    private LocationService locationService;
    @Mock
    private NotifyBlockRuleService notifyBlockRuleService;
    @Mock
    private IotEventDeduper iotEventDeduper;
    @Mock
    private AlertRuleService alertRuleService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private RateLimitService rateLimitService;

    private IotIngestService service;
    private IotDevice band;
    private IotDevice box;
    private Elder elder;

    @BeforeEach
    void setUp() {
        service = new IotIngestService(iotDeviceService, iotEventService, elderService,
                voiceRecordService, emergencyEventService, familyElderService,
                eventStreamService, communityWorkOrderService, locationService,
                notifyBlockRuleService, iotEventDeduper, alertRuleService,
                notificationService, rateLimitService);
        // 部分用例直接调用 triggerEmergency，不经过 report 去重，故宽松桩避免误报
        lenient().when(iotEventDeduper.inspect(any(), anyString(), any(), any()))
                .thenReturn(new IotEventDeduper.Result("fp-test", false, null, null, 0.8));
        // 默认放行设备侧 SOS 限流，单个用例可覆盖为拒绝；未触发限流的用例不视为多余桩
        lenient().when(rateLimitService.tryAcquire(anyString(), anyInt(), anyLong())).thenReturn(true);

        elder = new Elder();
        elder.setId(1L);
        elder.setName("王秀兰");
        elder.setPhone("13800000001");

        band = new IotDevice();
        band.setDeviceSn("BAND-WXL-001");
        band.setElderId(1L);
        band.setDeviceType("band");
        band.setStatus(1);

        box = new IotDevice();
        box.setDeviceSn("BOX-WXL-001");
        box.setElderId(1L);
        box.setDeviceType("box");
        box.setStatus(1);

        // 纯单元测试没有 MyBatis 启动流程，手动初始化实体的 lambda 列缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), VoiceRecord.class);
    }

    @Test
    void boxOpenAutoConfirmsPendingRecords() {
        when(iotDeviceService.findBySn("BOX-WXL-001")).thenReturn(box);
        when(elderService.getById(1L)).thenReturn(elder);
        when(voiceRecordService.count(any(Wrapper.class))).thenReturn(2L);

        IotEvent input = new IotEvent();
        input.setDeviceSn("BOX-WXL-001");
        input.setEventType("box_open");

        Map<String, Object> result = service.report(input);

        assertThat(result.get("autoConfirmed")).isEqualTo(2);
        assertThat(result.get("level")).isEqualTo("normal");
        verify(voiceRecordService).update(any(Wrapper.class));
        verify(iotEventService).save(any(IotEvent.class));
    }

    @Test
    void abnormalHeartRateTriggersSosAndWorkOrder() {
        when(iotDeviceService.findBySn("BAND-WXL-001")).thenReturn(band);
        when(elderService.getById(1L)).thenReturn(elder);
        when(familyElderService.userIdsOfElder(anyLong())).thenReturn(List.of(9L));

        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setId(88L);
        order.setOrderNo("WO20261110-0001");
        when(communityWorkOrderService.createOrder(eq(1L), eq("王秀兰"), eq("13800000001"),
                eq("heart"), anyString(), anyString(), eq("high"))).thenReturn(order);

        IotEvent input = new IotEvent();
        input.setDeviceSn("BAND-WXL-001");
        input.setEventType("heart_rate");
        input.setValueInt(132);

        Map<String, Object> result = service.report(input);

        assertThat(result.get("level")).isEqualTo("danger");
        assertThat(result.get("workOrderId")).isEqualTo(88L);
        verify(emergencyEventService).save(any(EmergencyEvent.class));
        verify(communityWorkOrderService).createOrder(eq(1L), eq("王秀兰"), eq("13800000001"),
                eq("heart"), anyString(), anyString(), eq("high"));
    }

    @Test
    void normalHeartRateOnlyRecordsEvent() {
        when(iotDeviceService.findBySn("BAND-WXL-001")).thenReturn(band);
        when(elderService.getById(1L)).thenReturn(elder);

        IotEvent input = new IotEvent();
        input.setDeviceSn("BAND-WXL-001");
        input.setEventType("heart_rate");
        input.setValueInt(72);

        Map<String, Object> result = service.report(input);

        assertThat(result.get("level")).isEqualTo("normal");
        assertThat(result.get("workOrderId")).isNull();
    }

    @Test
    void locationReportMarksAlertWhenOutOfFence() {
        when(iotDeviceService.findBySn("BAND-WXL-001")).thenReturn(band);
        ElderLocationPoint point = new ElderLocationPoint();
        point.setLng(new BigDecimal("116.481500"));
        point.setLat(new BigDecimal("39.990500"));
        when(locationService.ingest(eq(1L), eq("BAND-WXL-001"), eq("116.4815,39.9905"), any(), eq(false)))
                .thenReturn(new LocationService.ReportResult(point, "定位已记录，并触发电子围栏越界告警", true));

        IotEvent input = new IotEvent();
        input.setDeviceSn("BAND-WXL-001");
        input.setEventType("location");
        input.setValueText("116.4815,39.9905");

        Map<String, Object> result = service.report(input);

        assertThat(result.get("locationAlert")).isEqualTo(true);
        assertThat(result.get("level")).isEqualTo("danger");
        verify(iotEventService).save(any(IotEvent.class));
    }

    @Test
    void sosTriggerSendsFirstRoundFamilyNotification() {
        when(emergencyEventService.save(any(EmergencyEvent.class))).thenAnswer(invocation -> {
            ((EmergencyEvent) invocation.getArgument(0)).setId(404L);
            return true;
        });
        when(familyElderService.userIdsOfElder(1L)).thenReturn(List.of(9L));
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setId(1L);
        order.setOrderNo("WO-404");
        when(communityWorkOrderService.createOrder(eq(1L), eq("王秀兰"), eq("13800000001"),
                eq("manual"), anyString(), anyString(), eq("high"))).thenReturn(order);

        Map<String, Object> linked = service.triggerEmergency(
                elder, band, "manual", "紧急呼救", "王秀兰 触发紧急呼救");

        // G-R3：设备紧急事件首轮必须通知第一联系人，且不阻塞 3 分钟升级兜底
        verify(notificationService).notifyElderPrimary(eq(1L), eq(NotificationService.SEVERITY_CRITICAL),
                eq("sos:404"), eq("紧急呼救"), anyString());
        assertThat(linked).containsEntry("emergencyId", 404L);
        assertThat(linked).containsEntry("workOrderId", 1L);
    }

    @Test
    void sosTriggerRateLimitedThrows429() {
        ReflectionTestUtils.setField(service, "sosRateLimitEnabled", true);
        ReflectionTestUtils.setField(service, "sosRateLimit", 5);
        ReflectionTestUtils.setField(service, "sosRateLimitWindowSeconds", 60);
        when(rateLimitService.tryAcquire(eq("sos:device:elder:1"), eq(5), eq(60000L)))
                .thenReturn(false);

        assertThatThrownBy(() -> service.triggerEmergency(
                elder, band, "device", "紧急呼救", "手环触发 SOS"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("429");

        verify(emergencyEventService, never()).save(any(EmergencyEvent.class));
        verify(notificationService, never()).notifyElderPrimary(
                anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void demoSosOnlyRecordsEventWithoutEmergencyWorkOrderOrPush() {
        when(iotDeviceService.findBySn("BAND-WXL-001")).thenReturn(band);
        when(elderService.getById(1L)).thenReturn(elder);

        IotEvent input = new IotEvent();
        input.setDeviceSn("BAND-WXL-001");
        input.setEventType("sos");
        input.setValueText("模拟器一键呼救");
        input.setSourceType(IotEvent.SOURCE_DEMO);

        Map<String, Object> result = service.report(input);

        assertThat(result.get("demo")).isEqualTo(true);
        assertThat(result.get("sourceType")).isEqualTo(IotEvent.SOURCE_DEMO);
        assertThat(result.get("emergencyId")).isNull();
        assertThat(result.get("workOrderId")).isNull();

        ArgumentCaptor<IotEvent> captor = ArgumentCaptor.forClass(IotEvent.class);
        verify(iotEventService).save(captor.capture());
        assertThat(captor.getValue().getDedupeNote()).startsWith(IotEvent.DEMO_NOTE_PREFIX);
        assertThat(captor.getValue().isDemoSource()).isTrue();

        // 演示来源不得触发真实告警、社区工单与任何推送/通知
        verify(emergencyEventService, never()).save(any(EmergencyEvent.class));
        verify(communityWorkOrderService, never()).createOrder(anyLong(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString());
        verify(eventStreamService, never()).broadcast(anyString(), any());
        verify(eventStreamService, never()).publishToUsers(any(), anyString(), any());
        verify(notificationService, never()).notifyElderPrimary(anyLong(), anyString(), anyString(),
                anyString(), anyString());
    }

    @Test
    void simulatedAliasIsTreatedAsDemoAndRecordsOnly() {
        when(iotDeviceService.findBySn("BAND-WXL-001")).thenReturn(band);
        when(elderService.getById(1L)).thenReturn(elder);

        IotEvent input = new IotEvent();
        input.setDeviceSn("BAND-WXL-001");
        input.setEventType("heart_rate");
        input.setValueInt(150);
        input.setSourceType(IotEvent.SOURCE_SIMULATED);

        Map<String, Object> result = service.report(input);

        assertThat(result.get("demo")).isEqualTo(true);
        assertThat(result.get("emergencyId")).isNull();
        verify(emergencyEventService, never()).save(any(EmergencyEvent.class));
        verify(communityWorkOrderService, never()).createOrder(anyLong(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString());
        ArgumentCaptor<IotEvent> captor = ArgumentCaptor.forClass(IotEvent.class);
        verify(iotEventService).save(captor.capture());
        assertThat(captor.getValue().getDedupeNote()).startsWith(IotEvent.DEMO_NOTE_PREFIX);
    }

    @Test
    void demoBoxOpenDoesNotConfirmRealMedicationRecords() {
        when(iotDeviceService.findBySn("BOX-WXL-001")).thenReturn(box);
        when(elderService.getById(1L)).thenReturn(elder);

        IotEvent input = new IotEvent();
        input.setDeviceSn("BOX-WXL-001");
        input.setEventType("box_open");
        input.setSourceType(IotEvent.SOURCE_DEMO);

        Map<String, Object> result = service.report(input);

        assertThat(result.get("autoConfirmed")).isEqualTo(0);
        verify(voiceRecordService, never()).update(any());
        verify(voiceRecordService, never()).count(any());
        verify(iotEventService).save(any(IotEvent.class));
    }

    @Test
    void realSosStillTriggersEmergencyWorkOrderAndPush() {
        when(iotDeviceService.findBySn("BAND-WXL-001")).thenReturn(band);
        when(elderService.getById(1L)).thenReturn(elder);
        when(emergencyEventService.save(any(EmergencyEvent.class))).thenAnswer(invocation -> {
            ((EmergencyEvent) invocation.getArgument(0)).setId(99L);
            return true;
        });
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setId(7L);
        order.setOrderNo("WO-7");
        when(communityWorkOrderService.createOrder(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(order);

        IotEvent input = new IotEvent();
        input.setDeviceSn("BAND-WXL-001");
        input.setEventType("sos");

        Map<String, Object> result = service.report(input);

        assertThat(result.get("demo")).isEqualTo(false);
        assertThat(result.get("emergencyId")).isEqualTo(99L);
        assertThat(result.get("workOrderId")).isEqualTo(7L);
        verify(emergencyEventService).save(any(EmergencyEvent.class));
        verify(communityWorkOrderService).createOrder(any(), any(), any(), any(), any(), any(), any());
    }
}
