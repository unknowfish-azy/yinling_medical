package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.config.FeishuAcceptanceProperties;
import com.example.ylysh.entity.AcceptanceNotify;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.mapper.AcceptanceNotifyMapper;
import com.example.ylysh.mapper.AdminUserMapper;
import com.example.ylysh.service.feishu.FeishuAcceptanceMessage;
import com.example.ylysh.service.feishu.FeishuAcceptanceSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 验收通知编排：落库 + 触发飞书消息。
 * <p>
 * 触发规则：新建待验收任务、验收状态变更、验收逾期（每 24 小时最多提醒一次）。
 * 发送失败不阻断验收流程，仅记录 delivery_status 与错误原因，便于补偿重发。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AcceptanceNotifyService {

    /** 逾期重复提醒最小间隔 */
    private static final int OVERDUE_INTERVAL_HOURS = 24;

    /** 无会话身份（定时任务）的审计人 */
    private static final String SYSTEM_ACTOR = "system";

    /** 允许的验收目标状态，与 Controller 校验保持一致 */
    private static final Set<String> ALLOWED_STATUSES = Set.of(
            AcceptanceNotify.STATUS_PENDING,
            AcceptanceNotify.STATUS_APPROVED,
            AcceptanceNotify.STATUS_REJECTED);

    private final AcceptanceNotifyMapper mapper;
    private final FeishuAcceptanceSender sender;
    private final FeishuAcceptanceProperties properties;
    private final AuditLogService auditLogService;
    private final AdminUserMapper adminUserMapper;

    /**
     * 新建待验收任务并触发创建通知。
     */
    @Transactional
    public AcceptanceNotify create(String itemName, String submitter, LocalDateTime submitTime,
                                   String attachments, LocalDateTime dueAt, String operator) {
        Long existed = mapper.selectCount(Wrappers.<AcceptanceNotify>lambdaQuery()
                .eq(AcceptanceNotify::getItemName, itemName)
                .eq(AcceptanceNotify::getSubmitter, submitter));
        if (existed != null && existed > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该提交人已存在同名待验收项：" + itemName);
        }

        LocalDateTime now = LocalDateTime.now();
        AcceptanceNotify entity = new AcceptanceNotify();
        entity.setItemName(itemName);
        entity.setSubmitter(submitter);
        entity.setSubmitterId(resolveSubmitterId(submitter));
        entity.setSubmitTime(submitTime == null ? now : submitTime);
        entity.setAttachments(attachments == null ? "" : attachments);
        entity.setStatus(AcceptanceNotify.STATUS_PENDING);
        entity.setEventType(AcceptanceNotify.EVENT_CREATED);
        entity.setDueAt(dueAt == null ? now : dueAt);
        entity.setDeliveryStatus(AcceptanceNotify.DELIVERY_PENDING);
        entity.setRetryCount(0);
        entity.setLastError("");
        entity.setLastOverdueNotifyAt(entity.getSubmitTime());
        // entry_url 为 NOT NULL：先占位，插入拿到自增 ID 后立即回填
        entity.setEntryUrl("");
        entity.setCreatedAt(now);
        entity.setCreateBy(operator);
        entity.setCreateTime(now);
        entity.setUpdatedAt(now);
        entity.setUpdateBy(operator);
        entity.setUpdateTime(now);
        try {
            mapper.insert(entity);
        } catch (DuplicateKeyException e) {
            // 并发窗口：预检查通过后另一请求已插入，由唯一键兜底，转成可读提示
            log.warn("创建验收通知撞唯一键 uk_item_submitter：itemName={}, submitter={}", itemName, submitter);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "提交人「" + submitter + "」已提交同名待验收项，请勿重复提交");
        }

        entity.setEntryUrl(buildEntryUrl(entity.getId()));
        mapper.updateById(entity);

        audit("acceptance.notify.create", entity.getId(),
                "新建待验收任务：" + itemName + "，提交人：" + submitter);
        deliver(entity, null, operator);
        return entity;
    }

    /**
     * 验收状态变更并触发状态变更通知。
     */
    @Transactional
    public AcceptanceNotify changeStatus(Long id, String newStatus, String operator) {
        if (!ALLOWED_STATUSES.contains(newStatus)) {
            // 服务层兜底：Controller 已校验，内部调用方仍需被约束
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "非法的验收状态：" + newStatus + "，仅支持 PENDING/APPROVED/REJECTED");
        }
        AcceptanceNotify entity = mapper.selectById(id);
        if (entity == null) {
            throw new IllegalArgumentException("验收通知记录不存在：" + id);
        }
        entity.setStatus(newStatus);
        entity.setEventType(AcceptanceNotify.EVENT_STATUS_CHANGED);
        entity.setUpdatedAt(LocalDateTime.now());
        entity.setUpdateBy(operator);
        entity.setUpdateTime(LocalDateTime.now());
        mapper.updateById(entity);
        log.info("验收状态变更：id={} status={} operator={}", id, newStatus, operator);
        audit("acceptance.notify.status", id,
                "验收状态变更：" + newStatus + "，操作人：" + operator);
        deliver(entity, null, operator);
        return entity;
    }

    /**
     * 扫描逾期待验收任务并触发逾期提醒（每 24 小时最多一次）。
     *
     * @return 本次触发的逾期通知数量
     */
    @Transactional
    public int scanOverdue() {
        LocalDateTime now = LocalDateTime.now();
        List<AcceptanceNotify> pending = mapper.selectList(
                Wrappers.<AcceptanceNotify>lambdaQuery()
                        .eq(AcceptanceNotify::getStatus, AcceptanceNotify.STATUS_PENDING)
                        .isNotNull(AcceptanceNotify::getDueAt)
                        .lt(AcceptanceNotify::getDueAt, now));
        int triggered = 0;
        for (AcceptanceNotify entity : pending) {
            LocalDateTime last = entity.getLastOverdueNotifyAt();
            if (last != null && last.plusHours(OVERDUE_INTERVAL_HOURS).isAfter(now)) {
                continue;
            }
            entity.setEventType(AcceptanceNotify.EVENT_OVERDUE);
            entity.setLastOverdueNotifyAt(now);
            entity.setUpdatedAt(now);
            entity.setUpdateBy(SYSTEM_ACTOR);
            entity.setUpdateTime(now);
            // 持久化逾期事件与提醒时间，否则后续 deliver 的回写不会带上这两个字段
            mapper.updateById(entity);
            audit("acceptance.notify.overdue", entity.getId(),
                    "验收逾期提醒：" + entity.getItemName());
            deliver(entity, null, SYSTEM_ACTOR);
            triggered++;
        }
        if (triggered > 0) {
            log.info("验收逾期扫描完成，触发 {} 条提醒", triggered);
        }
        return triggered;
    }

    /**
     * 验收通道审计：服务间令牌/登录态调用按当前身份留痕；定时扫描无会话，记为 system。
     */
    private void audit(String action, Long targetId, String detail) {
        if (UserContext.getUserId() != null) {
            auditLogService.record(action, "acceptance_notify", targetId, detail);
            return;
        }
        auditLogService.recordAs(UserContext.ROLE_SERVICE, null, "system",
                action, "acceptance_notify", targetId, detail);
    }

    private void deliver(AcceptanceNotify entity, FeishuAcceptanceSender.SendResult createResult,
                         String operator) {
        FeishuAcceptanceSender.SendResult result = createResult == null
                ? sender.send(toMessage(entity))
                : createResult;
        if (result.skipped()) {
            entity.setDeliveryStatus(AcceptanceNotify.DELIVERY_SKIPPED);
            entity.setLastError(result.error());
        } else {
            entity.setDeliveryStatus(result.success()
                    ? AcceptanceNotify.DELIVERY_SENT : AcceptanceNotify.DELIVERY_FAILED);
            // last_error 为 NOT NULL：成功路径置空串而非 null
            entity.setLastError(result.success() ? "" : result.error());
        }
        entity.setRetryCount(Math.max(entity.getRetryCount(), result.attempts()));
        entity.setUpdatedAt(LocalDateTime.now());
        entity.setUpdateBy(operator);
        entity.setUpdateTime(LocalDateTime.now());
        mapper.updateById(entity);
    }

    /**
     * 由 submitter 解析提交人ID：先按 real_name/username 匹配 admin_user，
     * 匹配不到返回 0（表示系统/未知）。
     */
    private Long resolveSubmitterId(String submitter) {
        if (!StringUtils.hasText(submitter)) {
            return 0L;
        }
        AdminUser user = adminUserMapper.selectOne(Wrappers.<AdminUser>lambdaQuery()
                .eq(AdminUser::getRealName, submitter).last("LIMIT 1"));
        if (user == null) {
            user = adminUserMapper.selectOne(Wrappers.<AdminUser>lambdaQuery()
                    .eq(AdminUser::getUsername, submitter).last("LIMIT 1"));
        }
        return user == null ? 0L : user.getId();
    }

    private FeishuAcceptanceMessage toMessage(AcceptanceNotify entity) {
        return new FeishuAcceptanceMessage(
                entity.getItemName(), entity.getSubmitter(), entity.getSubmitTime(),
                entity.getEntryUrl(), entity.getAttachments(), entity.getStatus(),
                entity.getEventType(), entity.getDueAt());
    }

    private String buildEntryUrl(Long id) {
        String base = properties.getEntryBaseUrl();
        if (base == null || base.isBlank()) {
            return "/acceptance/" + id;
        }
        return base.endsWith("/") ? base + id : base + "/" + id;
    }
}
