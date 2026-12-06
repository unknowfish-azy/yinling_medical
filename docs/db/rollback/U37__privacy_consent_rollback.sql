-- U37 回滚：用户隐私协议同意记录
-- 回滚会删除同意时间与版本，属于合规数据丢失操作；
-- 执行前必须导出 family_user 中 privacy_consent_at / privacy_version 两列。

ALTER TABLE family_user
    DROP COLUMN privacy_version,
    DROP COLUMN privacy_consent_at;