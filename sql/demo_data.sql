-- =============================================================
-- 银铃药守 —— 演示数据脚本
-- 作用：为「王秀兰 / 李建国」生成近 14 天的用药记录与历史呼救事件，
--      避免现场演示时看板、风险雷达、趋势图全部为 0。
--
-- 使用方式（Windows PowerShell / CMD）：
--   mysql -uroot ylysh_db < d:\Medical\sql\demo_data.sql
-- 或在 Navicat / DataGrip 中直接执行本文件。
--
-- 说明：
--   1. 脚本可重复执行，会先删除上次生成的演示数据（以 device_sn='DEMO-SEED'
--      和 second_contact='社区网格员 张敏（演示数据）' 作为标记），不会影响真实业务数据。
--   2. 演示记录的状态分布经过设计：以 3-已确认 为主，穿插 5-需关注、
--      6-疑似漏服、7-严重漏服，让 AI 风险雷达与 7 日趋势有真实波动。
--   3. 历史呼救均为「已处理」，不会触发实时告警；现场演示实时呼救请在
--      老人端点击 SOS，或执行：
--      curl -X POST http://localhost:8080/api/emergency/sos ^
--           -H "Content-Type: application/json" ^
--           -d "{\"elderlyName\":\"王秀兰\",\"eventType\":\"SOS\"}"
-- =============================================================

USE `ylysh_db`;

-- -------------------------------------------------------------
-- 0. 清理上一次生成的演示数据
-- -------------------------------------------------------------
DELETE FROM `voice_report` WHERE `device_sn` = 'DEMO-SEED';
DELETE FROM `emergency_event` WHERE `second_contact` LIKE '%演示数据%';

-- -------------------------------------------------------------
-- 1. 定位演示老人与已有用药计划
-- -------------------------------------------------------------
SET @elder1 = (SELECT `id` FROM `elder` WHERE `name` = '王秀兰' LIMIT 1);
SET @elder2 = (SELECT `id` FROM `elder` WHERE `name` = '李建国' LIMIT 1);

SET @p_asprin = (SELECT `id` FROM `medication_plan`
                 WHERE `elder_id` = @elder1 AND `medicine_name` LIKE '阿司匹林%' LIMIT 1);
SET @p_metformin = (SELECT `id` FROM `medication_plan`
                    WHERE `elder_id` = @elder1 AND `medicine_name` LIKE '二甲双胍%' LIMIT 1);
SET @p_valsartan = (SELECT `id` FROM `medication_plan`
                    WHERE `elder_id` = @elder2 AND `medicine_name` LIKE '缬沙坦%' LIMIT 1);
SET @p_calcium = (SELECT `id` FROM `medication_plan`
                  WHERE `elder_id` = @elder2 AND `medicine_name` LIKE '碳酸钙%' LIMIT 1);

-- -------------------------------------------------------------
-- 2. 王秀兰：近 14 天用药记录（依从率约 78%，含漏服与不适表达）
--    每天 2 个服药时段（08:12 / 18:12），今天只生成 1 条已确认记录
-- -------------------------------------------------------------
INSERT INTO `voice_report`
(`elder_id`, `plan_id`, `device_sn`, `audio_path`, `asr_text`,
 `moderation_result`, `moderation_label`, `photo_path`, `evidence_type`,
 `status`, `created_at`)
SELECT @elder1,
       IF(s.n = 0, @p_asprin, @p_metformin),
       'DEMO-SEED',
       'demo://seed/voice.mp3',
       CASE
           WHEN d.n = 0 THEN '【演示】我吃过药了'
           WHEN (d.n * 2 + s.n) % 9 = 0 THEN '【演示】今天有点头晕，不太想吃药'
           WHEN (d.n * 2 + s.n) % 13 = 0 THEN '【演示】还没吃药'
           WHEN d.n = 7 AND s.n = 1 THEN '【演示】忘记吃药了'
           ELSE '【演示】我吃过药了'
       END,
       CASE
           WHEN (d.n * 2 + s.n) % 9 = 0 THEN 1
           WHEN (d.n * 2 + s.n) % 13 = 0 OR (d.n = 7 AND s.n = 1) THEN 1
           ELSE 0
       END,
       CASE
           WHEN (d.n * 2 + s.n) % 9 = 0 THEN 'negative_word'
           WHEN (d.n * 2 + s.n) % 13 = 0 OR (d.n = 7 AND s.n = 1) THEN 'missed'
           ELSE 'normal'
       END,
       CASE WHEN (d.n * 2 + s.n) % 9 = 0 OR (d.n * 2 + s.n) % 13 = 0 OR (d.n = 7 AND s.n = 1)
            THEN NULL ELSE 'demo://seed/photo.jpg' END,
       CASE WHEN (d.n * 2 + s.n) % 9 = 0 OR (d.n * 2 + s.n) % 13 = 0 OR (d.n = 7 AND s.n = 1)
            THEN 'voice' ELSE 'both' END,
       CASE
           WHEN d.n = 0 THEN 3
           WHEN (d.n * 2 + s.n) % 9 = 0 THEN 5
           WHEN (d.n * 2 + s.n) % 13 = 0 THEN 6
           WHEN d.n = 7 AND s.n = 1 THEN 7
           ELSE 3
       END,
       CASE
           WHEN d.n = 0 THEN DATE_SUB(NOW(), INTERVAL 20 MINUTE)
           ELSE TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL d.n DAY),
                          IF(s.n = 0, '08:12:00', '18:12:00'))
       END
FROM (SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
      UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
      UNION ALL SELECT 8 UNION ALL SELECT 9 UNION ALL SELECT 10 UNION ALL SELECT 11
      UNION ALL SELECT 12 UNION ALL SELECT 13) d
CROSS JOIN (SELECT 0 AS n UNION ALL SELECT 1) s
WHERE d.n > 0 OR s.n = 0;

-- -------------------------------------------------------------
-- 3. 李建国：近 14 天用药记录（依从率约 89%，整体更稳定）
-- -------------------------------------------------------------
INSERT INTO `voice_report`
(`elder_id`, `plan_id`, `device_sn`, `audio_path`, `asr_text`,
 `moderation_result`, `moderation_label`, `photo_path`, `evidence_type`,
 `status`, `created_at`)
SELECT @elder2,
       IF(s.n = 0, @p_valsartan, @p_calcium),
       'DEMO-SEED',
       'demo://seed/voice.mp3',
       CASE
           WHEN d.n = 0 THEN '【演示】我吃过药了'
           WHEN (d.n * 2 + s.n) % 12 = 0 THEN '【演示】胃不太舒服，晚点再吃'
           WHEN (d.n * 2 + s.n) % 19 = 0 THEN '【演示】还没吃药'
           ELSE '【演示】我吃过药了'
       END,
       CASE
           WHEN (d.n * 2 + s.n) % 12 = 0 THEN 1
           WHEN (d.n * 2 + s.n) % 19 = 0 THEN 1
           ELSE 0
       END,
       CASE
           WHEN (d.n * 2 + s.n) % 12 = 0 THEN 'negative_word'
           WHEN (d.n * 2 + s.n) % 19 = 0 THEN 'missed'
           ELSE 'normal'
       END,
       CASE WHEN (d.n * 2 + s.n) % 12 = 0 OR (d.n * 2 + s.n) % 19 = 0
            THEN NULL ELSE 'demo://seed/photo.jpg' END,
       CASE WHEN (d.n * 2 + s.n) % 12 = 0 OR (d.n * 2 + s.n) % 19 = 0
            THEN 'voice' ELSE 'both' END,
       CASE
           WHEN d.n = 0 THEN 3
           WHEN (d.n * 2 + s.n) % 12 = 0 THEN 5
           WHEN (d.n * 2 + s.n) % 19 = 0 THEN 6
           ELSE 3
       END,
       CASE
           WHEN d.n = 0 THEN DATE_SUB(NOW(), INTERVAL 15 MINUTE)
           ELSE TIMESTAMP(DATE_SUB(CURDATE(), INTERVAL d.n DAY),
                          IF(s.n = 0, '09:12:00', '20:12:00'))
       END
FROM (SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
      UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
      UNION ALL SELECT 8 UNION ALL SELECT 9 UNION ALL SELECT 10 UNION ALL SELECT 11
      UNION ALL SELECT 12 UNION ALL SELECT 13) d
CROSS JOIN (SELECT 0 AS n UNION ALL SELECT 1) s
WHERE d.n > 0 OR s.n = 0;

-- -------------------------------------------------------------
-- 4. 历史呼救事件（均已处理，用于展示升级链路与响应时长）
-- -------------------------------------------------------------
INSERT INTO `emergency_event`
(`elderly_name`, `event_type`, `status`, `notify_level`, `ack_time`,
 `escalate_time`, `second_contact`, `create_time`, `handle_time`)
VALUES
('王秀兰', 'SOS', 1, 1, DATE_SUB(NOW(), INTERVAL 9 DAY) + INTERVAL 1 MINUTE,
 NULL, '社区网格员 张敏（演示数据）', DATE_SUB(NOW(), INTERVAL 9 DAY),
 DATE_SUB(NOW(), INTERVAL 9 DAY) + INTERVAL 4 MINUTE),
('李建国', 'SOS', 1, 1, DATE_SUB(NOW(), INTERVAL 7 DAY) + INTERVAL 2 MINUTE,
 NULL, '社区网格员 张敏（演示数据）', DATE_SUB(NOW(), INTERVAL 7 DAY),
 DATE_SUB(NOW(), INTERVAL 7 DAY) + INTERVAL 6 MINUTE),
('王秀兰', 'SOS', 1, 2, DATE_SUB(NOW(), INTERVAL 5 DAY) + INTERVAL 4 MINUTE,
 DATE_SUB(NOW(), INTERVAL 5 DAY) + INTERVAL 3 MINUTE, '社区网格员 张敏（演示数据）',
 DATE_SUB(NOW(), INTERVAL 5 DAY),
 DATE_SUB(NOW(), INTERVAL 5 DAY) + INTERVAL 8 MINUTE),
('张桂芳', 'SOS', 1, 1, DATE_SUB(NOW(), INTERVAL 4 DAY) + INTERVAL 1 MINUTE,
 NULL, '社区网格员 张敏（演示数据）', DATE_SUB(NOW(), INTERVAL 4 DAY),
 DATE_SUB(NOW(), INTERVAL 4 DAY) + INTERVAL 3 MINUTE),
('李建国', 'SOS', 1, 1, DATE_SUB(NOW(), INTERVAL 2 DAY) + INTERVAL 2 MINUTE,
 NULL, '社区网格员 张敏（演示数据）', DATE_SUB(NOW(), INTERVAL 2 DAY),
 DATE_SUB(NOW(), INTERVAL 2 DAY) + INTERVAL 5 MINUTE),
('王秀兰', 'SOS', 1, 1, DATE_SUB(NOW(), INTERVAL 1 DAY) + INTERVAL 1 MINUTE,
 NULL, '社区网格员 张敏（演示数据）', DATE_SUB(NOW(), INTERVAL 1 DAY),
 DATE_SUB(NOW(), INTERVAL 1 DAY) + INTERVAL 2 MINUTE);

-- -------------------------------------------------------------
-- 5. 执行结果校验
-- -------------------------------------------------------------
SELECT '演示用药记录' AS item, COUNT(*) AS total,
       SUM(status = 3) AS confirmed,
       SUM(status = 5) AS alert,
       SUM(status = 6) AS suspected,
       SUM(status = 7) AS severe
FROM `voice_report`
WHERE `device_sn` = 'DEMO-SEED';

SELECT '演示呼救事件' AS item, COUNT(*) AS total FROM `emergency_event`
WHERE `second_contact` = '社区网格员 张敏（演示数据）';
