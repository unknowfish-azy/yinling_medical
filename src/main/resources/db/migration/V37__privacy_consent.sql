-- 用户隐私协议同意记录
-- 设计原则：
--   1. 只在用户显式点击"同意"后写入，注册/登录本身不视为同意；
--   2. 记录同意时间与协议版本，便于后续合规审计；
--   3. 未同意用户由前端登录门禁阻断，不进入主界面。
-- 回滚脚本：docs/db/rollback/U37__privacy_consent_rollback.sql

ALTER TABLE family_user
    ADD COLUMN privacy_consent_at DATETIME NULL COMMENT '隐私协议同意时间，NULL 表示未同意' AFTER phone,
    ADD COLUMN privacy_version VARCHAR(20) NULL COMMENT '已同意的隐私协议版本' AFTER privacy_consent_at;