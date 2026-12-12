USE ylysh_db;

INSERT INTO `medication_plan` (`elder_id`, `medicine_name`, `dosage`, `remind_time`, `status`, `remark`, `stock_quantity`, `units_per_dose`)
SELECT e.`id`, '阿司匹林肠溶片', '1片', '08:00:00', 1, '早餐后服用，注意胃部不适', 30, 1
FROM `elder` e
WHERE e.`name` = '王秀兰'
  AND NOT EXISTS (SELECT 1 FROM `medication_plan` p WHERE p.`elder_id` = e.`id` AND p.`medicine_name` LIKE '阿司匹林%');

INSERT INTO `medication_plan` (`elder_id`, `medicine_name`, `dosage`, `remind_time`, `status`, `remark`, `stock_quantity`, `units_per_dose`)
SELECT e.`id`, '二甲双胍片', '1片', '18:00:00', 1, '晚餐后服用，控糖', 60, 1
FROM `elder` e
WHERE e.`name` = '王秀兰'
  AND NOT EXISTS (SELECT 1 FROM `medication_plan` p WHERE p.`elder_id` = e.`id` AND p.`medicine_name` LIKE '二甲双胍%');

INSERT INTO `medication_plan` (`elder_id`, `medicine_name`, `dosage`, `remind_time`, `status`, `remark`, `stock_quantity`, `units_per_dose`)
SELECT e.`id`, '缬沙坦胶囊', '1粒', '08:00:00', 1, '早餐后服用，降压', 28, 1
FROM `elder` e
WHERE e.`name` = '李建国'
  AND NOT EXISTS (SELECT 1 FROM `medication_plan` p WHERE p.`elder_id` = e.`id` AND p.`medicine_name` LIKE '缬沙坦%');

INSERT INTO `medication_plan` (`elder_id`, `medicine_name`, `dosage`, `remind_time`, `status`, `remark`, `stock_quantity`, `units_per_dose`)
SELECT e.`id`, '碳酸钙D3片', '1片', '18:00:00', 1, '晚餐后服用，补钙', 45, 1
FROM `elder` e
WHERE e.`name` = '李建国'
  AND NOT EXISTS (SELECT 1 FROM `medication_plan` p WHERE p.`elder_id` = e.`id` AND p.`medicine_name` LIKE '碳酸钙%');

SELECT `id`, `elder_id`, `medicine_name`, `remind_time`, `status` FROM `medication_plan`;
