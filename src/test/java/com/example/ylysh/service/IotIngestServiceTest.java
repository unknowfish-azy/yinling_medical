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
import com.example.ylysh.entity.VoiceRecord;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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

    private IotIngestService service;
    private IotDevice band;
    private IotDevice box;
    private Elder elder;

    @BeforeEach
    void setUp() {
        service = new IotIngestService(iotDeviceService, iotEventService, elderService,
                voiceRecordService, emergencyEventService, familyElderService,
                eventStreamService, communityWorkOrderService, locationService,
                notifyBlockRuleService, iotEventDeduper, alertRuleService);
        when(iotEventDeduper.inspect(any(), anyString(), any(), any()))
                .thenReturn(new IotEventDeduper.Result("fp-test", false, null, null, 0.8));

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
        when(locationService.ingest(eq(1L), eq("BAND-WXL-001"), eq("116.4815,39.9905"), any()))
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
}
