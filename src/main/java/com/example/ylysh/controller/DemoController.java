package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.CommunityWorkOrder;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.entity.MedicationPlan;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.CommunityWorkOrderService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.EmergencyEventService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.LocationService;
import com.example.ylysh.service.MedicationPlanService;
import com.example.ylysh.service.VoiceRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 演示辅助接口：现场演示时可一键模拟呼救、重置今日打卡数据，
 * 避免手动改数据库，也方便反复演示老人端确认流程。
 * <p>
 * 仅在 dev/eval 环境注册，生产（prod）不加载该控制器，避免演示接口残留为破坏性入口。
 */
@Profile({"dev", "eval"})
@RestController
@RequestMapping("/api/demo")
@RequiredArgsConstructor
public class DemoController {

    /** 演示数据标记：与 sql/demo_data.sql 中写入的 device_sn 保持一致 */
    private static final String DEMO_TAG = "DEMO-SEED";

    private final FamilyElderService familyElderService;
    private final ElderService elderService;
    private final MedicationPlanService medicationPlanService;
    private final VoiceRecordService voiceRecordService;
    private final EmergencyEventService emergencyEventService;
    private final CommunityUserService communityUserService;
    private final CommunityWorkOrderService communityWorkOrderService;
    private final LocationService locationService;

    /**
     * 生成一天生活轨迹（演示用）：家 → 公园 → 早餐店 → 菜市场 → 社区卫生服务站 → 家。
     * 仅生成到当前时刻为止的定位点，避免出现「未来轨迹」。
     */
    @PostMapping("/location-trail")
    public Result<Map<String, Object>> simulateLocationTrail(
            @RequestParam(required = false) String date,
            @RequestParam(required = false) Long elderId) {
        Elder elder = writableElderOrFirst(elderId);
        if (elder == null) {
            return Result.fail(elderId == null
                    ? "当前账号还没有绑定老人，请先到「老人绑定」页添加"
                    : "该老人不在您的绑定范围内，或您没有写入权限");
        }
        try {
            LocalDate day = LocalDate.now();
            if (date != null && !date.isBlank()) {
                day = LocalDate.parse(date.trim());
            }
            Map<String, Object> data = locationService.seedDemoTrail(elder, day);
            // 明确返回演示来源标记：轨迹点已写 source='demo'，不计入统计/最新位置口径
            data.put("sourceType", "demo");
            data.put("excludedFromStats", true);
            return Result.ok(data);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 模拟老人走出电子围栏：上报一个距家约 1.2 公里的定位点。
     * 该点以 source='demo' 落库并打演示标记，只用于演示，绝不触发真实家属告警、
     * 通知与社区「疑似走失」工单。
     */
    @PostMapping("/location-away")
    public Result<Map<String, Object>> simulateLocationAway() {
        Elder elder = firstBoundElder();
        if (elder == null) {
            return Result.fail("当前账号还没有绑定老人，请先到「老人绑定」页添加");
        }
        try {
            Map<String, Object> data = locationService.seedDemoAway(elder);
            data.put("sourceType", "demo");
            data.put("excludedFromStats", true);
            return Result.ok(data);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 模拟老人发起一次 SOS：写入未处理呼救，家属端轮询后立即出现强提醒。
     */
    @PostMapping("/sos")
    public Result<Map<String, Object>> simulateSos() {
        Elder elder = firstBoundElder();
        if (elder == null) {
            return Result.fail("当前账号还没有绑定老人，请先到「老人绑定」页添加");
        }

        EmergencyEvent event = new EmergencyEvent();
        event.setElderId(elder.getId());
        event.setElderlyName(elder.getName());
        event.setEventType("SOS 一键呼救（演示）");
        event.setStatus(0);
        event.setNotifyLevel(1);
        event.setSecondContact("社区网格员 张敏（演示数据）");
        event.setCreateTime(LocalDateTime.now());
        emergencyEventService.save(event);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", event.getId());
        data.put("elderlyName", elder.getName());
        return Result.ok(data);
    }

    /**
     * 重置今日演示数据：删除今天的演示语音记录与演示呼救，
     * 并为第一位启用中的用药计划重新生成一条「待确认」提醒，方便重复演示。
     */
    @PostMapping("/reset")
    public Result<Map<String, Object>> reset() {
        Elder elder = firstBoundElder();
        if (elder == null) {
            return Result.fail("当前账号还没有绑定老人，请先到「老人绑定」页添加");
        }
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();

        long removedRecords = voiceRecordService.count(Wrappers.<VoiceRecord>lambdaQuery()
                .eq(VoiceRecord::getElderId, elder.getId())
                .eq(VoiceRecord::getDeviceSn, DEMO_TAG)
                .ge(VoiceRecord::getCreatedAt, todayStart));
        if (removedRecords > 0) {
            voiceRecordService.remove(Wrappers.<VoiceRecord>lambdaQuery()
                    .eq(VoiceRecord::getElderId, elder.getId())
                    .eq(VoiceRecord::getDeviceSn, DEMO_TAG)
                    .ge(VoiceRecord::getCreatedAt, todayStart));
        }

        long removedEvents = emergencyEventService.count(Wrappers.<EmergencyEvent>lambdaQuery()
                .like(EmergencyEvent::getSecondContact, "演示数据")
                .ge(EmergencyEvent::getCreateTime, todayStart));
        if (removedEvents > 0) {
            emergencyEventService.remove(Wrappers.<EmergencyEvent>lambdaQuery()
                    .like(EmergencyEvent::getSecondContact, "演示数据")
                    .ge(EmergencyEvent::getCreateTime, todayStart));
        }

        MedicationPlan plan = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                        .eq(MedicationPlan::getElderId, elder.getId())
                        .eq(MedicationPlan::getStatus, 1)
                        .orderByAsc(MedicationPlan::getRemindTime)
                        .last("LIMIT 1"))
                .stream().findFirst().orElse(null);

        Long newRecordId = null;
        if (plan != null) {
            VoiceRecord record = new VoiceRecord();
            record.setElderId(elder.getId());
            record.setPlanId(plan.getId());
            record.setDeviceSn(DEMO_TAG);
            // audio_path 为非空列，演示记录用占位协议表示无需真实音频
            record.setAudioPath("demo://pending-confirm");
            record.setEvidenceType("voice");
            record.setStatus(0);
            record.setCreatedAt(LocalDateTime.now());
            voiceRecordService.save(record);
            newRecordId = record.getId();

            medicationPlanService.update(Wrappers.<MedicationPlan>lambdaUpdate()
                    .eq(MedicationPlan::getId, plan.getId())
                    .set(MedicationPlan::getLastRemindDate, LocalDate.now()));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elderName", elder.getName());
        data.put("removedRecords", removedRecords);
        data.put("removedEvents", removedEvents);
        data.put("newRecordId", newRecordId);
        data.put("medicineName", plan == null ? null : plan.getMedicineName());
        return Result.ok(data);
    }

    /**
     * 演示接口会写入轨迹、呼救与用药记录，{@code /reset-all} 还会物理删除近 60 天数据，
     * 所以这里只挑「可写」的老人；只读成员不该因为绑定关系就拿到演示写权限。
     */
    private Elder firstBoundElder() {
        List<Long> elderIds = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderIds.isEmpty()) {
            return null;
        }
        Long writableId = elderIds.stream()
                .filter(elderId -> familyElderService.canWrite(UserContext.getUserId(), elderId))
                .findFirst()
                .orElse(null);
        return writableId == null ? null : elderService.getById(writableId);
    }

    /**
     * 指定老人时先校验绑定与写权限，避免前端下拉选了谁、演示数据却写到第一位老人名下。
     * 未指定时沿用原有「第一位可写老人」行为。
     */
    private Elder writableElderOrFirst(Long elderId) {
        if (elderId == null) {
            return firstBoundElder();
        }
        Long userId = UserContext.getUserId();
        if (!familyElderService.elderIdsOf(userId).contains(elderId)
                || !familyElderService.canWrite(userId, elderId)) {
            return null;
        }
        return elderService.getById(elderId);
    }

    /**
     * 一键重建完整演示数据：清空当前家属绑定老人的近 60 天数据，
     * 重新生成近 60 天用药记录、历史呼救与社区工单，演示前无需手工准备。
     */
    @PostMapping("/reset-all")
    public Result<Map<String, Object>> resetAll() {
        List<Elder> elders = familyElderService.eldersOf(UserContext.getUserId()).stream()
                // 重建演示数据会物理删除近 60 天记录，只读成员不能触发
                .filter(elder -> familyElderService.canWrite(UserContext.getUserId(), elder.getId()))
                .toList();
        if (elders.isEmpty()) {
            return Result.fail("当前账号没有可操作的老人（只读成员不能重建演示数据）");
        }
        List<Long> elderIds = elders.stream().map(Elder::getId).toList();
        LocalDateTime windowStart = LocalDate.now().minusDays(59).atStartOfDay();

        // 1. 清理演示窗口内的旧数据，保证每次重置后的指标完全一致
        voiceRecordService.remove(Wrappers.<VoiceRecord>lambdaQuery()
                .in(VoiceRecord::getElderId, elderIds)
                .ge(VoiceRecord::getCreatedAt, windowStart));
        emergencyEventService.remove(Wrappers.<EmergencyEvent>lambdaQuery()
                .in(EmergencyEvent::getElderId, elderIds)
                .ge(EmergencyEvent::getCreateTime, windowStart));
        // 历史呼救可能没有 elder_id，按老人姓名兜底清理，避免旧数据污染效果指标
        List<String> elderNames = elders.stream().map(Elder::getName).toList();
        emergencyEventService.remove(Wrappers.<EmergencyEvent>lambdaQuery()
                .isNull(EmergencyEvent::getElderId)
                .in(EmergencyEvent::getElderlyName, elderNames)
                .ge(EmergencyEvent::getCreateTime, windowStart));
        communityWorkOrderService.remove(Wrappers.<CommunityWorkOrder>lambdaQuery()
                .in(CommunityWorkOrder::getElderId, elderIds)
                .like(CommunityWorkOrder::getContent, "演示数据"));

        // 2. 按每位老人的真实用药计划逐条生成近 60 天记录：
        //    前 30 天漏服较多，近 30 天明显改善，保证依从率口径与看板一致
        int created = 0;
        LocalDate today = LocalDate.now();
        for (Elder elder : elders) {
            List<MedicationPlan> plans = medicationPlanService.list(Wrappers.<MedicationPlan>lambdaQuery()
                    .eq(MedicationPlan::getElderId, elder.getId())
                    .orderByAsc(MedicationPlan::getRemindTime));

            // 把计划创建时间回拨到演示窗口之前，避免早期日期因"计划尚未创建"导致依从率口径失真
            for (MedicationPlan plan : plans) {
                if (plan.getCreatedAt() == null || plan.getCreatedAt().isAfter(windowStart)) {
                    plan.setCreatedAt(windowStart.minusDays(1));
                    medicationPlanService.updateById(plan);
                }
            }

            for (int offset = 59; offset >= 0; offset--) {
                LocalDate day = today.minusDays(offset);
                if (plans.isEmpty()) {
                    created += saveDemoRecord(elder.getId(), null, day.atTime(8, 0), 3);
                    continue;
                }
                for (int planIndex = 0; planIndex < plans.size(); planIndex++) {
                    MedicationPlan plan = plans.get(planIndex);
                    LocalTime remindTime = plan.getRemindTime() == null
                            ? LocalTime.of(8, 0) : plan.getRemindTime();
                    int status;
                    if (offset == 0 && remindTime.isAfter(LocalTime.now())) {
                        // 今天尚未到提醒时间的计划保持待确认，方便演示语音打卡
                        status = 0;
                    } else if (offset > 30) {
                        // 上一周期：约 6 成依从，存在漏服与严重漏服
                        status = (offset + planIndex * 5) % 6 == 0 ? 7
                                : (offset + planIndex * 3) % 4 == 0 ? 6 : 3;
                    } else {
                        // 本周期：干预后稳定在 9 成以上
                        status = (offset + planIndex * 7) % 19 == 0 ? 6 : 3;
                    }
                    created += saveDemoRecord(elder.getId(), plan.getId(), day.atTime(remindTime), status);
                }
            }

            // 3. 历史呼救：上一周期 5 条、本周期 3 条，平均响应时长逐步缩短
            int[] previousOffsets = {52, 48, 44, 40, 36};
            for (int offset : previousOffsets) {
                saveDemoSos(elder, today.minusDays(offset).atTime(9 + (offset % 5), 15), 18);
            }
            int[] currentOffsets = {4, 3, 2};
            for (int offset : currentOffsets) {
                saveDemoSos(elder, today.minusDays(offset).atTime(10 + offset, 15), 4);
            }

            // 4. 社区工单：历史工单已完成，保留两条待接单供现场演示接单流程
            seedDemoOrders(elder, today);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("elders", elders.stream().map(Elder::getName).toList());
        data.put("createdRecords", created);
        data.put("days", 60);
        return Result.ok(data);
    }

    /** 生成一条演示呼救，并按响应分钟数写入接单/处理时间 */
    private void saveDemoSos(Elder elder, LocalDateTime time, int responseMinutes) {
        EmergencyEvent event = new EmergencyEvent();
        event.setElderId(elder.getId());
        event.setElderlyName(elder.getName());
        event.setEventType("SOS 一键呼救（演示）");
        event.setStatus(1);
        event.setNotifyLevel(responseMinutes > 10 ? 2 : 1);
        event.setSecondContact("社区网格员 张敏（演示数据）");
        event.setCreateTime(time);
        event.setAckTime(time.plusMinutes(Math.max(1, responseMinutes - 2)));
        event.setAckBy("演示家属");
        event.setEscalateTime(responseMinutes > 10 ? time.plusMinutes(3) : null);
        event.setHandleTime(time.plusMinutes(responseMinutes));
        event.setHandleBy("演示家属");
        event.setHandleRemark("已电话联系老人，确认身体无碍，已提醒按时服药");
        emergencyEventService.save(event);
    }

    /** 演示工单：前 5 条已完成，最近 2 条待接单，便于现场演示社区接单 */
    private void seedDemoOrders(Elder elder, LocalDate today) {
        CommunityUser grid = communityUserService.findByUsername("grid01");
        CommunityUser doctor = communityUserService.findByUsername("doctor01");
        int[] doneOffsets = {26, 22, 18, 15, 12, 9, 6, 4, 1};
        int seq = 0;
        for (int offset : doneOffsets) {
            LocalDateTime createTime = today.minusDays(offset).atTime(14, 20);
            LocalDateTime acceptTime = createTime.plusMinutes(2 + offset % 3);
            LocalDateTime finishTime = acceptTime.plusMinutes(5 + offset);
            createDemoOrder(elder, grid, doctor, seq++, createTime, acceptTime, finishTime,
                    2, "已电话回访，老人已按医嘱补服，家属已知晓");
        }
        // 上一周期的历史工单，全部已闭环，用于效果对比
        for (int offset : new int[]{50, 45, 40, 36}) {
            LocalDateTime createTime = today.minusDays(offset).atTime(10, 30);
            LocalDateTime acceptTime = createTime.plusMinutes(12);
            LocalDateTime finishTime = acceptTime.plusMinutes(35);
            createDemoOrder(elder, grid, doctor, seq++, createTime, acceptTime, finishTime,
                    2, "已上门查看并完成用药宣教");
        }
        for (int minutesAgo : new int[]{8, 26}) {
            LocalDateTime createTime = LocalDateTime.now().minusMinutes(minutesAgo);
            createDemoOrder(elder, grid, doctor, seq++, createTime, null, null,
                    0, null);
        }
    }

    private void createDemoOrder(Elder elder, CommunityUser grid, CommunityUser doctor, int seq,
                                 LocalDateTime createTime, LocalDateTime acceptTime,
                                 LocalDateTime finishTime, int status, String remark) {
        CommunityUser assignee = seq % 3 == 0 && doctor != null ? doctor : grid;
        CommunityWorkOrder order = new CommunityWorkOrder();
        order.setOrderNo("DEMO-" + elder.getId() + "-" + createTime.toLocalDate() + "-" + seq);
        order.setElderId(elder.getId());
        order.setElderName(elder.getName());
        order.setElderPhone(elder.getPhone());
        order.setSource(seq % 2 == 0 ? "missed" : "sos");
        order.setTitle(seq % 2 == 0 ? "漏服关怀回访" : "紧急呼救处置");
        order.setContent("社区干预演示数据：联系老人确认身体与服药情况，必要时上门查看。");
        order.setRiskLevel(seq % 2 == 0 ? "medium" : "high");
        order.setAssigneeId(assignee == null ? null : assignee.getId());
        order.setAssigneeName(assignee == null ? null : assignee.getRealName());
        order.setAssigneeRole(assignee == null ? null : assignee.getRole());
        order.setStatus(status);
        order.setSlaMinutes(15);
        order.setDeadline(createTime.plusMinutes(15));
        order.setAcceptTime(acceptTime);
        order.setFinishTime(finishTime);
        order.setFinishRemark(remark);
        order.setCreateTime(createTime);
        communityWorkOrderService.save(order);
    }

    private int saveDemoRecord(Long elderId, Long planId, LocalDateTime createdAt, int status) {
        VoiceRecord record = new VoiceRecord();
        record.setElderId(elderId);
        record.setPlanId(planId);
        record.setDeviceSn(DEMO_TAG);
        record.setAudioPath("demo://seed");
        record.setEvidenceType("voice");
        record.setStatus(status);
        record.setAsrText(status == 3 ? "我已经吃过药了" : status == 0 ? null : "今天有点不舒服，还没吃药");
        record.setCreatedAt(createdAt);
        voiceRecordService.save(record);
        return 1;
    }
}
