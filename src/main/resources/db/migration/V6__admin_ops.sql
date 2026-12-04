-- 账号活跃度与管理员运维能力：最后登录时间
ALTER TABLE `community_user`
  ADD COLUMN `last_login_at` datetime DEFAULT NULL COMMENT '最后登录时间' AFTER `status`;

ALTER TABLE `admin_user`
  ADD COLUMN `last_login_at` datetime DEFAULT NULL COMMENT '最后登录时间' AFTER `status`;
