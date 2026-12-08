package com.example.ylysh.service.feishu;

import java.time.LocalDateTime;

/**
 * 验收飞书通知消息内容。
 * <p>
 * 保留验收所需全部核心字段：待验收项名称、提交人、提交时间、验收入口链接、附件说明，
 * 并附带状态与截止时间，便于负责人直接判断。
 *
 * @param itemName    待验收项名称
 * @param submitter   提交人
 * @param submitTime  提交时间
 * @param entryUrl    验收入口链接
 * @param attachments 附件说明
 * @param status      当前验收状态
 * @param eventType   事件类型：CREATED / STATUS_CHANGED / OVERDUE
 * @param dueAt       截止验收时间，可为空
 */
public record FeishuAcceptanceMessage(
        String itemName,
        String submitter,
        LocalDateTime submitTime,
        String entryUrl,
        String attachments,
        String status,
        String eventType,
        LocalDateTime dueAt) {
}
