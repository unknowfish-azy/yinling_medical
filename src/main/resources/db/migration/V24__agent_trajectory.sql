-- 智能体轨迹留档：让大模型通道也能离线复盘。
-- 此前只有用户赞踩与差评样本，模型换了、提示词改过都没有可比对的历史数据：
-- 改完提示词，指标是升是降无从判断，只能等线上反馈。
-- 这张表把「问了什么、走了哪个通道、该查的工具查了没有、答复有没有通过事实校验」记下来，
-- 与 evaluation/agent-golden-set.json 的期望一对照，就能算出模型通道的工具选择准确率。
CREATE TABLE IF NOT EXISTS agent_trajectory (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    elder_id       BIGINT       NULL COMMENT '关注的老人',
    user_id        BIGINT       NULL COMMENT '提问账号',
    session_id     VARCHAR(64)  NULL COMMENT '会话ID',
    question       VARCHAR(500) NOT NULL COMMENT '用户原问题，已截断到 500 字',
    role           VARCHAR(32)  NULL COMMENT '角色键：safety/adherence/communicate/brief/elder',
    channel        VARCHAR(64)  NULL COMMENT '应答通道，如「MaaS · Function Calling」',
    planned_tools  VARCHAR(500) NULL COMMENT '本地规划出的应查工具，逗号分隔',
    executed_tools VARCHAR(500) NULL COMMENT '实际执行成功的工具，逗号分隔',
    failed_tools   VARCHAR(300) NULL COMMENT '执行失败的工具，逗号分隔',
    grounded       TINYINT      NOT NULL DEFAULT 1 COMMENT '数字事实校验是否通过：1 通过 0 未通过',
    misattributed  VARCHAR(300) NULL COMMENT '挂错指标的数字，形如 65->依从率',
    reply_text     VARCHAR(1200) NULL COMMENT '答复原文，供人工复核与小样本抽查',
    reply_length   INT          NOT NULL DEFAULT 0 COMMENT '答复字数',
    latency_ms     INT          NOT NULL DEFAULT 0 COMMENT '端到端耗时',
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_agent_traj_created (created_at),
    KEY idx_agent_traj_role (role)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体问答轨迹，供离线回归与质量复盘';
