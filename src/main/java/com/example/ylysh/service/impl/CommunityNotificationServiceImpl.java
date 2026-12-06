package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CommunityNotification;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.mapper.CommunityNotificationMapper;
import com.example.ylysh.service.CommunityNotificationService;
import com.example.ylysh.service.CommunityUserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class CommunityNotificationServiceImpl
        extends ServiceImpl<CommunityNotificationMapper, CommunityNotification>
        implements CommunityNotificationService {

    private final CommunityUserService communityUserService;

    @Override
    public void notifyUsers(Collection<Long> userIds, String community, String type,
                            String title, String content, Long orderId, Long elderId) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            List<Long> targets = userIds.stream()
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .collect(Collectors.toList());
            targets = skipDuplicatedUnread(targets, type, orderId);
            if (targets.isEmpty()) {
                return;
            }
            List<CommunityNotification> messages = targets.stream()
                    .map(userId -> {
                        CommunityNotification message = new CommunityNotification();
                        message.setUserId(userId);
                        message.setCommunity(community);
                        message.setType(type == null ? "system" : type);
                        message.setTitle(truncate(title, 120));
                        message.setContent(truncate(content, 500));
                        message.setOrderId(orderId);
                        message.setElderId(elderId);
                        message.setReadFlag(0);
                        message.setCreatedAt(now);
                        return message;
                    })
                    .collect(Collectors.toList());
            saveBatch(messages);
        } catch (Exception e) {
            // 消息落库失败不影响工单与设备主流程
            log.warn("社区站内消息写入失败：{}", e.getMessage());
        }
    }

    /**
     * P0-3：同一工单同一类型若已有未读消息，就不再给对应用户重复投递。
     * 这样即使定时任务重复触发，消息中心也不会被同类通知刷成几千条。
     */
    private List<Long> skipDuplicatedUnread(List<Long> userIds, String type, Long orderId) {
        if (orderId == null) {
            return userIds;
        }
        List<CommunityNotification> unread = list(Wrappers.<CommunityNotification>lambdaQuery()
                .in(CommunityNotification::getUserId, userIds)
                .eq(CommunityNotification::getOrderId, orderId)
                .eq(CommunityNotification::getType, type == null ? "system" : type)
                .eq(CommunityNotification::getReadFlag, 0));
        if (unread.isEmpty()) {
            return userIds;
        }
        java.util.Set<Long> pending = unread.stream()
                .map(CommunityNotification::getUserId)
                .collect(Collectors.toSet());
        return userIds.stream().filter(userId -> !pending.contains(userId)).collect(Collectors.toList());
    }

    @Override
    public void notifyCommunity(String community, String type,
                                String title, String content, Long orderId, Long elderId) {
        if (community == null || community.isBlank()) {
            return;
        }
        List<Long> userIds = communityUserService.list(Wrappers.<CommunityUser>lambdaQuery()
                        .eq(CommunityUser::getCommunity, community)
                        .eq(CommunityUser::getStatus, 1))
                .stream()
                .map(CommunityUser::getId)
                .collect(Collectors.toList());
        notifyUsers(userIds, community, type, title, content, orderId, elderId);
    }

    @Override
    public List<Map<String, Object>> listMessages(Long userId, boolean unreadOnly, int limit) {
        if (userId == null) {
            return List.of();
        }
        int size = Math.min(Math.max(limit, 1), 100);
        return list(Wrappers.<CommunityNotification>lambdaQuery()
                        .eq(CommunityNotification::getUserId, userId)
                        .eq(unreadOnly, CommunityNotification::getReadFlag, 0)
                        .orderByDesc(CommunityNotification::getCreatedAt)
                        .orderByDesc(CommunityNotification::getId)
                        .last("LIMIT " + size))
                .stream()
                .map(message -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", message.getId());
                    item.put("type", message.getType());
                    item.put("title", message.getTitle());
                    item.put("content", message.getContent());
                    item.put("orderId", message.getOrderId());
                    item.put("elderId", message.getElderId());
                    item.put("readFlag", message.getReadFlag());
                    item.put("createdAt", message.getCreatedAt());
                    return item;
                })
                .collect(Collectors.toList());
    }

    @Override
    public long unreadCount(Long userId) {
        if (userId == null) {
            return 0;
        }
        return count(Wrappers.<CommunityNotification>lambdaQuery()
                .eq(CommunityNotification::getUserId, userId)
                .eq(CommunityNotification::getReadFlag, 0));
    }

    @Override
    public boolean markRead(Long userId, Long id) {
        if (userId == null || id == null) {
            return false;
        }
        CommunityNotification message = getById(id);
        if (message == null || !userId.equals(message.getUserId())) {
            return false;
        }
        if (Integer.valueOf(1).equals(message.getReadFlag())) {
            return true;
        }
        message.setReadFlag(1);
        return updateById(message);
    }

    @Override
    public int markAllRead(Long userId) {
        if (userId == null) {
            return 0;
        }
        List<CommunityNotification> unread = list(Wrappers.<CommunityNotification>lambdaQuery()
                .eq(CommunityNotification::getUserId, userId)
                .eq(CommunityNotification::getReadFlag, 0));
        for (CommunityNotification message : unread) {
            message.setReadFlag(1);
        }
        if (unread.isEmpty()) {
            return 0;
        }
        updateBatchById(unread);
        return unread.size();
    }

    @Override
    public int cleanExpired(int days) {
        LocalDateTime before = LocalDateTime.now().minusDays(Math.max(days, 1));
        List<CommunityNotification> expired = list(Wrappers.<CommunityNotification>lambdaQuery()
                .eq(CommunityNotification::getReadFlag, 1)
                .lt(CommunityNotification::getCreatedAt, before));
        if (expired.isEmpty()) {
            return 0;
        }
        removeByIds(expired.stream().map(CommunityNotification::getId).collect(Collectors.toList()));
        return expired.size();
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}
