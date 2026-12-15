-- =============================================================================
-- V56 统一身份认证：账号表新增令牌版本号 token_version
--
-- 版本标识 : V56__auth_token_version.sql
-- 生成时间 : 2026-12-15 +08:00
-- 目标库   : MySQL 8.0+（InnoDB / utf8mb4）
-- 依据     : docs/architecture/unified-auth-token-design-V1.0.md §4.3 / §4.7 / §16.4
--
-- 用途 :
--   1) 令牌签发时写入 ver 声明；
--   2) 改密 / 账号停用 / 强制下线时 token_version + 1，使该主体已签发的全部令牌立即失效；
--   3) 校验侧只读进程内缓存（TTL 60s），不为每个请求增加数据库访问。
--
-- 兼容性 :
--   1) 仅新增列，默认值 0，存量账号与旧令牌（无 ver 声明，按 0 处理）继续可用；
--   2) 应用侧是否校验该列由 app.token.verify-version 控制，默认关闭。
--
-- 回滚 : 各表 DROP COLUMN token_version 即可（该列不承载业务数据，删除无数据损失）
-- =============================================================================

SET NAMES utf8mb4;

ALTER TABLE `family_user`
    ADD COLUMN `token_version` INT NOT NULL DEFAULT 0 COMMENT '令牌版本号，改密/停用/强制下线时递增';

ALTER TABLE `elder`
    ADD COLUMN `token_version` INT NOT NULL DEFAULT 0 COMMENT '令牌版本号，改密/停用/强制下线时递增';

ALTER TABLE `community_user`
    ADD COLUMN `token_version` INT NOT NULL DEFAULT 0 COMMENT '令牌版本号，改密/停用/强制下线时递增';

ALTER TABLE `admin_user`
    ADD COLUMN `token_version` INT NOT NULL DEFAULT 0 COMMENT '令牌版本号，改密/停用/强制下线时递增';
