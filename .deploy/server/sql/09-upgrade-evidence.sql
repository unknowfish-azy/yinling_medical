-- =============================================================
-- 服药照片 OCR 核验（证据链从"吃没吃"升级为"吃对没有"）
-- 执行一次即可；已有数据库请手动执行本脚本
-- =============================================================
USE `ylysh_db`;

ALTER TABLE voice_report
    ADD COLUMN photo_verify_status VARCHAR(20) DEFAULT NULL
        COMMENT '照片核验结论：matched/mismatch/uncertain/unreadable/degraded/unverified',
    ADD COLUMN photo_verify_confidence INT DEFAULT NULL
        COMMENT '核验置信度 0-100',
    ADD COLUMN photo_verify_detail VARCHAR(500) DEFAULT NULL
        COMMENT '核验说明：识别药名、剂量比对与处理建议',
    ADD COLUMN photo_verify_time DATETIME DEFAULT NULL
        COMMENT '核验时间';
