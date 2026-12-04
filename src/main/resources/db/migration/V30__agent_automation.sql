-- 智能体自动化规则：把「每周一提醒我买药」这类重复人工操作变成可执行的定时/条件任务
CREATE TABLE IF NOT EXISTS agent_automation (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL COMMENT '规则创建人（家属账号）',
  elder_id BIGINT NOT NULL COMMENT '作用老人',
  name VARCHAR(64) NOT NULL COMMENT '规则名称',
  trigger_type VARCHAR(16) NOT NULL COMMENT 'daily 每天 / weekly 每周 / missed 连续漏服',
  day_of_week TINYINT NULL COMMENT 'weekly 时生效：1=周一 … 7=周日',
  time_of_day VARCHAR(8) NULL COMMENT '触发时间 HH:mm',
  condition_days INT NULL COMMENT 'missed 时的连续漏服天数',
  action_tool VARCHAR(64) NOT NULL COMMENT '执行动作：task.create / reminder.send / family.notify',
  action_params TEXT NULL COMMENT '动作参数 JSON',
  enabled TINYINT NOT NULL DEFAULT 1,
  last_run_at DATETIME NULL,
  last_result VARCHAR(255) NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id),
  KEY idx_agent_automation_user (user_id),
  KEY idx_agent_automation_enabled (enabled),
  KEY idx_agent_automation_elder (elder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体自动化规则';
