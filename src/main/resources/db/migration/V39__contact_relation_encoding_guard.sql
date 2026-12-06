-- 联系人关系编码修复
-- 历史数据在编译、录入或脚本导入环节丢失 UTF-8 时会被写成 ??、？？ 或 Unicode 替换符，
-- 读取链路再正确也只能原样展示，因此先修复数据库中的存量脏值。

UPDATE family_elder
SET relation = '家属',
    updated_at = NOW()
WHERE relation IS NULL
   OR TRIM(relation) = ''
   OR relation REGEXP '^[?？]+$'
   OR HEX(relation) LIKE '%EFBFBD%';

-- 家属昵称出现同类脏值时回退到登录名，避免卡片和拨号弹窗显示 ??
UPDATE family_user
SET nickname = username,
    updated_at = NOW()
WHERE nickname IS NOT NULL
  AND (TRIM(nickname) = ''
       OR nickname REGEXP '^[?？]+$'
       OR HEX(nickname) LIKE '%EFBFBD%');

-- 说明：MySQL 8.0.16 之前的 CHECK 约束会被静默忽略，触发器又需要额外的 TRIGGER 权限，
-- 为兼容现有最小权限部署，后续写入校验统一放在应用层 TextEncodingUtils 完成；
-- 本迁移只修复历史脏数据，不新增数据库对象。