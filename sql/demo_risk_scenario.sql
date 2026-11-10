-- =============================================================
-- 银铃药守 —— 高风险演示场景（可选）
-- 作用：为「李建国（li 账号绑定）」补一组近 5 天的漏服与待确认记录，
--       让风险预测、个体基线、24 小时预测、一键转工单可以现场演示。
-- 幂等：已存在演示记录时不会重复写入。
-- =============================================================

USE `ylysh_db`;

SET @elder_id = (SELECT id FROM elder WHERE name = '李建国' LIMIT 1);

-- 7 条严重漏服：近 5 天，每天早晚各一次，模拟连续漏服
INSERT INTO `voice_report` (`elder_id`, `plan_id`, `audio_path`, `asr_text`,
                            `status`, `error_msg`, `created_at`, `updated_at`)
SELECT @elder_id, 5, 'DEMO-SEED', '演示数据：连续漏服，未确认服药', 7,
       '超过补服窗口仍未确认，判定为严重漏服',
       DATE_SUB(CURDATE(), INTERVAL d DAY) + INTERVAL 8 HOUR,
       DATE_SUB(CURDATE(), INTERVAL d DAY) + INTERVAL 8 HOUR
FROM (SELECT 1 AS d UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
      UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 4) AS days
WHERE NOT EXISTS (SELECT 1 FROM `voice_report` WHERE `audio_path` = 'DEMO-SEED');

-- 3 条今日待确认：对应李建国 07:30 / 09:00 / 20:00 三次用药
INSERT INTO `voice_report` (`elder_id`, `plan_id`, `audio_path`, `asr_text`,
                            `status`, `created_at`, `updated_at`)
SELECT @elder_id, p.id, 'DEMO-SEED', '演示数据：等待老人确认服药', 0,
       CURDATE() + INTERVAL p.hour HOUR, CURDATE() + INTERVAL p.hour HOUR
FROM (SELECT 5 AS id, 8 AS hour UNION ALL SELECT 6, 9 UNION ALL SELECT 6, 20) AS p
WHERE NOT EXISTS (SELECT 1 FROM `voice_report`
                  WHERE `audio_path` = 'DEMO-SEED' AND `status` = 0);
