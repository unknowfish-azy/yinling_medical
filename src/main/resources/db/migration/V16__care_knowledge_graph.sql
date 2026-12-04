-- 用药知识图谱：掌握度与答题流水。
-- 图谱本身不落表——节点与边由 drug 主数据 + 内置相互作用规则实时构建，
-- 避免「药品改了图谱没跟着改」的两份真相。这里只沉淀与人有关系的那部分：
-- 谁在哪个知识节点上掌握到什么程度、每次答题答了什么。
--
-- 为什么要 role 列：家属端 family_user.id 与社区端 community_user.id 是两套自增，
-- 只用 user_id 会把「家属 1 号」和「网格员 1 号」当成同一个人，掌握度就串了。
CREATE TABLE IF NOT EXISTS kg_mastery (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    role VARCHAR(16) NOT NULL COMMENT '账号来源：family / community',
    user_id BIGINT NOT NULL COMMENT '对应端账号 ID',
    node_key VARCHAR(160) NOT NULL COMMENT '知识节点，如 drug:阿司匹林',
    node_label VARCHAR(80) NOT NULL COMMENT '节点显示名，冗余一份便于列表展示',
    score DECIMAL(4, 3) NOT NULL DEFAULT 0 COMMENT '掌握度 0~1，按遗忘曲线随天数衰减',
    attempts INT NOT NULL DEFAULT 0 COMMENT '累计答题次数',
    correct INT NOT NULL DEFAULT 0 COMMENT '累计答对次数',
    last_answer_at DATETIME NULL COMMENT '最近一次答题时间，用于算衰减天数',
    updated_at DATETIME NOT NULL,
    UNIQUE KEY uk_kg_mastery_subject_node (role, user_id, node_key),
    KEY idx_kg_mastery_subject_score (role, user_id, score)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用药知识掌握度（按账号）';

CREATE TABLE IF NOT EXISTS kg_answer_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    role VARCHAR(16) NOT NULL,
    user_id BIGINT NOT NULL,
    question_key VARCHAR(160) NOT NULL COMMENT '题目键，如 TIMING:阿司匹林，可据此重算标准答案',
    node_key VARCHAR(160) NOT NULL COMMENT '关联知识节点',
    dimension VARCHAR(16) NOT NULL COMMENT '维度：TIMING/CATEGORY/SPECIAL/INTERACTION',
    drug_name VARCHAR(80) NOT NULL,
    choice VARCHAR(120) NULL COMMENT '用户所选选项',
    correct_option VARCHAR(120) NULL COMMENT '标准答案，便于复盘错题',
    correct TINYINT NOT NULL COMMENT '1 答对 0 答错',
    created_at DATETIME NOT NULL,
    KEY idx_kg_answer_subject_time (role, user_id, created_at),
    KEY idx_kg_answer_subject_dimension (role, user_id, dimension, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用药知识答题流水（画像与错题复盘用）';
