package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.AuditLog;

public interface AuditLogService extends IService<AuditLog> {

    /**
     * 记录当前登录人的敏感操作。
     *
     * @param action     操作动作，如 record.photo.view
     * @param targetType 对象类型，如 voice_record
     * @param targetId   对象ID
     * @param detail     操作详情
     */
    default void record(String action, String targetType, Object targetId, String detail) {
        record(action, targetType, targetId, detail, null);
    }

    /**
     * 记录当前登录人的敏感操作，并关联到具体老人，便于家属端行级数据隔离。
     *
     * @param elderId 关联老人ID，与老人无关的操作传 null
     */
    void record(String action, String targetType, Object targetId, String detail, Long elderId);

    /**
     * 以指定身份写入审计，用于登录等尚未建立会话的操作。
     */
    void recordAs(String role, Long userId, String username, String action,
                  String targetType, Object targetId, String detail);
}
