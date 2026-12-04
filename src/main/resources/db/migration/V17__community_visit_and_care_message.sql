-- 社区端「现场移动化」与「家属沟通会话」。
-- 两张表都按最小必要原则建：只存照护闭环需要的事实，不放完整病历与聊天全量备份。

-- 上门存证：网格员到老人家里处置后，拍一张照片 / 写一段说明 / 带上当时的定位，
-- 作为工单完成情况的证据。照片只存服务器本地路径，不对静态资源开放——
-- 读取必须走带鉴权的接口，避免知道路径就能看到老人居家照片。
CREATE TABLE IF NOT EXISTS community_visit_evidence (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL COMMENT '关联工单 community_work_order.id',
    elder_id BIGINT NULL COMMENT '关联老人，便于按老人追溯',
    community VARCHAR(64) NULL COMMENT '所属社区，便于按社区统计上门留痕率',
    staff_id BIGINT NOT NULL COMMENT '上传人 community_user.id',
    staff_name VARCHAR(64) NULL COMMENT '上传人姓名快照',
    kind VARCHAR(16) NOT NULL DEFAULT 'photo' COMMENT 'photo 照片 / note 文字说明',
    file_path VARCHAR(512) NULL COMMENT '照片本地绝对路径，仅 note 时为空',
    note VARCHAR(500) NULL COMMENT '说明或补充记录',
    latitude DECIMAL(10, 6) NULL COMMENT '上门时定位纬度，浏览器上报',
    longitude DECIMAL(10, 6) NULL COMMENT '上门时定位经度',
    address VARCHAR(255) NULL COMMENT '定位反查地址或人工填写地址',
    created_at DATETIME NOT NULL COMMENT '上传时间',
    KEY idx_visit_order (order_id, created_at),
    KEY idx_visit_elder (elder_id, created_at),
    KEY idx_visit_community (community, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '社区上门现场存证';

-- 家属沟通会话：社区人员与家属围绕某位老人的双向留言。
-- 与 elder_family_message 的区别：那张表是家属单向下发、老人端朗读；
-- 这张表是家属与社区人员之间的双向会话，双方都能看到对方说过什么。
-- read_family / read_community 分开记，各自数各自的未读，不共用一列。
CREATE TABLE IF NOT EXISTS care_message (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    elder_id BIGINT NOT NULL COMMENT '会话围绕哪位老人',
    order_id BIGINT NULL COMMENT '关联工单，可为空（日常沟通）',
    community VARCHAR(64) NULL COMMENT '老人所属社区，便于按社区拉取',
    sender_role VARCHAR(16) NOT NULL COMMENT 'family / community / system',
    sender_id BIGINT NULL COMMENT '发送人ID，system 时为空',
    sender_name VARCHAR(64) NULL COMMENT '发送人姓名快照',
    content VARCHAR(1000) NOT NULL COMMENT '消息正文',
    read_family TINYINT NOT NULL DEFAULT 0 COMMENT '家属是否已读',
    read_community TINYINT NOT NULL DEFAULT 0 COMMENT '社区是否已读',
    created_at DATETIME NOT NULL,
    KEY idx_msg_elder (elder_id, created_at),
    KEY idx_msg_order (order_id, created_at),
    KEY idx_msg_family_unread (elder_id, read_family)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '家属与社区双向沟通会话';
