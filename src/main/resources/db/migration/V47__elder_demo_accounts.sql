-- 老人端三个固定演示账号：无需注册、不过期、支持一键直登。
-- 密码均为 123456（bcrypt），与现有老人端演示账号一致。
-- 使用 NOT EXISTS 保证重复执行/多环境初始化时幂等。
INSERT INTO elder (name, age, community, username, password, bind_code, deleted)
SELECT '王秀兰', 78, '朝阳社区', 'elder4', '$2a$10$p7jlQM6UTrlZR5Xgeq7RY.9dP5SbJIX1BYWtQG1gu8yxR0HtXYSCS', '400001', 0
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM elder WHERE username = 'elder4');

INSERT INTO elder (name, age, community, username, password, bind_code, deleted)
SELECT '李建国', 81, '朝阳社区', 'elder5', '$2a$10$p7jlQM6UTrlZR5Xgeq7RY.9dP5SbJIX1BYWtQG1gu8yxR0HtXYSCS', '400002', 0
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM elder WHERE username = 'elder5');

INSERT INTO elder (name, age, community, username, password, bind_code, deleted)
SELECT '张桂芳', 76, '朝阳社区', 'elder6', '$2a$10$p7jlQM6UTrlZR5Xgeq7RY.9dP5SbJIX1BYWtQG1gu8yxR0HtXYSCS', '400003', 0
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM elder WHERE username = 'elder6');