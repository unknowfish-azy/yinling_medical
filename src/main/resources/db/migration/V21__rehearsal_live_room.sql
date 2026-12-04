-- 真人对话演练：照护者发起房间、用 6 位口令邀请另一位真人扮演老人，实时对话后统一评分。

CREATE TABLE IF NOT EXISTS rehearsal_room (
    id BIGINT NOT NULL AUTO_INCREMENT,
    code VARCHAR(8) NOT NULL COMMENT '6 位加入口令',
    scene_id VARCHAR(32) NOT NULL COMMENT '演练场景',
    owner_user_id BIGINT NOT NULL COMMENT '发起人（照护者）',
    partner_user_id BIGINT NULL COMMENT '受邀真人（扮演老人）',
    status VARCHAR(16) NOT NULL DEFAULT 'WAITING' COMMENT 'WAITING/CHATTING/FINISHED/EXPIRED',
    result_json TEXT NULL COMMENT '结束后的评分结果',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME NULL,
    finished_at DATETIME NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_rehearsal_code (code),
    KEY idx_rehearsal_owner (owner_user_id, created_at),
    KEY idx_rehearsal_partner (partner_user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '真人对话演练房间';

CREATE TABLE IF NOT EXISTS rehearsal_message (
    id BIGINT NOT NULL AUTO_INCREMENT,
    room_id BIGINT NOT NULL,
    sender_user_id BIGINT NOT NULL,
    role VARCHAR(16) NOT NULL COMMENT 'owner-照护者，partner-扮演老人的真人',
    content VARCHAR(500) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_rehearsal_msg_room (room_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '真人对话演练消息';
