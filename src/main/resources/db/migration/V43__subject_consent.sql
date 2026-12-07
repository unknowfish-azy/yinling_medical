-- Phase 2 C-06：统一知情同意 subject_consent。
-- 设计原则：
--   1. 被同意主体 subject_id 关联 care_subject（C-01，V42）；
--   2. granted_by / granted_by_type 记录「谁同意」，与「对谁同意」分离；
--   3. 历史同意从 family_user.privacy_consent_at 与 elder_location_setting.consent_by 回填；
--   4. 旧字段（privacy_consent_at / consent_by）保留，运行时双写，旧链路不回归；
--   5. 回填幂等：重复执行不产生第二行。
-- 回滚脚本：docs/db/rollback/U43__subject_consent_rollback.sql
-- 校验脚本：docs/db/verify/V43__subject_consent_verify.sql

CREATE TABLE IF NOT EXISTS `subject_consent` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `subject_id` bigint(20) unsigned NOT NULL COMMENT '被同意主体 care_subject.id',
  `subject_type` varchar(16) NOT NULL COMMENT '主体类型：ELDER/FAMILY/COMMUNITY',
  `matter` varchar(32) NOT NULL COMMENT '同意事项：PRIVACY/LOCATION',
  `consent_version` varchar(20) DEFAULT NULL COMMENT '告知版本，Location 等无版本时为空',
  `granted_by` bigint(20) unsigned NOT NULL COMMENT '同意操作人ID，0 表示历史数据无法确定具体操作人',
  `granted_by_type` varchar(16) NOT NULL COMMENT '操作人类型：SELF/FAMILY/COMMUNITY/ADMIN',
  `is_proxy` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否代理同意：0-本人，1-代理',
  `proxy_relation` varchar(32) DEFAULT NULL COMMENT '代理关系，如 guardianship（C-10 使用）',
  `status` varchar(16) NOT NULL DEFAULT 'GRANTED' COMMENT '状态：GRANTED/REVOKED',
  `valid_from` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '生效时间',
  `valid_until` datetime DEFAULT NULL COMMENT '失效时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_subject_consent_lookup` (`subject_id`, `matter`, `status`),
  KEY `idx_subject_consent_granted_by` (`granted_by_type`, `granted_by`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='统一知情同意记录';

-- 回填主体：ELDER（display_name 取 elder.name）
INSERT INTO `care_subject` (`subject_type`, `ref_id`, `display_name`, `status`, `created_at`, `updated_at`)
SELECT 'ELDER', e.`id`, e.`name`, 'ACTIVE', NOW(), NOW()
FROM `elder` e
WHERE e.`deleted` = 0
  AND NOT EXISTS (
    SELECT 1 FROM `care_subject` cs WHERE cs.`subject_type` = 'ELDER' AND cs.`ref_id` = e.`id`
  );

-- 回填主体：FAMILY（display_name 取 family_user.nickname）
INSERT INTO `care_subject` (`subject_type`, `ref_id`, `display_name`, `status`, `created_at`, `updated_at`)
SELECT 'FAMILY', fu.`id`, fu.`nickname`, 'ACTIVE', NOW(), NOW()
FROM `family_user` fu
WHERE fu.`deleted` = 0
  AND NOT EXISTS (
    SELECT 1 FROM `care_subject` cs WHERE cs.`subject_type` = 'FAMILY' AND cs.`ref_id` = fu.`id`
  );

-- 回填主体：COMMUNITY（display_name 取 community_user.real_name）
INSERT INTO `care_subject` (`subject_type`, `ref_id`, `display_name`, `status`, `created_at`, `updated_at`)
SELECT 'COMMUNITY', cu.`id`, cu.`real_name`, 'ACTIVE', NOW(), NOW()
FROM `community_user` cu
WHERE cu.`deleted` = 0
  AND NOT EXISTS (
    SELECT 1 FROM `care_subject` cs WHERE cs.`subject_type` = 'COMMUNITY' AND cs.`ref_id` = cu.`id`
  );

-- 回填历史隐私同意：family_user.privacy_consent_at（本人对隐私政策的同意）
INSERT INTO `subject_consent`
  (`subject_id`, `subject_type`, `matter`, `consent_version`, `granted_by`, `granted_by_type`,
   `is_proxy`, `status`, `valid_from`, `created_at`, `updated_at`)
SELECT cs.`id`, 'FAMILY', 'PRIVACY', fu.`privacy_version`, fu.`id`, 'FAMILY',
       0, 'GRANTED', fu.`privacy_consent_at`, NOW(), NOW()
FROM `family_user` fu
JOIN `care_subject` cs ON cs.`subject_type` = 'FAMILY' AND cs.`ref_id` = fu.`id`
WHERE fu.`privacy_consent_at` IS NOT NULL
  AND NOT EXISTS (
    SELECT 1 FROM `subject_consent` sc
    WHERE sc.`subject_id` = cs.`id` AND sc.`matter` = 'PRIVACY' AND sc.`granted_by` = fu.`id`
  );

-- 回填历史定位同意：elder_location_setting.consent_by（排除演示默认值）
INSERT INTO `subject_consent`
  (`subject_id`, `subject_type`, `matter`, `consent_version`, `granted_by`, `granted_by_type`,
   `is_proxy`, `status`, `valid_from`, `created_at`, `updated_at`)
SELECT cs.`id`, 'ELDER', 'LOCATION', NULL,
       CASE WHEN els.`consent_by` LIKE '%老人%' THEN e.`id` ELSE 0 END,
       CASE WHEN els.`consent_by` LIKE '%老人%' THEN 'SELF' ELSE 'FAMILY' END,
       0, 'GRANTED', els.`consent_time`, NOW(), NOW()
FROM `elder_location_setting` els
JOIN `elder` e ON e.`id` = els.`elder_id`
JOIN `care_subject` cs ON cs.`subject_type` = 'ELDER' AND cs.`ref_id` = e.`id`
WHERE els.`consent_by` IS NOT NULL
  AND els.`consent_by` NOT LIKE '%演示%'
  AND NOT EXISTS (
    SELECT 1 FROM `subject_consent` sc
    WHERE sc.`subject_id` = cs.`id` AND sc.`matter` = 'LOCATION'
  );
