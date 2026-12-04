package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.CommunityNotification;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 社区站内消息中心：工单流转、设备异常、SLA 超时等事件落库为待办消息，
 * 与 SSE 实时推送互补，保证刷新或离线后仍能看到未处理事项。
 */
public interface CommunityNotificationService extends IService<CommunityNotification> {

    /** 推送给指定工作人员（同一事件按用户分别留存已读状态） */
    void notifyUsers(Collection<Long> userIds, String community, String type,
                     String title, String content, Long orderId, Long elderId);

    /** 推送给同社区全部启用人员 */
    void notifyCommunity(String community, String type,
                         String title, String content, Long orderId, Long elderId);

    /** 当前用户消息列表，unreadOnly 为 true 时只返回未读 */
    List<Map<String, Object>> listMessages(Long userId, boolean unreadOnly, int limit);

    /** 当前用户未读消息数 */
    long unreadCount(Long userId);

    /** 标记单条已读，仅本人消息可标记 */
    boolean markRead(Long userId, Long id);

    /** 全部标记已读 */
    int markAllRead(Long userId);

    /** 清理指定天数之前的已读消息，返回清理条数 */
    int cleanExpired(int days);
}
