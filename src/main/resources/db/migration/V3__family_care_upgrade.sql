-- 家属端升级：绑定授权与成员角色、通知回执、家庭协作、老人报平安
-- 说明：所有变更均为增量，兼容已有演示数据；Flyway 只执行一次。

-- 1. 绑定关系：角色、状态、联系人优先级、值班标记、解绑冷静期
ALTER TABLE family_elder
    ADD COLUMN role VARCHAR(16) NOT NULL DEFAULT 'member' COMMENT '成员角色：primary-主联系人，member-普通成员，viewer-只读成员',
    ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'active' COMMENT '状态：active-生效，pending-待主联系人确认，unbinding-解绑冷静期',
    ADD COLUMN priority INT NOT NULL DEFAULT 2 COMMENT '紧急联系人优先级，1 为第一联系人',
    ADD COLUMN on_duty TINYINT NOT NULL DEFAULT 0 COMMENT '是否当前值班：0-否，1-是',
    ADD COLUMN invited_by BIGINT NULL COMMENT '发起邀请的家属ID',
    ADD COLUMN confirmed_at DATETIME NULL COMMENT '主联系人确认时间',
    ADD COLUMN unbind_effective_at DATETIME NULL COMMENT '解绑冷静期结束时间',
    ADD COLUMN updated_at DATETIME NULL COMMENT '最近更新时间';

-- 历史数据：每位老人最早绑定的家属升级为主联系人，其余保持普通成员
UPDATE family_elder fe
    JOIN (SELECT elder_id, MIN(id) AS keep_id FROM family_elder GROUP BY elder_id) first_row
    ON fe.id = first_row.keep_id
SET fe.role = 'primary',
    fe.priority = 1,
    fe.confirmed_at = COALESCE(fe.confirmed_at, fe.created_at);

-- 2. 老人绑定码：家属必须凭码申请，避免全量老人名单泄露
ALTER TABLE elder
    ADD COLUMN bind_code VARCHAR(8) NULL COMMENT '家属绑定码，由老人或社区出示';
UPDATE elder
SET bind_code = LPAD(FLOOR(100000 + RAND() * 900000), 6, '0')
WHERE bind_code IS NULL OR bind_code = '';
CREATE INDEX idx_elder_bind_code ON elder (bind_code);

-- 3. 通知日志：关联老人、级别、家属回执与失败重试
ALTER TABLE notify_log
    ADD COLUMN elder_id BIGINT NULL COMMENT '关联老人ID，用于家属视角过滤',
    ADD COLUMN severity VARCHAR(16) NULL COMMENT '通知级别：info/warning/critical',
    ADD COLUMN ack_at DATETIME NULL COMMENT '家属确认时间',
    ADD COLUMN ack_by VARCHAR(50) NULL COMMENT '确认人家属称呼',
    ADD COLUMN retry_count INT NOT NULL DEFAULT 0 COMMENT '已重试次数',
    ADD COLUMN next_retry_at DATETIME NULL COMMENT '下次重试/聚合发送时间';
CREATE INDEX idx_notify_pending ON notify_log (status, next_retry_at);

-- 4. 家庭协作交班备注
CREATE TABLE IF NOT EXISTS family_care_note (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '老人ID',
    user_id BIGINT NOT NULL COMMENT '记录人家属ID',
    note_type VARCHAR(20) NOT NULL DEFAULT 'handover' COMMENT '类型：handover-交班备注，note-普通备注',
    content VARCHAR(300) NOT NULL COMMENT '内容',
    created_at DATETIME NOT NULL COMMENT '记录时间',
    KEY idx_care_elder_time (elder_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '家庭照护交班备注';

-- 5. 老人主动报平安
CREATE TABLE IF NOT EXISTS elder_checkin (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '老人ID',
    mood VARCHAR(16) NOT NULL DEFAULT 'good' COMMENT '状态：good-很好，normal-一般，unwell-不舒服',
    note VARCHAR(200) NULL COMMENT '补充说明',
    source VARCHAR(16) NOT NULL DEFAULT 'elder' COMMENT '来源：elder-老人端，device-设备',
    created_at DATETIME NOT NULL COMMENT '打卡时间',
    KEY idx_checkin_elder_time (elder_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '老人报平安打卡';

-- 6. 浏览器推送订阅（PWA 预留，未配置 VAPID 时仅做本地系统通知）
CREATE TABLE IF NOT EXISTS push_subscription (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL COMMENT '家属ID',
    endpoint VARCHAR(500) NOT NULL COMMENT '推送端点',
    p256dh VARCHAR(200) NULL COMMENT '公钥',
    auth VARCHAR(100) NULL COMMENT '认证密钥',
    created_at DATETIME NOT NULL COMMENT '订阅时间',
    UNIQUE KEY uk_push_endpoint (endpoint(191))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '家属端浏览器推送订阅';
