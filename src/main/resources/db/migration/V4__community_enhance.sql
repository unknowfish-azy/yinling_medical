-- 社区端能力补齐：工单处理时间线、升级上报、家属回访确认、站内消息中心、原子单号序列
-- 说明：全部为增量变更，兼容已有演示数据；Flyway 只会执行一次。

-- 1. 工单扩展字段
ALTER TABLE community_work_order
    ADD COLUMN escalate_level VARCHAR(16) NOT NULL DEFAULT 'normal' COMMENT '升级级别：normal-常规，street-上报街道，emergency-联动急救',
    ADD COLUMN escalate_reason VARCHAR(200) NULL COMMENT '升级原因',
    ADD COLUMN escalate_time DATETIME NULL COMMENT '升级时间',
    ADD COLUMN escalate_by BIGINT NULL COMMENT '升级操作人ID',
    ADD COLUMN visit_required TINYINT NOT NULL DEFAULT 0 COMMENT '是否需要上门：0-否，1-是',
    ADD COLUMN confirm_status TINYINT NOT NULL DEFAULT 0 COMMENT '家属回访确认：0-待确认，1-已确认，2-有异议',
    ADD COLUMN confirm_remark VARCHAR(200) NULL COMMENT '家属确认备注',
    ADD COLUMN confirm_time DATETIME NULL COMMENT '家属确认时间',
    ADD COLUMN confirm_by BIGINT NULL COMMENT '确认人家属ID';

CREATE INDEX idx_order_status_deadline ON community_work_order (status, deadline);
CREATE INDEX idx_order_elder_create ON community_work_order (elder_id, create_time);

-- 2. 工单处理时间线：谁在什么时间做了什么，形成完整处置链路
CREATE TABLE IF NOT EXISTS community_work_order_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL COMMENT '工单ID',
    action VARCHAR(32) NOT NULL COMMENT '动作：created/accepted/transferred/finished/escalated/confirmed/overdue/reopened',
    action_label VARCHAR(50) NULL COMMENT '动作中文名',
    operator_id BIGINT NULL COMMENT '操作人ID',
    operator_name VARCHAR(50) NULL COMMENT '操作人姓名',
    operator_role VARCHAR(16) NULL COMMENT '操作人角色：grid/doctor/family/system',
    remark VARCHAR(500) NULL COMMENT '备注',
    created_at DATETIME NOT NULL COMMENT '发生时间',
    KEY idx_order_event (order_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '社区工单处理时间线';

-- 3. 社区站内消息中心：SSE 之外的持久化待办，刷新/离线后仍可查看
CREATE TABLE IF NOT EXISTS community_notification (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL COMMENT '接收人（community_user.id）',
    community VARCHAR(50) NULL COMMENT '所属社区，用于租户隔离校验',
    type VARCHAR(24) NOT NULL DEFAULT 'system' COMMENT '类型：work_order/device/sla/system',
    title VARCHAR(120) NOT NULL COMMENT '标题',
    content VARCHAR(500) NULL COMMENT '内容',
    order_id BIGINT NULL COMMENT '关联工单ID',
    elder_id BIGINT NULL COMMENT '关联老人ID',
    read_flag TINYINT NOT NULL DEFAULT 0 COMMENT '0-未读，1-已读',
    created_at DATETIME NOT NULL COMMENT '创建时间',
    KEY idx_notify_user (user_id, read_flag, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '社区站内消息';

-- 4. 工单号序列：按天原子自增，解决 count+1 并发撞号
CREATE TABLE IF NOT EXISTS community_work_order_seq (
    seq_day VARCHAR(8) NOT NULL COMMENT '日期 yyyyMMdd',
    seq INT NOT NULL COMMENT '当日已用序号',
    updated_at DATETIME NULL COMMENT '更新时间',
    PRIMARY KEY (seq_day)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '社区工单号序列';

-- 5. 演示账号补充社区管理员（仅 dev 环境会由初始化器补齐，这里不做数据写入）
