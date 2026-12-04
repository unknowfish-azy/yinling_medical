package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.CareMessage;

import java.util.List;
import java.util.Map;

/**
 * 家属与社区的沟通会话。
 * <p>
 * 两侧未读分开记：家属进来只清自己那一侧的未读，社区点开只清社区那一侧的，
 * 共用一列会出现「社区看过之后家属那边也变成已读」。
 */
public interface CareMessageService extends IService<CareMessage> {

    /**
     * 追加一条消息。senderRole 只接受 family / community，
     * system 留给服务端内部写系统事件，避免被外部伪装。
     */
    CareMessage append(Long elderId, Long orderId, String community,
                       String senderRole, Long senderId, String senderName, String content);

    /** 会话记录，按时间正序（最多最近 limit 条） */
    List<CareMessage> thread(Long elderId, int limit);

    /** 家属侧未读数 */
    long unreadForFamily(Long elderId);

    /** 社区侧未读数 */
    long unreadForCommunity(Long elderId);

    /** 家属读完了，把家属侧未读清零，返回更新条数 */
    int markReadByFamily(Long elderId);

    /** 社区看过了，把社区侧未读清零，返回更新条数 */
    int markReadByCommunity(Long elderId);

    /** 会话摘要：最后一条消息 + 双方未读数，供社区端老人列表/工单页显示角标 */
    Map<String, Object> summary(Long elderId);
}
