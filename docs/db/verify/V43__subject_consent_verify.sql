-- V43 校验：subject_consent 迁移结果。
-- 期望：所有 metric 的 expected 与 actual 一致；孤儿/重复为 0。
-- 用法：在迁移后的库执行，人工核对或使用 T1 本地验证测试断言。

-- 1. 主体回填覆盖：ELDER
SELECT 'elder_subject_coverage' AS metric,
       (SELECT COUNT(*) FROM `elder` WHERE `deleted` = 0) AS expected,
       (SELECT COUNT(*) FROM `care_subject` WHERE `subject_type` = 'ELDER') AS actual;

-- 2. 主体回填覆盖：FAMILY
SELECT 'family_subject_coverage' AS metric,
       (SELECT COUNT(*) FROM `family_user` WHERE `deleted` = 0) AS expected,
       (SELECT COUNT(*) FROM `care_subject` WHERE `subject_type` = 'FAMILY') AS actual;

-- 3. 主体回填覆盖：COMMUNITY
SELECT 'community_subject_coverage' AS metric,
       (SELECT COUNT(*) FROM `community_user` WHERE `deleted` = 0) AS expected,
       (SELECT COUNT(*) FROM `care_subject` WHERE `subject_type` = 'COMMUNITY') AS actual;

-- 4. 隐私同意回填
SELECT 'privacy_consent_backfill' AS metric,
       (SELECT COUNT(*) FROM `family_user` WHERE `privacy_consent_at` IS NOT NULL) AS expected,
       (SELECT COUNT(*) FROM `subject_consent` WHERE `matter` = 'PRIVACY') AS actual;

-- 5. 定位同意回填（排除演示默认值）
SELECT 'location_consent_backfill' AS metric,
       (SELECT COUNT(*) FROM `elder_location_setting`
        WHERE `consent_by` IS NOT NULL AND `consent_by` NOT LIKE '%演示%') AS expected,
       (SELECT COUNT(*) FROM `subject_consent` WHERE `matter` = 'LOCATION') AS actual;

-- 6. 孤儿主体：subject_consent.subject_id 必须存在于 care_subject
SELECT 'orphan_subject_consent' AS metric, 0 AS expected,
       (SELECT COUNT(*) FROM `subject_consent` sc
        LEFT JOIN `care_subject` cs ON cs.`id` = sc.`subject_id`
        WHERE cs.`id` IS NULL) AS actual;

-- 7. 重复生效同意：同一 (subject_id, matter, granted_by, granted_by_type) 仅一条
SELECT 'duplicate_active_consent' AS metric, 0 AS expected,
       (SELECT COUNT(*) FROM (
          SELECT `subject_id`, `matter`, `granted_by`, `granted_by_type`
          FROM `subject_consent`
          GROUP BY `subject_id`, `matter`, `granted_by`, `granted_by_type`
          HAVING COUNT(*) > 1
        ) t) AS actual;
