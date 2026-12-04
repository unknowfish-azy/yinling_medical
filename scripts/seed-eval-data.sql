-- 评估环境演示数据：在 Flyway 迁移与 DemoDataInitializer 之后执行。
-- 目标：让依从率、体征、预警、位置、用药计划等问答有真实数据可查。
-- 幂等：重复执行不会产生重复计划/重复告警/重复定位点。

SET @elder := (SELECT id FROM elder ORDER BY id LIMIT 1);
SET @user := (SELECT id FROM family_user WHERE username = 'wang' LIMIT 1);
SET @today := CURDATE();

-- 1. 用药计划：三种常见慢病药，覆盖关键药 L1/L2
INSERT INTO medication_plan
    (elder_id, medicine_name, dosage, remind_time, status, remark, stock_quantity, units_per_dose, created_at)
SELECT @elder, '苯磺酸氨氯地平片', '5mg', '08:00:00', 1, '晨起服用，监测血压', 60, 1, NOW()
WHERE NOT EXISTS (SELECT 1 FROM medication_plan
                  WHERE elder_id = @elder AND medicine_name = '苯磺酸氨氯地平片');

INSERT INTO medication_plan
    (elder_id, medicine_name, dosage, remind_time, status, remark, stock_quantity, units_per_dose, created_at)
SELECT @elder, '二甲双胍缓释片', '0.5g', '20:00:00', 1, '随晚餐服用，注意低血糖', 60, 1, NOW()
WHERE NOT EXISTS (SELECT 1 FROM medication_plan
                  WHERE elder_id = @elder AND medicine_name = '二甲双胍缓释片');

INSERT INTO medication_plan
    (elder_id, medicine_name, dosage, remind_time, status, remark, stock_quantity, units_per_dose, created_at)
SELECT @elder, '阿司匹林肠溶片', '100mg', '08:00:00', 1, '整片吞服，观察出血倾向', 30, 1, NOW()
WHERE NOT EXISTS (SELECT 1 FROM medication_plan
                  WHERE elder_id = @elder AND medicine_name = '阿司匹林肠溶片');

SET @p1 := (SELECT id FROM medication_plan WHERE elder_id = @elder AND medicine_name = '苯磺酸氨氯地平片' LIMIT 1);
SET @p2 := (SELECT id FROM medication_plan WHERE elder_id = @elder AND medicine_name = '二甲双胍缓释片' LIMIT 1);
SET @p3 := (SELECT id FROM medication_plan WHERE elder_id = @elder AND medicine_name = '阿司匹林肠溶片' LIMIT 1);

-- 2. 近 14 天应服剂次：大部分已服，保留 2 次漏服、1 次跳过、今天待服
INSERT IGNORE INTO dose_task
    (elder_id, plan_id, due_date, due_time, medicine_name, dosage, criticality, status, source, created_at)
WITH RECURSIVE days(n) AS (
    SELECT 0
    UNION ALL
    SELECT n + 1 FROM days WHERE n < 13
)
SELECT @elder,
       p.id,
       DATE_SUB(@today, INTERVAL d.n DAY),
       p.remind_time,
       p.medicine_name,
       p.dosage,
       CASE WHEN p.id = @p3 THEN 'L2' ELSE 'L1' END,
       CASE
           WHEN d.n = 0 THEN 0
           WHEN p.id = @p1 AND d.n = 13 THEN 2
           WHEN p.id = @p2 AND d.n = 11 THEN 2
           WHEN p.id = @p3 AND d.n = 10 THEN 3
           ELSE 1
       END,
       'auto',
       NOW()
FROM days d
JOIN medication_plan p ON p.elder_id = @elder AND p.deleted = 0;

-- 3. 体征：血压偏高 + 血糖 + 心率，供「她最近血压怎么样」类问题取数
INSERT INTO elder_vital
    (elder_id, vital_type, systolic, diastolic, value, unit, measured_at, recorder_user_id, note)
SELECT @elder, 'bp', 158, 92, NULL, 'mmHg', TIMESTAMP(@today, '08:00:00'), @user, '晨起静坐后复测'
WHERE NOT EXISTS (SELECT 1 FROM elder_vital WHERE elder_id = @elder AND vital_type = 'bp');

INSERT INTO elder_vital
    (elder_id, vital_type, systolic, diastolic, value, unit, measured_at, recorder_user_id, note)
SELECT @elder, 'bp', 146, 88, NULL, 'mmHg', TIMESTAMP(DATE_SUB(@today, INTERVAL 1 DAY), '20:00:00'), @user, '晚饭后'
WHERE (SELECT COUNT(*) FROM elder_vital WHERE elder_id = @elder AND vital_type = 'bp') < 2;

INSERT INTO elder_vital
    (elder_id, vital_type, systolic, diastolic, value, unit, measured_at, recorder_user_id, note)
SELECT @elder, 'glucose', NULL, NULL, 6.8, 'mmol/L', TIMESTAMP(@today, '07:30:00'), @user, '空腹'
WHERE NOT EXISTS (SELECT 1 FROM elder_vital WHERE elder_id = @elder AND vital_type = 'glucose');

INSERT INTO elder_vital
    (elder_id, vital_type, systolic, diastolic, value, unit, measured_at, recorder_user_id, note)
SELECT @elder, 'heart', NULL, NULL, 78, '次/分', TIMESTAMP(@today, '08:05:00'), @user, '静息'
WHERE NOT EXISTS (SELECT 1 FROM elder_vital WHERE elder_id = @elder AND vital_type = 'heart');

-- 4. 预警：一条未处理的高风险预警，供「有没有异常/预警」类问题取数
INSERT IGNORE INTO agent_alert
    (elder_id, elder_name, risk_score, risk_level, factors, suggestion, status, scan_date, created_at)
SELECT @elder,
       (SELECT name FROM elder WHERE id = @elder),
       72,
       'HIGH',
       '近14天漏服2次；血压偏高；夜间呼救2次',
       '建议24小时内联系家庭医生复核用药与血压，并复盘夜间呼救原因',
       0,
       @today,
       NOW();

-- 5. 定位：一条今日社区活动中心位置，供「她今天去哪了」类问题取数
INSERT INTO elder_location_point
    (elder_id, device_sn, lng, lat, accuracy, source, address, battery, record_time)
SELECT @elder, NULL, 116.397428, 39.909230, 20, 'gps', '朝阳社区活动中心', 76,
       DATE_SUB(NOW(), INTERVAL 1 HOUR)
WHERE NOT EXISTS (SELECT 1 FROM elder_location_point WHERE elder_id = @elder);

-- 6. 复核结果，便于文档记录
SELECT 'medication_plan' AS item, COUNT(*) AS total FROM medication_plan WHERE elder_id = @elder
UNION ALL SELECT 'dose_task', COUNT(*) FROM dose_task WHERE elder_id = @elder
UNION ALL SELECT 'elder_vital', COUNT(*) FROM elder_vital WHERE elder_id = @elder
UNION ALL SELECT 'agent_alert', COUNT(*) FROM agent_alert WHERE elder_id = @elder
UNION ALL SELECT 'elder_location_point', COUNT(*) FROM elder_location_point WHERE elder_id = @elder;