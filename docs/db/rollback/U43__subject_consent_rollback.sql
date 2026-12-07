-- U43 回滚：subject_consent 统一知情同意
-- 前提：执行前备份 care_subject、family_user、elder_location_setting。
-- 影响：仅删除 V43 新增对象；V43 回填的 care_subject 行保留（C-01 主体数据，非 V43 独有），
--       如需彻底清理可执行末尾注释中的语句（谨慎：会删除 C-01 为既有主体建立的主体行）。

DROP TABLE IF EXISTS `subject_consent`;

-- 可选：清理 V43 回填的主体行（仅当这些主体行无其他新表引用时执行）
-- DELETE FROM `care_subject` WHERE `subject_type` IN ('ELDER','FAMILY','COMMUNITY');
