package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CareMessage;
import com.example.ylysh.mapper.CareMessageMapper;
import com.example.ylysh.service.CareMessageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 家属与社区会话实现。
 * <p>
 * 只做「存一句、读一段、清未读」三件事，不在这里判断谁能看谁——
 * 权限在控制器里按账号绑定的老人范围校验，服务层不做业务授权，
 * 否则同一份规则会在社区端和家属端各写一遍，两边迟早不一致。
 */
@Slf4j
@Service
public class CareMessageServiceImpl
        extends ServiceImpl<CareMessageMapper, CareMessage>
        implements CareMessageService {

    private static final Set<String> ALLOWED_SENDER_ROLES = Set.of("family", "community", "system");

    private static final int MAX_CONTENT_LENGTH = 1000;

    private static final int DEFAULT_THREAD_LIMIT = 100;

    @Override
    public CareMessage append(Long elderId, Long orderId, String community,
                              String senderRole, Long senderId, String senderName, String content) {
        if (elderId == null) {
            throw new IllegalArgumentException("缺少老人");
        }
        String role = senderRole == null ? "" : senderRole.trim().toLowerCase();
        if (!ALLOWED_SENDER_ROLES.contains(role)) {
            throw new IllegalArgumentException("发送方角色不合法");
        }
        if ("system".equals(role)) {
            // 系统消息必须由服务端内部调用，没有发送人却声称自己是系统，视为异常
            throw new IllegalArgumentException("系统消息只能由服务端内部写入");
        }
        String text = content == null ? null : content.trim();
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("请输入消息内容");
        }
        if (text.length() > MAX_CONTENT_LENGTH) {
            throw new IllegalArgumentException("消息过长，请控制在 " + MAX_CONTENT_LENGTH + " 字以内");
        }

        CareMessage message = new CareMessage();
        message.setElderId(elderId);
        message.setOrderId(orderId);
        message.setCommunity(community);
        message.setSenderRole(role);
        message.setSenderId(senderId);
        message.setSenderName(senderName);
        message.setContent(text);
        // 自己发的不算自己未读：社区发的社区侧已读，家属发的家属侧已读
        message.setReadFamily("family".equals(role) ? 1 : 0);
        message.setReadCommunity("community".equals(role) ? 1 : 0);
        message.setCreatedAt(LocalDateTime.now());
        save(message);
        return message;
    }

    @Override
    public List<CareMessage> thread(Long elderId, int limit) {
        if (elderId == null) {
            return List.of();
        }
        int size = limit <= 0 ? DEFAULT_THREAD_LIMIT : Math.min(limit, 300);
        // 取最近 N 条要倒序查，展示再翻回正序
        List<CareMessage> descending = list(Wrappers.<CareMessage>lambdaQuery()
                .eq(CareMessage::getElderId, elderId)
                .orderByDesc(CareMessage::getCreatedAt)
                .orderByDesc(CareMessage::getId)
                .last("limit " + size));
        List<CareMessage> ascending = new ArrayList<>(descending);
        ascending.sort((a, b) -> {
            int byTime = a.getCreatedAt().compareTo(b.getCreatedAt());
            return byTime != 0 ? byTime : a.getId().compareTo(b.getId());
        });
        return ascending;
    }

    @Override
    public long unreadForFamily(Long elderId) {
        return elderId == null ? 0 : count(Wrappers.<CareMessage>lambdaQuery()
                .eq(CareMessage::getElderId, elderId)
                .eq(CareMessage::getReadFamily, 0)
                .ne(CareMessage::getSenderRole, "family"));
    }

    @Override
    public long unreadForCommunity(Long elderId) {
        return elderId == null ? 0 : count(Wrappers.<CareMessage>lambdaQuery()
                .eq(CareMessage::getElderId, elderId)
                .eq(CareMessage::getReadCommunity, 0)
                .ne(CareMessage::getSenderRole, "community"));
    }

    @Override
    public int markReadByFamily(Long elderId) {
        if (elderId == null) {
            return 0;
        }
        // 更新条数要用 mapper.update 的返回值；IService.update 只给布尔，数不出几条
        return getBaseMapper().update(new CareMessage(), Wrappers.<CareMessage>lambdaUpdate()
                .set(CareMessage::getReadFamily, 1)
                .eq(CareMessage::getElderId, elderId)
                .eq(CareMessage::getReadFamily, 0)
                .ne(CareMessage::getSenderRole, "family"));
    }

    @Override
    public int markReadByCommunity(Long elderId) {
        if (elderId == null) {
            return 0;
        }
        return getBaseMapper().update(new CareMessage(), Wrappers.<CareMessage>lambdaUpdate()
                .set(CareMessage::getReadCommunity, 1)
                .eq(CareMessage::getElderId, elderId)
                .eq(CareMessage::getReadCommunity, 0)
                .ne(CareMessage::getSenderRole, "community"));
    }

    @Override
    public Map<String, Object> summary(Long elderId) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (elderId == null) {
            data.put("unreadFamily", 0L);
            data.put("unreadCommunity", 0L);
            return data;
        }
        List<CareMessage> last = list(Wrappers.<CareMessage>lambdaQuery()
                .eq(CareMessage::getElderId, elderId)
                .orderByDesc(CareMessage::getCreatedAt)
                .orderByDesc(CareMessage::getId)
                .last("limit 1"));
        CareMessage latest = last.isEmpty() ? null : last.get(0);
        data.put("unreadFamily", unreadForFamily(elderId));
        data.put("unreadCommunity", unreadForCommunity(elderId));
        if (latest != null) {
            data.put("lastContent", latest.getContent());
            data.put("lastSenderRole", latest.getSenderRole());
            data.put("lastSenderName", latest.getSenderName());
            data.put("lastTime", latest.getCreatedAt());
        }
        return data;
    }
}
